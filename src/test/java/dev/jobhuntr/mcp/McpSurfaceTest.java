package dev.jobhuntr.mcp;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;

import dev.jobhuntr.TestcontainersConfiguration;
import dev.jobhuntr.embedding.LocalEmbedder;
import dev.jobhuntr.ingestion.Discovery;
import dev.jobhuntr.ingestion.SourceConnector;
import dev.jobhuntr.ingestion.SourceRegistry;
import dev.jobhuntr.store.NormalisedPosting;
import dev.jobhuntr.store.PostingStore;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.GetPromptRequest;
import io.modelcontextprotocol.spec.McpSchema.ProgressNotification;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceRequest;
import io.modelcontextprotocol.spec.McpSchema.Resource;
import io.modelcontextprotocol.spec.McpSchema.ResourceTemplate;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.TextResourceContents;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The MCP surface end to end (mcp-surface spec scenarios): a real MCP client over streamable HTTP
 * against the running server, a real database, and two fake sources: "fast", and "slow", which blocks
 * until the test opens its gate.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({ TestcontainersConfiguration.class, McpSurfaceTest.FakeSources.class })
class McpSurfaceTest {

	static final Path PROFILE;

	static {
		try {
			PROFILE = Files.createTempFile("jobhuntr-profile", ".yaml");
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	static final String PROFILE_YAML = """
			home_country: IE
			min_rate_usd_day: 500
			engagements: [CONTRACT, FREELANCE]
			core_skills: [java, kafka]
			notes: Prefer async teams.
			""";

	static volatile CountDownLatch gate = new CountDownLatch(1);

	@DynamicPropertySource
	static void props(DynamicPropertyRegistry r) {
		r.add("jobhuntr.profile.path", PROFILE::toString);
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class FakeSources {

		@Bean
		@Primary
		SourceRegistry fakeRegistry() {
			return new SourceRegistry(List.of(source("fast", false), source("slow", true)));
		}

		static SourceConnector source(String id, boolean gated) {
			return new SourceConnector() {
				public String id() {
					return id;
				}

				public Discovery discover(Instant since) {
					if (gated) {
						try {
							gate.await(30, TimeUnit.SECONDS);
						}
						catch (InterruptedException e) {
							Thread.currentThread().interrupt();
						}
					}
					return Discovery.of(List.of());
				}
			};
		}

	}

	@LocalServerPort
	int port;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	PostingStore postings;

	@Autowired
	LocalEmbedder embedder;

	McpSyncClient client;

	final List<ProgressNotification> progress = new CopyOnWriteArrayList<>();

	@BeforeEach
	void setUp() throws IOException {
		Files.writeString(PROFILE, PROFILE_YAML);
		jdbc.sql("delete from job_posting").update();
		gate = new CountDownLatch(1);
		client = McpClient
			.sync(HttpClientStreamableHttpTransport.builder("http://127.0.0.1:" + port).endpoint("/mcp").build())
			.requestTimeout(Duration.ofSeconds(60))
			.progressConsumer(progress::add)
			.build();
		client.initialize();
	}

	@AfterEach
	void tearDown() {
		gate.countDown();
		awaitNoRunningRun();
		client.closeGracefully();
	}

	// --- Listing and annotations -----------------------------------------------------------------

	@Test
	void listsFiveToolsThreeResourcesAndThePrompt() {
		List<Tool> tools = client.listTools().tools();
		assertThat(tools).extracting(Tool::name)
			.containsExactlyInAnyOrder("search_jobs", "get_job", "get_run", "set_job_status", "refresh_sources",
					"prepare_application");
		Tool search = tool(tools, "search_jobs");
		Tool setStatus = tool(tools, "set_job_status");
		Tool refresh = tool(tools, "refresh_sources");
		assertThat(search.annotations().readOnlyHint()).isTrue();
		assertThat(setStatus.annotations().readOnlyHint()).isFalse();
		assertThat(setStatus.annotations().idempotentHint()).isTrue();
		assertThat(setStatus.annotations().destructiveHint()).isFalse();
		assertThat(refresh.annotations().readOnlyHint()).isFalse();
		assertThat(refresh.annotations().destructiveHint()).isFalse();
		// Arguments are snake_case and enums are advertised.
		JsonNode searchSchema = ToolResults.JSON.valueToTree(search.inputSchema());
		assertThat(searchSchema.get("properties").propertyNames()).contains("work_modes", "eligible_for",
				"min_rate_usd_day", "first_seen_after", "include_unrated", "max_posting_age_days");
		assertThat(searchSchema.path("required").isEmpty()).as(searchSchema.toString()).isTrue();
		assertThat(searchSchema.toString()).contains("FIXED_TERM"); // enum values are advertised
		assertThat(strings(searchSchema.get("properties").get("work_modes").get("items").get("enum")))
			.containsExactly("REMOTE", "HYBRID", "ONSITE"); // UNKNOWN is governed by include_unclear
		JsonNode statusSchema = ToolResults.JSON.valueToTree(setStatus.inputSchema());
		assertThat(strings(statusSchema.get("required"))).containsExactlyInAnyOrder("ids", "status");

		assertThat(client.listResources().resources()).extracting(Resource::uri)
			.containsExactlyInAnyOrder("profile://me", "sources://status");
		assertThat(client.listResourceTemplates().resourceTemplates()).extracting(ResourceTemplate::uriTemplate)
			.containsExactly("job://{id}");
		assertThat(client.listPrompts().prompts()).singleElement()
			.satisfies(p -> assertThat(p.name()).isEqualTo("triage_new"))
			.satisfies(p -> assertThat(p.description()).contains("NEW").contains("Does not fetch"));
	}

	// --- search_jobs -------------------------------------------------------------------------------

	@Test
	void searchAppliesAndEchoesProfileDefaults() {
		String ok = add("Kafka contractor", "CONTRACT", 600, "WORLDWIDE", List.of(), NOW);
		add("Permanent role", "PERMANENT", 600, "WORLDWIDE", List.of(), NOW);
		add("Cheap contract", "CONTRACT", 300, "WORLDWIDE", List.of(), NOW);
		add("US only", "CONTRACT", 700, "REGION_RESTRICTED", List.of("US"), NOW);
		String dismissed = add("Dismissed", "CONTRACT", 600, "WORLDWIDE", List.of(), NOW);
		call("set_job_status", Map.of("ids", List.of(dismissed), "status", "DISMISSED"));

		JsonNode r = json(call("search_jobs", Map.of()));
		JsonNode f = r.get("applied_filters");
		assertThat(f.get("eligible_for").get("value").asString()).isEqualTo("IE");
		assertThat(f.get("eligible_for").get("origin").asString()).isEqualTo("profile");
		assertThat(f.get("min_rate_usd_day").get("value").asInt()).isEqualTo(500);
		assertThat(f.get("min_rate_usd_day").get("origin").asString()).isEqualTo("profile");
		assertThat(strings(f.get("engagement").get("value"))).containsExactly("CONTRACT", "FREELANCE");
		assertThat(f.get("engagement").get("origin").asString()).isEqualTo("profile");
		assertThat(strings(f.get("work_modes").get("value"))).containsExactly("REMOTE");
		assertThat(f.get("work_modes").get("origin").asString()).isEqualTo("profile");
		assertThat(strings(f.get("status").get("value"))).doesNotContain("DISMISSED").contains("NEW");
		assertThat(f.get("status").get("origin").asString()).isEqualTo("default");

		assertThat(ids(r)).containsExactly(ok);
		JsonNode row = r.get("results").get(0);
		assertThat(row.has("description")).isFalse();
		assertThat(row.get("rate").get("usd_day_est").asInt()).isEqualTo(600);
		assertThat(row.get("remote").get("scope").asString()).isEqualTo("WORLDWIDE");
		assertThat(row.get("listings").asInt()).isEqualTo(1);
		assertThat(r.get("next_cursor").isNull()).isTrue();
		assertThat(r.get("total_estimate").asInt()).isEqualTo(1);
	}

	@Test
	void otherEligibleCountriesWidenTheDefaultSearch() throws IOException {
		String gb = add("UK remote", "CONTRACT", 600, "REGION_RESTRICTED", List.of("GB"), NOW);
		String eu = add("EU remote", "CONTRACT", 600, "REGION_RESTRICTED", List.of("EU"), NOW);
		add("US remote", "CONTRACT", 600, "REGION_RESTRICTED", List.of("US"), NOW);
		assertThat(ids(json(call("search_jobs", Map.of())))).containsExactly(eu);

		Files.writeString(PROFILE, PROFILE_YAML + "also_eligible_for: [GB]\n");
		JsonNode r = json(call("search_jobs", Map.of()));
		assertThat(ids(r)).containsExactlyInAnyOrder(gb, eu);
		JsonNode eligible = r.get("applied_filters").get("eligible_for");
		assertThat(strings(eligible.get("value"))).containsExactly("IE", "GB");
		assertThat(eligible.get("origin").asString()).isEqualTo("profile");

		// A country given in the call replaces them all.
		assertThat(ids(json(call("search_jobs", Map.of("eligible_for", "IE"))))).containsExactly(eu);
	}

	@Test
	void profileLimitsThePostingAgeOfUnreviewedJobs() throws IOException {
		String recent = add("Recent", "CONTRACT", 600, "WORLDWIDE", List.of(), NOW);
		String old = add("Old", "CONTRACT", 600, "WORLDWIDE", List.of(), NOW);
		posted(recent, NOW.minus(Duration.ofDays(14)));
		posted(old, NOW.minus(Duration.ofDays(15)));
		JsonNode unlimited = json(call("search_jobs", Map.of()));
		assertThat(ids(unlimited)).containsExactlyInAnyOrder(recent, old);
		assertThat(unlimited.get("applied_filters").has("max_posting_age_days")).isFalse();

		Files.writeString(PROFILE, PROFILE_YAML + "max_posting_age_days: 14\n");
		JsonNode r = json(call("search_jobs", Map.of()));
		assertThat(ids(r)).containsExactly(recent);
		JsonNode age = r.get("applied_filters").get("max_posting_age_days");
		assertThat(age.get("value").asInt()).isEqualTo(14);
		assertThat(age.get("origin").asString()).isEqualTo("profile");

		assertThat(ids(json(call("search_jobs", Map.of("max_posting_age_days", 0))))).containsExactlyInAnyOrder(recent, old);
		assertThat(call("search_jobs", Map.of("max_posting_age_days", -1)).isError()).isTrue();
		assertThat(call("search_jobs", Map.of("max_posting_age_days", 61)).isError()).isTrue();

		call("set_job_status", Map.of("ids", List.of(old), "status", "APPLIED"));
		assertThat(ids(json(call("search_jobs", Map.of())))).containsExactlyInAnyOrder(recent, old);
	}

	void posted(String id, Instant at) {
		jdbc.sql("update job_posting set posted_at = :at where id = :id")
			.param("at", Timestamp.from(at))
			.param("id", id)
			.update();
	}

	@Test
	void explicitArgumentsOverrideTheProfile() {
		add("Contract", "CONTRACT", 600, "WORLDWIDE", List.of(), NOW);
		String perm = add("Permanent", "PERMANENT", 600, "WORLDWIDE", List.of(), NOW);

		JsonNode r = json(call("search_jobs", Map.of("engagement", List.of("PERMANENT"))));
		assertThat(ids(r)).containsExactly(perm);
		assertThat(r.get("applied_filters").get("engagement").get("origin").asString()).isEqualTo("argument");
	}

	@Test
	void relativeRecencyIsResolvedAndEchoed() {
		String recent = add("Recent", "CONTRACT", 600, "WORLDWIDE", List.of(), NOW.minus(Duration.ofDays(2)));
		add("Old", "CONTRACT", 600, "WORLDWIDE", List.of(), NOW.minus(Duration.ofDays(10)));

		JsonNode r = json(call("search_jobs", Map.of("first_seen_after", "7d")));
		assertThat(ids(r)).containsExactly(recent);
		JsonNode since = r.get("applied_filters").get("first_seen_after");
		assertThat(since.get("input").asString()).isEqualTo("7d");
		assertThat(Instant.parse(since.get("value").asString()))
			.isBetween(Instant.now().minus(Duration.ofDays(7)).minusSeconds(60), Instant.now().minus(Duration.ofDays(7)));
	}

	@Test
	void pagesWithCursor() {
		for (int i = 0; i < 3; i++) {
			add("Job " + i, "CONTRACT", 600, "WORLDWIDE", List.of(), NOW.minus(Duration.ofHours(i)));
		}
		JsonNode first = json(call("search_jobs", Map.of("limit", 2)));
		JsonNode second = json(call("search_jobs", Map.of("limit", 2, "cursor", first.get("next_cursor").asString())));
		assertThat(ids(first)).hasSize(2).doesNotContainAnyElementsOf(ids(second));
		assertThat(ids(second)).hasSize(1);
		assertThat(second.get("next_cursor").isNull()).isTrue();
	}

	@Test
	void inputErrorsAreToolResultsThatSayHowToFixThem() {
		assertError(call("search_jobs", Map.of("limit", 500)), "1–50");
		assertError(call("search_jobs", Map.of("eligible_for", "Ireland")), "ISO 3166-1");
		assertError(call("search_jobs", Map.of("first_seen_after", "last week")), "7d");
		assertError(call("search_jobs", Map.of("sort", "relevance")), "needs a query");
		assertError(call("search_jobs", Map.of("cursor", "garbage")), "next_cursor");
		// Enum values are checked against the schema before the tool runs; the message names the field
		// and lists the allowed values.
		assertError(call("search_jobs", Map.of("engagement", List.of("CONTRACTOR"))), "/engagement/0");
		assertError(call("set_job_status", Map.of("ids", List.of("jp_aaaaaa"), "status", "DONE")), "SHORTLISTED");
		assertError(call("set_job_status", Map.of("ids", List.of(), "status", "NEW")), "1–50");
		assertError(call("get_run", Map.of("run_id", "42")), "run_12");
	}

	@Test
	void invalidProfileIsReportedAndNoDefaultsApply() throws IOException {
		Files.writeString(PROFILE, "home_country: Ireland\n");
		JsonNode r = json(call("search_jobs", Map.of()));
		assertThat(r.get("applied_filters").get("profile_error").asString()).contains("home_country");
		assertThat(r.get("applied_filters").has("eligible_for")).isFalse();
		assertThat(r.get("applied_filters").get("work_modes").get("origin").asString()).isEqualTo("default");

		assertThat(readResource("profile://me")).contains("ERROR").contains("home_country").contains("Ireland");
	}

	// --- get_job, job://, set_job_status -------------------------------------------------------------

	@Test
	void getJobTruncatesTheDescription() {
		String id = add("Long one", "CONTRACT", 600, "WORLDWIDE", List.of(), NOW);
		jdbc.sql("update job_posting set description = repeat('x', 10000) where id = :id").param("id", id).update();

		JsonNode job = json(call("get_job", Map.of("id", id)));
		assertThat(job.get("description").asString()).hasSize(4000);
		assertThat(job.get("truncated").asBoolean()).isTrue();
		assertThat(job.get("listings").get(0).get("source").asString()).isEqualTo("test");
		assertThat(job.get("extraction").get("version").asString()).isEqualTo("extract-v2");
		assertThat(job.get("extraction").get("model").asString()).isEqualTo("test/model");

		JsonNode full = json(call("get_job", Map.of("id", id, "description_chars", 20000)));
		assertThat(full.get("truncated").asBoolean()).isFalse();
	}

	@Test
	void unknownJobIdSaysWhereIdsComeFrom() {
		CallToolResult r = call("get_job", Map.of("id", "jp_zzzzzz"));
		assertError(r, "not found");
		assertThat(text(r)).contains("search_jobs");
	}

	@Test
	void jobResourceIsMarkdown() {
		String id = add("Kafka contractor", "CONTRACT", 600, "REGION_RESTRICTED", List.of("EU"), NOW);
		String md = readResource("job://" + id);
		assertThat(md).startsWith("# Kafka contractor — Acme")
			.contains("**Rate:** €75/hour")
			.contains("REGION_RESTRICTED (EU)")
			.contains("**Status:** NEW")
			.contains("## Description");
	}

	@Test
	void setStatusMixedBatchAndSafeRetry() {
		String a = add("A", "CONTRACT", 600, "WORLDWIDE", List.of(), NOW);
		String b = add("B", "CONTRACT", 600, "WORLDWIDE", List.of(), NOW);
		call("set_job_status", Map.of("ids", List.of(b), "status", "DISMISSED"));

		Map<String, Object> args = Map.of("ids", List.of(a, b, "jp_missin"), "status", "DISMISSED", "note", "US only");
		JsonNode first = json(call("set_job_status", args));
		assertThat(strings(first.get("updated"))).containsExactly(a);
		assertThat(strings(first.get("unchanged"))).containsExactly(b);
		assertThat(strings(first.get("not_found"))).containsExactly("jp_missin");

		JsonNode retry = json(call("set_job_status", args));
		assertThat(strings(retry.get("updated"))).isEmpty();
		assertThat(strings(retry.get("unchanged"))).containsExactly(a, b);
		assertThat(jdbc.sql("select count(*) from job_status_event where job_id = :id").param("id", a)
			.query(Long.class).single()).isEqualTo(1);
		assertThat(json(call("get_job", Map.of("id", a))).get("history").get(0).get("note").asString())
			.isEqualTo("US only");
	}

	@Test
	void duplicatesShowOnceAndACopysIdActsOnItsJob() {
		String job = add("AI Architect", "CONTRACT", 600, "WORLDWIDE", List.of(), NOW.minus(Duration.ofDays(2)));
		String copy1 = add("AI Architect", "CONTRACT", 600, "WORLDWIDE", List.of(), NOW.minus(Duration.ofDays(1)));
		String copy2 = add("AI Architect", "CONTRACT", 600, "WORLDWIDE", List.of(), NOW);
		String other = add("Data Engineer", "CONTRACT", 600, "WORLDWIDE", List.of(), NOW);

		// search_jobs: each job once, with its listings counted.
		JsonNode r = json(call("search_jobs", Map.of()));
		List<String> ids = new ArrayList<>();
		r.get("results").forEach(row -> ids.add(row.get("id").asString()));
		assertThat(ids).containsExactlyInAnyOrder(job, other);
		r.get("results").forEach(row -> assertThat(row.get("listings").asInt()).isEqualTo(row.get("id").asString().equals(job) ? 3 : 1));
		assertThat(r.get("total_estimate").asLong()).isEqualTo(2);

		// get_job with a copy's id: the job, with every listing, its own first.
		JsonNode viaCopy = json(call("get_job", Map.of("id", copy2)));
		assertThat(viaCopy.get("id").asString()).isEqualTo(job);
		assertThat(viaCopy.get("listings")).hasSize(3);
		assertThat(viaCopy.get("listings").get(0).get("url").asString())
			.isEqualTo(jdbc.sql("select url from job_posting where id = :id").param("id", job).query(String.class).single());
		assertThat(readResource("job://" + copy1)).contains("**Listings (3):**");

		// set_job_status with a copy's id changes the job and reports the id as given.
		JsonNode dismissed = json(call("set_job_status", Map.of("ids", List.of(copy1), "status", "DISMISSED")));
		assertThat(strings(dismissed.get("updated"))).containsExactly(copy1);
		assertThat(json(call("get_job", Map.of("id", job))).get("status").asString()).isEqualTo("DISMISSED");
		JsonNode again = json(call("set_job_status", Map.of("ids", List.of(copy2, job), "status", "DISMISSED")));
		assertThat(strings(again.get("updated"))).isEmpty();
		assertThat(strings(again.get("unchanged"))).containsExactly(copy2, job);

		// A repost of the dismissed job stays out of search.
		String repost = add("AI Architect", "CONTRACT", 600, "WORLDWIDE", List.of(), NOW.plus(Duration.ofMinutes(1)));
		JsonNode after = json(call("search_jobs", Map.of()));
		List<String> afterIds = new ArrayList<>();
		after.get("results").forEach(row -> afterIds.add(row.get("id").asString()));
		assertThat(afterIds).containsExactly(other).doesNotContain(repost);
	}

	// --- refresh_sources, get_run, sources://status --------------------------------------------------

	@Test
	void unknownSourceListsTheValidOnes() {
		CallToolResult r = call("refresh_sources", Map.of("sources", List.of("monster")));
		assertError(r, "monster");
		assertThat(text(r)).contains("fast").contains("slow");
	}

	@Test
	void startReturnsAtOnceAndASecondCallAttaches() {
		JsonNode first = json(call("refresh_sources", Map.of("sources", List.of("slow"))));
		assertThat(first.get("status").asString()).isEqualTo("RUNNING");
		assertThat(first.get("already_running").asBoolean()).isFalse();
		String runId = first.get("run_id").asString();

		JsonNode second = json(call("refresh_sources", Map.of()));
		assertThat(second.get("run_id").asString()).isEqualTo(runId);
		assertThat(second.get("already_running").asBoolean()).isTrue();

		// While "slow" is blocked: no finished sources yet, but live progress names it.
		JsonNode running = awaitProgress(runId);
		assertThat(running.get("status").asString()).isEqualTo("RUNNING");
		assertThat(running.get("per_source").isEmpty()).isTrue();
		JsonNode live = running.get("progress");
		assertThat(live.get("source").asString()).isEqualTo("slow");
		assertThat(live.get("message").asString()).isEqualTo("slow: discovering");
		assertThat(live.get("done").asInt()).isZero();
		assertThat(live.get("total").asInt()).isEqualTo(1);
		assertThat(live.get("updated_at").asString()).isNotBlank();

		gate.countDown();
		JsonNode done = awaitRun(runId);
		assertThat(done.get("status").asString()).isEqualTo("DONE");
		assertThat(done.get("finished_at").isNull()).isFalse();
		assertThat(done.get("per_source").get(0).get("source").asString()).isEqualTo("slow");
		assertThat(done.has("progress")).as(done.toString()).isFalse();
	}

	@Test
	void waitStreamsProgressAndReturnsTheSummary() {
		CallToolResult r = client.callTool(CallToolRequest.builder()
			.name("refresh_sources")
			.arguments(Map.of("sources", List.of("fast"), "wait", true))
			.progressToken("refresh-1")
			.build());
		JsonNode run = json(r);
		assertThat(run.get("status").asString()).isEqualTo("DONE");
		assertThat(run.get("already_running").asBoolean()).isFalse();
		assertThat(run.get("per_source").get(0).get("fetched").asInt()).isZero();
		assertThat(progress).isNotEmpty()
			.allSatisfy(p -> assertThat(p.progressToken()).isEqualTo("refresh-1"))
			.anySatisfy(p -> assertThat(p.message()).contains("fast"));
		assertThat(progress).extracting(ProgressNotification::progress).isSorted();
	}

	@Test
	void waitTimesOutAndTheRunCarriesOn() {
		CallToolResult r = call("refresh_sources",
				Map.of("sources", List.of("slow"), "wait", true, "wait_timeout_seconds", 1));
		JsonNode run = json(r);
		assertThat(run.get("status").asString()).isEqualTo("RUNNING");
		assertThat(run.get("message").asString()).contains("get_run");
		assertThat(run.get("progress").get("source").asString()).isEqualTo("slow");
		int notificationsAtReturn = progress.size();

		gate.countDown();
		assertThat(awaitRun(run.get("run_id").asString()).get("status").asString()).isEqualTo("DONE");
		assertThat(progress).hasSize(notificationsAtReturn); // none after the call returned
	}

	@Test
	void sourcesStatusShowsLastRuns() {
		String runId = json(call("refresh_sources", Map.of("sources", List.of("fast"), "wait", true)))
			.get("run_id").asString();
		JsonNode status = tools.jackson.databind.json.JsonMapper.shared().readTree(readResource("sources://status"));
		JsonNode fast = StreamSupport.stream(status.get("sources").spliterator(), false)
			.filter(s -> s.get("source").asString().equals("fast"))
			.findFirst()
			.orElseThrow();
		assertThat(fast.get("enabled").asBoolean()).isTrue();
		assertThat(fast.get("last_run_id").asString()).isEqualTo(runId);
		assertThat(fast.get("last_run_status").asString()).isEqualTo("DONE");
		assertThat(fast.get("last_run_counts").get("fetched").asInt()).isZero();
	}

	// --- triage_new ---------------------------------------------------------------------------------

	@Test
	void triageDefaultEmbedsProfileAndAsksBeforeWriting() {
		String text = prompt(Map.of());
		assertThat(text).contains("min_rate_usd_day: 500")
			.contains("Prefer async teams.")
			.contains("`limit: 25`")
			.contains("status: [\"NEW\"]")
			.contains("Do not call `set_job_status` until I reply")
			.contains("never call `refresh_sources`")
			.contains("12 words");
	}

	@Test
	void triageAutoapplyWritesWithoutAsking() {
		String text = prompt(Map.of("limit", "10", "autoapply", "true"));
		assertThat(text).contains("`limit: 10`").contains("without asking").doesNotContain("until I reply");
	}

	// --- Helpers ------------------------------------------------------------------------------------

	static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MICROS);

	int seq;

	String add(String title, String engagement, Integer usd, String scope, List<String> regions, Instant seen) {
		String ref = "mcp-" + (++seq) + "-" + System.nanoTime();
		long rawId = jdbc.sql("""
				insert into raw_document (source, source_ref, url, fetched_at, last_seen_at, content_type, body, content_hash)
				values ('test', :r, 'https://example.test', :t, :t, 'text/plain', 'job', 'h') returning id""")
			.param("r", ref)
			.param("t", Timestamp.from(seen))
			.query(Long.class)
			.single();
		NormalisedPosting p = new NormalisedPosting(title, "Acme", engagement, "REMOTE", "€75/hour", null, null, "EUR",
				"HOUR", usd == null ? null : java.math.BigDecimal.valueOf(usd), "STATED", scope, regions, null,
				List.of("java", "kafka"), "A contract", "Full description of " + title, null, List.of());
		postings.upsert(rawId, "test", ref, "https://example.test/" + ref, p, embedder.embed(p.embeddingText()),
				"extract-v2/test/model", seen, seen);
		return jdbc.sql("select id from job_posting where raw_document_id = :raw")
			.param("raw", rawId)
			.query(String.class)
			.single();
	}

	CallToolResult call(String tool, Map<String, Object> args) {
		return client.callTool(CallToolRequest.builder().name(tool).arguments(args).build());
	}

	static String text(CallToolResult r) {
		return ((TextContent) r.content().get(0)).text();
	}

	static JsonNode json(CallToolResult r) {
		assertThat(r.isError()).as(text(r)).isNotEqualTo(Boolean.TRUE);
		return ToolResults.JSON.readTree(text(r));
	}

	static void assertError(CallToolResult r, String expected) {
		assertThat(r.isError()).as(text(r)).isTrue();
		assertThat(text(r)).contains(expected);
	}

	static List<String> ids(JsonNode result) {
		return StreamSupport.stream(result.get("results").spliterator(), false).map(n -> n.get("id").asString()).toList();
	}

	static List<String> strings(JsonNode array) {
		return StreamSupport.stream(array.spliterator(), false).map(JsonNode::asString).toList();
	}

	static Tool tool(List<Tool> tools, String name) {
		return tools.stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow();
	}

	String readResource(String uri) {
		return ((TextResourceContents) client.readResource(new ReadResourceRequest(uri)).contents().get(0)).text();
	}

	String prompt(Map<String, Object> args) {
		return ((TextContent) client.getPrompt(new GetPromptRequest("triage_new", args)).messages().get(0).content())
			.text();
	}

	JsonNode awaitRun(String runId) {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
		while (true) {
			JsonNode run = json(call("get_run", Map.of("run_id", runId)));
			if (!run.get("status").asString().equals("RUNNING") || System.nanoTime() > deadline) {
				return run;
			}
			sleep();
		}
	}

	/** get_run once the run has published its first progress event (it starts asynchronously). */
	JsonNode awaitProgress(String runId) {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (true) {
			JsonNode run = json(call("get_run", Map.of("run_id", runId)));
			if (run.has("progress") || System.nanoTime() > deadline) {
				assertThat(run.has("progress")).as(run.toString()).isTrue();
				return run;
			}
			sleep();
		}
	}

	void awaitNoRunningRun() {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
		while (jdbc.sql("select count(*) from ingestion_run where status = 'RUNNING'").query(Long.class).single() > 0
				&& System.nanoTime() < deadline) {
			sleep();
		}
	}

	static void sleep() {
		try {
			Thread.sleep(100);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

}
