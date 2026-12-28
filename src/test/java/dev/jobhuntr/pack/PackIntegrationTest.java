package dev.jobhuntr.pack;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import dev.jobhuntr.TestcontainersConfiguration;
import dev.jobhuntr.domain.JobStatus;
import dev.jobhuntr.embedding.LocalEmbedder;
import dev.jobhuntr.mcp.JobTools;
import dev.jobhuntr.mcp.PackTools;
import dev.jobhuntr.normalise.NormalisationProperties;
import dev.jobhuntr.normalise.SkillNormaliser;
import dev.jobhuntr.profile.ProfileService;
import dev.jobhuntr.store.JobDetails;
import dev.jobhuntr.store.NormalisedPosting;
import dev.jobhuntr.store.PostingStore;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Application packs end to end (task 5.4): shortlisting, prepare_application, and the promise that the
 * user's CVs are only read. Fictional CV and snapshot, a scripted model, and no PDF converter unless a
 * test asks for the real LibreOffice.
 */
@SpringBootTest
@Import({ TestcontainersConfiguration.class, PackIntegrationTest.Stubs.class })
class PackIntegrationTest {

	static final Path BASE;

	static final Path ROOT;

	static final Path CVS;

	static final Path PROFILE;

	static {
		try {
			BASE = Files.createTempDirectory("jobhuntr-packs");
			ROOT = Files.createDirectories(BASE.resolve("applications"));
			CVS = Files.createDirectories(BASE.resolve("cvs"));
			PROFILE = BASE.resolve("profile.yaml");
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	static final String GOOD = """
			{"role": "Backend Engineer", "cover_note": "Hi,\\n\\nI have built payments systems in Java with Kafka.\\n\\nAlex Example"}""";

	static final AtomicInteger calls = new AtomicInteger();

	static volatile boolean modelDown;

	static final JsonMapper JSON = JsonMapper.builder().build();

	@DynamicPropertySource
	static void props(DynamicPropertyRegistry r) {
		r.add("jobhuntr.profile.path", PROFILE::toString);
		r.add("jobhuntr.applications.dir", ROOT::toString);
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class Stubs {

		@Bean
		@Primary
		PackDrafter scriptedDrafter() throws IOException {
			return new PackDrafter((system, user) -> {
				calls.incrementAndGet();
				if (modelDown) {
					throw new IllegalStateException("503 Service Unavailable");
				}
				return GOOD;
			}, "system", "test/model", new TruthCheck(new SkillNormaliser(new NormalisationProperties())));
		}

		@Bean
		@Primary
		PdfRenderer noConverter() {
			return new PdfRenderer(new PdfRenderer.Lookup(null, "No PDF was made: " + PdfRenderer.HOW_TO),
					BASE.resolve("lo-profile"), Duration.ofSeconds(30));
		}

	}

	@Autowired
	JdbcClient jdbc;

	@Autowired
	PostingStore postings;

	@Autowired
	LocalEmbedder embedder;

	@Autowired
	JobTools jobTools;

	@Autowired
	PackTools packTools;

	@Autowired
	PackQueue queue;

	@Autowired
	ProfileService profiles;

	@Autowired
	JobDetails details;

	@BeforeEach
	void setUp() throws IOException {
		jdbc.sql("delete from job_posting").update();
		clear(ROOT);
		clear(CVS);
		FictionalCv.write(CVS.resolve("backend.docx"));
		FictionalCv.write(CVS.resolve("payments.docx"));
		Files.writeString(CVS.resolve("snapshot.md"), """
				# Alex Example
				Software engineer. Payments systems in Java and Go; Kafka and PostgreSQL at Example Payments Ltd.
				""");
		writeProfile(true);
		calls.set(0);
		modelDown = false;
	}

	void writeProfile(boolean variants) throws IOException {
		String yaml = """
				home_country: IE
				core_skills: [java, kafka]
				name: Alex Example
				cv_snapshot: cvs/snapshot.md
				""";
		if (variants) {
			yaml += """
					cv_variants:
					  - name: backend
					    docx: cvs/backend.docx
					    headline: "%s"
					    description: Backend services in Java and Kafka
					  - name: payments
					    docx: cvs/payments.docx
					    headline: "%s"
					    description: Payments and fintech platforms
					""".formatted(FictionalCv.HEADLINE, FictionalCv.HEADLINE);
		}
		Files.writeString(PROFILE, yaml);
	}

	// --- shortlisting --------------------------------------------------------------------------------

	@Test
	void shortlistingBuildsAPack() throws Exception {
		String id = add("Senior Backend Engineer (Contract)", "Example Corp");

		JsonNode r = json(jobTools.setJobStatus(List.of(id), JobStatus.SHORTLISTED, null));

		assertThat(strings(r.get("updated"))).containsExactly(id);
		assertThat(strings(r.get("packs_queued"))).containsExactly(id);
		awaitIdle();
		Path folder = PackFolder.find(ROOT, id).orElseThrow();
		assertThat(folder.getFileName().toString()).isEqualTo("example-corp-senior-backend-engineer-contract-" + id);
		String cv = "Alex Example CV - Senior Backend Engineer (Contract).docx";
		assertThat(names(folder)).containsExactlyInAnyOrder(cv, "cover-note.md", "job.md", "pack.json");
		assertThat(paragraphs(folder.resolve(cv))).contains("Backend Engineer  |  Payments Systems, Go, Postgres");
		assertThat(Files.readString(folder.resolve("cover-note.md"))).startsWith("Hi,").contains("Java with Kafka");
		PackManifest m = PackManifest.read(folder).orElseThrow();
		assertThat(m.headline()).isEqualTo("Backend Engineer  |  Payments Systems, Go, Postgres");
		assertThat(m.files()).containsExactly(cv, "cover-note.md", "job.md", "pack.json");
		assertThat(m.variantScores()).containsOnlyKeys("backend", "payments");
		assertThat(m.promptVersion()).isEqualTo("application-v1");
		assertThat(m.warnings()).anyMatch(w -> w.contains("JOBHUNTR_SOFFICE"));
		assertThat(status(id)).isEqualTo("SHORTLISTED");
	}

	@Test
	void shortlistingAgainQueuesNothing() throws Exception {
		String id = add("Platform Engineer", "Example Corp");
		jobTools.setJobStatus(List.of(id), JobStatus.SHORTLISTED, null);
		awaitIdle();

		JsonNode again = json(jobTools.setJobStatus(List.of(id), JobStatus.SHORTLISTED, null));

		assertThat(strings(again.get("unchanged"))).containsExactly(id);
		assertThat(strings(again.get("packs_queued"))).isEmpty();
		assertThat(calls.get()).isEqualTo(1);
	}

	@Test
	void existingPackIsKept() throws Exception {
		String id = add("Platform Engineer", "Example Corp");
		jobTools.setJobStatus(List.of(id), JobStatus.SHORTLISTED, null);
		awaitIdle();
		Path folder = PackFolder.find(ROOT, id).orElseThrow();
		Files.writeString(folder.resolve("my-notes.txt"), "call on Monday");
		Map<String, String> before = fingerprint(folder);

		jobTools.setJobStatus(List.of(id), JobStatus.DISMISSED, null);
		JsonNode r = json(jobTools.setJobStatus(List.of(id), JobStatus.SHORTLISTED, null));
		awaitIdle();

		assertThat(strings(r.get("updated"))).containsExactly(id);
		assertThat(strings(r.get("packs_queued"))).isEmpty();
		assertThat(fingerprint(folder)).isEqualTo(before);
	}

	@Test
	void failedLlmCallStillBuildsAPackWithTheOriginalHeadline() throws Exception {
		modelDown = true;
		String id = add("Platform Engineer", "Example Corp");

		jobTools.setJobStatus(List.of(id), JobStatus.SHORTLISTED, null);
		awaitIdle();

		Path folder = PackFolder.find(ROOT, id).orElseThrow();
		assertThat(names(folder)).doesNotContain("cover-note.md").contains("job.md", "pack.json");
		PackManifest m = PackManifest.read(folder).orElseThrow();
		assertThat(m.headline()).isEqualTo(FictionalCv.HEADLINE);
		assertThat(m.warnings()).anyMatch(w -> w.contains("LLM call failed") && w.contains("503"));
		assertThat(status(id)).isEqualTo("SHORTLISTED");
	}

	@Test
	void buildFailureIsRecordedAndLeavesTheStatus() throws Exception {
		Files.delete(CVS.resolve("backend.docx"));
		Files.delete(CVS.resolve("payments.docx"));
		String id = add("Platform Engineer", "Example Corp");

		jobTools.setJobStatus(List.of(id), JobStatus.SHORTLISTED, null);
		awaitIdle();

		Path folder = PackFolder.find(ROOT, id).orElseThrow();
		assertThat(names(folder)).containsExactlyInAnyOrder("job.md", "pack.json");
		assertThat(PackManifest.read(folder).orElseThrow().warnings()).singleElement()
			.asString()
			.contains("docx file not found", "prepare_application");
		assertThat(status(id)).isEqualTo("SHORTLISTED");
	}

	@Test
	void packsOffMeansNoFolderAndNoLlmCall() throws Exception {
		writeProfile(false);
		String id = add("Platform Engineer", "Example Corp");

		JsonNode r = json(jobTools.setJobStatus(List.of(id), JobStatus.SHORTLISTED, null));
		awaitIdle();

		assertThat(strings(r.get("packs_queued"))).isEmpty();
		assertThat(names(ROOT)).isEmpty();
		assertThat(calls.get()).isZero();
	}

	// --- prepare_application -------------------------------------------------------------------------

	@Test
	void rebuildWithAnotherVariantKeepsUserFiles() throws Exception {
		String id = add("Platform Engineer", "Example Corp");
		JsonNode first = json(packTools.prepareApplication(id, "backend", null));
		Path folder = Path.of(first.get("folder").stringValue());
		Files.writeString(folder.resolve("my-notes.txt"), "call on Monday");

		JsonNode second = json(packTools.prepareApplication(id, "payments", null));

		assertThat(first.get("cv_variant").stringValue()).isEqualTo("backend");
		assertThat(second.get("cv_variant").stringValue()).isEqualTo("payments");
		assertThat(second.get("folder").stringValue()).isEqualTo(folder.toString());
		assertThat(names(folder)).contains("my-notes.txt");
		assertThat(PackManifest.read(folder).orElseThrow().cvVariant()).isEqualTo("payments");
		assertThat(PackManifest.read(folder).orElseThrow().variantRequested()).isTrue();
	}

	@Test
	void suppliedNoteIsWrittenExactly() throws Exception {
		String id = add("Platform Engineer", "Example Corp");
		// Terraform is a known skill that the fictional snapshot and profile never mention.
		String note = "Hi, I build agentic systems in Java and Terraform...\n";

		JsonNode r = json(packTools.prepareApplication(id, null, note));

		Path folder = Path.of(r.get("folder").stringValue());
		assertThat(Files.readString(folder.resolve("cover-note.md"))).isEqualTo(note);
		assertThat(r.get("cover_note").stringValue()).isEqualTo(note);
		assertThat(strings(r.get("warnings"))).anyMatch(w -> w.startsWith("Supplied cover note") && w.contains("Terraform"));
	}

	@Test
	void inputErrors() throws Exception {
		String id = add("Platform Engineer", "Example Corp");

		assertError(packTools.prepareApplication(id, "java", null), "backend", "payments");
		assertError(packTools.prepareApplication("jp_zzzzzz", null, null), "Unknown job id");
		assertError(packTools.prepareApplication(id, null, "x".repeat(2001)), "2000");
		writeProfile(false);
		assertError(packTools.prepareApplication(id, null, null), "add cv_variants to profile.yaml");
		assertThat(names(ROOT)).isEmpty();
	}

	// --- the user's CVs are only read ----------------------------------------------------------------

	@Test
	void originalCvsAreNeverModified() throws Exception {
		Map<String, String> before = fingerprint(CVS);
		String id = add("Platform Engineer", "Example Corp");

		jobTools.setJobStatus(List.of(id), JobStatus.SHORTLISTED, null);
		awaitIdle();
		packTools.prepareApplication(id, "payments", null);
		packTools.prepareApplication(id, "backend", "Hi, a note of my own.");

		assertThat(fingerprint(CVS)).isEqualTo(before);
	}

	@Test
	void packJsonCannotPointAtAnOriginal() throws Exception {
		String id = add("Platform Engineer", "Example Corp");
		Path folder = Path.of(json(packTools.prepareApplication(id, null, null)).get("folder").stringValue());
		Map<String, String> before = fingerprint(CVS);
		// A hand-edited pack.json naming files outside the pack, including an original CV.
		PackManifest m = PackManifest.read(folder).orElseThrow();
		new PackManifest(m.jobId(), m.cvVariant(), false, m.variantScores(), m.headline(), m.promptVersion(), m.model(),
				m.builtAt(), List.of("../../cvs/backend.docx", CVS.resolve("payments.docx").toString(), "job.md"),
				m.warnings())
			.write(folder);

		JsonNode r = json(packTools.prepareApplication(id, null, null));

		assertThat(fingerprint(CVS)).isEqualTo(before);
		assertThat(strings(r.get("warnings"))).filteredOn(w -> w.startsWith("pack.json lists")).hasSize(2);
	}

	@Test
	void targetRefusesAnythingButAPlainNameThatIsNotAnOriginal() throws Exception {
		Path folder = Files.createDirectories(ROOT.resolve("f"));
		PackBuilder.Originals originals = new PackBuilder.Originals(List.of(folder.resolve("cv.docx")));
		assertThat(PackBuilder.target(folder, "job.md", originals)).isEqualTo(folder.resolve("job.md"));
		for (String bad : List.of("../job.md", "a/b.md", "..", "", "cv.docx")) {
			org.assertj.core.api.Assertions
				.assertThatThrownBy(() -> PackBuilder.target(folder, bad, originals))
				.isInstanceOf(PackBuilder.PackException.class);
		}
		Files.createSymbolicLink(folder.resolve("link.docx"), CVS.resolve("backend.docx"));
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> PackBuilder.target(folder, "link.docx", originals))
			.isInstanceOf(PackBuilder.PackException.class);
	}

	@Test
	void withLibreOfficeThePdfIsMadeAndTheOriginalsStayUntouched() throws Exception {
		PdfRenderer real = new PdfRenderer((String) null, BASE.resolve("lo-profile"), Duration.ofSeconds(120));
		assumeTrue(real.available(), "LibreOffice is not installed");
		PackBuilder builder = new PackBuilder(profiles, details, jdbc,
				new PackDrafter((s, u) -> GOOD, "system", "test/model",
						new TruthCheck(new SkillNormaliser(new NormalisationProperties()))),
				embedder::embed, real, ROOT);
		Map<String, String> before = fingerprint(CVS);
		String id = add("Platform Engineer", "Example Corp");

		PackBuilder.Result r = builder.build(id, "backend", null);

		assertThat(r.files()).contains("Alex Example CV - Platform Engineer.pdf");
		assertThat(r.warnings()).noneMatch(w -> w.contains("did not fit") || w.contains("No PDF"));
		assertThat(r.headline()).isEqualTo("Backend Engineer  |  Payments Systems, Go, Postgres");
		// No lock, backup or other file appeared next to the originals, and they are byte-for-byte the same.
		assertThat(fingerprint(CVS)).isEqualTo(before);
	}

	// --- helpers -------------------------------------------------------------------------------------

	int seq;

	String add(String title, String company) {
		String ref = "pack-" + (++seq) + "-" + System.nanoTime();
		Instant now = Instant.now();
		long rawId = jdbc.sql("""
				insert into raw_document (source, source_ref, url, fetched_at, last_seen_at, content_type, body, content_hash)
				values ('test', :r, 'https://example.test', :t, :t, 'text/plain', 'job', 'h') returning id""")
			.param("r", ref)
			.param("t", Timestamp.from(now))
			.query(Long.class)
			.single();
		NormalisedPosting p = new NormalisedPosting(title, company, "CONTRACT", "REMOTE", "€600/day", null, null, "EUR",
				"DAY", java.math.BigDecimal.valueOf(648), "STATED", "REGION_RESTRICTED", List.of("EU"), null,
				List.of("java", "kafka"), "A contract", "Build payment services in Java and Kafka.", null, List.of());
		postings.upsert(rawId, "test", ref, "https://example.test/" + ref, p, embedder.embed(p.embeddingText()),
				"extract-v4/test/model", now, now);
		return jdbc.sql("select id from job_posting where raw_document_id = :raw")
			.param("raw", rawId)
			.query(String.class)
			.single();
	}

	String status(String id) {
		return jdbc.sql("select status from job_posting where id = :id").param("id", id).query(String.class).single();
	}

	void awaitIdle() throws InterruptedException {
		long until = System.currentTimeMillis() + 30_000;
		while (!queue.idle() && System.currentTimeMillis() < until) {
			Thread.sleep(50);
		}
		assertThat(queue.idle()).as("pack queue drained").isTrue();
	}

	static JsonNode json(CallToolResult r) {
		String text = ((TextContent) r.content().get(0)).text();
		assertThat(r.isError()).as(text).isNotEqualTo(Boolean.TRUE);
		return JSON.readTree(text);
	}

	static void assertError(CallToolResult r, String... parts) {
		assertThat(r.isError()).isTrue();
		assertThat(((TextContent) r.content().get(0)).text()).contains(parts);
	}

	static List<String> strings(JsonNode array) {
		return StreamSupportHelper.strings(array);
	}

	static List<String> names(Path dir) throws IOException {
		try (Stream<Path> s = Files.list(dir)) {
			return s.map(p -> p.getFileName().toString()).filter(n -> !n.startsWith(".")).sorted().toList();
		}
	}

	static List<String> paragraphs(Path docx) throws IOException {
		try (InputStream in = Files.newInputStream(docx); XWPFDocument doc = new XWPFDocument(in)) {
			return doc.getParagraphs().stream().map(XWPFParagraph::getText).toList();
		}
	}

	/** Every file under {@code dir} (hidden ones too) with its SHA-256 and modification time. */
	static Map<String, String> fingerprint(Path dir) throws Exception {
		Map<String, String> out = new TreeMap<>();
		try (Stream<Path> s = Files.walk(dir)) {
			for (Path p : s.filter(Files::isRegularFile).toList()) {
				FileTime t = Files.getLastModifiedTime(p);
				String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
				out.put(dir.relativize(p).toString(), sha + " " + t.toMillis());
			}
		}
		return out;
	}

	static void clear(Path dir) throws IOException {
		try (Stream<Path> s = Files.walk(dir)) {
			s.sorted(java.util.Comparator.reverseOrder()).filter(p -> !p.equals(dir)).forEach(p -> {
				try {
					Files.delete(p);
				}
				catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			});
		}
	}

	static final class StreamSupportHelper {

		static List<String> strings(JsonNode array) {
			return java.util.stream.StreamSupport.stream(array.spliterator(), false).map(JsonNode::stringValue).toList();
		}

	}

}
