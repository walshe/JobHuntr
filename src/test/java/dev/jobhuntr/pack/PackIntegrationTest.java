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
		r.add("jobhuntr.packs.requeue-days", () -> "7");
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
	void aCopysIdBuildsItsJobsPackOnce() throws Exception {
		String job = add("Integration Engineer", "Example Corp");
		String copy = add("Integration Engineer", "Example Corp");

		JsonNode r = json(jobTools.setJobStatus(List.of(copy), JobStatus.SHORTLISTED, null));

		assertThat(strings(r.get("updated"))).containsExactly(copy);
		assertThat(strings(r.get("packs_queued"))).containsExactly(copy);
		awaitIdle();
		Path folder = PackFolder.find(ROOT, job).orElseThrow();
		assertThat(folder.getFileName().toString()).endsWith("-" + job);
		assertThat(PackFolder.find(ROOT, copy)).isEmpty();
		assertThat(builder.existing(copy)).contains(folder);
		assertThat(status(job)).isEqualTo("SHORTLISTED");

		// prepare_application with the copy's id rebuilds the job's pack.
		PackBuilder.Result rebuilt = builder.build(copy, null, "Hi, a note of my own.");
		assertThat(rebuilt.folder()).isEqualTo(folder);
		assertThat(Files.readString(folder.resolve("cover-note.md"))).contains("a note of my own");
	}

	@Test
	void aPackBuiltBeforeLinkingIsFoundAndNotBuiltAgain() throws Exception {
		String job = add("Search Engineer", "Example Corp");
		String copy = add("Search Engineer", "Example Corp");
		// As before linking: the copy stood alone and got its own pack, with the user's note.
		jdbc.sql("update job_posting set duplicate_of = null, match_key = 'none:' || id where id = :id")
			.param("id", copy)
			.update();
		builder.build(copy, null, "My own note.");
		Path folder = PackFolder.find(ROOT, copy).orElseThrow();
		int before = calls.get();
		jdbc.sql("update job_posting set duplicate_of = :job, match_key = (select match_key from job_posting where id = :job) where id = :id")
			.param("job", job)
			.param("id", copy)
			.update();

		assertThat(builder.existing(job)).contains(folder);
		JsonNode r = json(jobTools.setJobStatus(List.of(job), JobStatus.SHORTLISTED, null));
		assertThat(strings(r.get("packs_queued"))).isEmpty();

		// A rebuild keeps the user's note, and names the folder after the job: the copy may leave later.
		PackBuilder.Result rebuilt = builder.build(job, null, null);
		assertThat(rebuilt.folder().getFileName().toString()).endsWith("-" + job);
		assertThat(Files.readString(rebuilt.folder().resolve("cover-note.md"))).contains("My own note.");
		assertThat(PackFolder.find(ROOT, job)).contains(rebuilt.folder());
		assertThat(PackFolder.find(ROOT, copy)).isEmpty();
		assertThat(builder.existing(copy)).contains(rebuilt.folder());
		assertThat(calls.get()).isGreaterThanOrEqualTo(before);
	}

	@Test
	void aClosedListingsPackStaysWithTheJob() throws Exception {
		String closed = add("Billing Engineer", "Example Corp");
		String live = add("Billing Engineer", "Example Corp");
		jobTools.setJobStatus(List.of(closed), JobStatus.SHORTLISTED, null);
		awaitIdle();
		Path folder = PackFolder.find(ROOT, closed).orElseThrow();
		int paid = calls.get();

		jdbc.sql("update job_posting set extraction_warnings = array[:w] where id = :id")
			.param("w", dev.jobhuntr.extraction.ExtractionService.NOT_A_JOB_WARNING)
			.param("id", closed)
			.update();
		postings.relinkClosed(jdbc.sql("select raw_document_id from job_posting where id = :id")
			.param("id", closed)
			.query(Long.class)
			.single());

		assertThat(details.jobOf(closed)).contains(live);
		assertThat(status(live)).isEqualTo("SHORTLISTED");
		assertThat(builder.existing(live)).contains(folder);
		queue.requeueAfterStart();
		awaitIdle();
		assertThat(calls.get()).as("no second paid pack").isEqualTo(paid);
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

	@Test
	void variantWithoutANameMeansPacksOff() throws Exception {
		// Queueing and building agree on what makes a variant usable, so nothing is queued only to fail.
		Files.writeString(PROFILE, """
				home_country: IE
				core_skills: [java, kafka]
				cv_variants:
				  - docx: cvs/backend.docx
				    headline: "%s"
				""".formatted(FictionalCv.HEADLINE));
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
				m.warnings(), m.noteSupplied())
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
	void applicationsFolderHoldingACvIsRefused() throws Exception {
		// JOBHUNTR_APPLICATIONS_DIR set to the CV folder itself, or to a parent of it.
		Map<String, String> before = fingerprint(CVS);
		String id = add("Platform Engineer", "Example Corp");
		for (Path root : List.of(CVS, BASE)) {
			PackBuilder builder = new PackBuilder(profiles, details, jdbc, drafterReturning(GOOD), embedder::embed,
					noConverter(), root);
			org.assertj.core.api.Assertions.assertThatThrownBy(() -> builder.build(id, null, null))
				.isInstanceOf(PackBuilder.PackException.class)
				.hasMessageContaining("contains your CV")
				.hasMessageContaining("JOBHUNTR_APPLICATIONS_DIR");
			builder.buildQueued(id); // logged, and nothing recorded inside the CV folder
		}
		assertThat(fingerprint(CVS)).isEqualTo(before);
		assertThat(names(CVS)).containsExactlyInAnyOrder("backend.docx", "payments.docx", "snapshot.md");
		assertThat(calls.get()).isZero();
	}

	@Test
	void queuedBuildDoesNotOverwriteAPackMadeMeanwhile() throws Exception {
		String id = add("Platform Engineer", "Example Corp");
		Path folder = Path.of(json(packTools.prepareApplication(id, null, "My own note.")).get("folder").stringValue());
		Map<String, String> before = fingerprint(folder);

		// The worker reaching a job that prepare_application has just built: it checks again before writing.
		builder.buildQueued(id);

		assertThat(fingerprint(folder)).isEqualTo(before);
		assertThat(Files.readString(folder.resolve("cover-note.md"))).isEqualTo("My own note.");
	}

	@Test
	void failedRebuildLeavesThePreviousPackIntact() throws Exception {
		String id = add("Platform Engineer", "Example Corp");
		Path folder = Path.of(json(packTools.prepareApplication(id, null, null)).get("folder").stringValue());
		String cv = "Alex Example CV - Platform Engineer.docx";
		// Something in the folder the builder must refuse to write over: a link where the CV goes.
		Files.delete(folder.resolve(cv));
		Files.createSymbolicLink(folder.resolve(cv), CVS.resolve("snapshot.md"));
		Map<String, String> before = fingerprint(folder);

		CallToolResult r = packTools.prepareApplication(id, null, null);

		assertError(r, "Refusing to write");
		assertThat(fingerprint(folder)).isEqualTo(before);
		assertThat(PackManifest.read(folder).orElseThrow().files()).contains("cover-note.md", "job.md");
	}

	@Test
	void rebuildAfterACaseOnlyTitleChangeKeepsTheNewCv() throws Exception {
		// On a case-insensitive disk (macOS) the old and new CV names are one file.
		String id = add("Platform engineer", "Example Corp");
		Path folder = builder.build(id, null, null).folder();
		retitle(id, "Platform Engineer");

		PackBuilder.Result r = builder.build(id, null, null);

		assertThat(r.files()).contains("Alex Example CV - Platform Engineer.docx");
		for (String f : PackManifest.read(folder).orElseThrow().files()) {
			assertThat(folder.resolve(f)).as(f).isRegularFile();
		}
		assertThat(paragraphs(folder.resolve("Alex Example CV - Platform Engineer.docx")))
			.anyMatch(t -> t.startsWith("Backend Engineer"));
	}

	@Test
	void rebuildFailingPartWayLeavesThePreviousPackIntact() throws Exception {
		String id = add("Platform Engineer", "Example Corp");
		Path folder = builder.build(id, null, null).folder();
		Files.writeString(folder.resolve("my-notes.txt"), "call on Monday");
		Map<String, String> before = fingerprint(folder);
		retitle(id, "Staff Engineer"); // a new CV name, so the CV moves in before the note
		PackBuilder failing = builderFailingOn(PackBuilder.NOTE_FILE);

		org.assertj.core.api.Assertions.assertThatThrownBy(() -> failing.build(id, "payments", null))
			.isInstanceOf(PackBuilder.PackException.class)
			.hasMessageContaining("previous pack was kept");

		assertThat(fingerprint(folder)).isEqualTo(before);
		assertThat(PackManifest.read(folder).orElseThrow().cvVariant()).isNotEqualTo("payments");
		assertThat(names(ROOT)).containsExactly(folder.getFileName().toString()); // staging cleaned up
	}

	@Test
	void firstBuildFailingPartWayLeavesNoHalfFolderAndIsRecorded() throws Exception {
		String id = add("Platform Engineer", "Example Corp");

		builderFailingOn(PackBuilder.NOTE_FILE).buildQueued(id);

		Path folder = builder.existing(id).orElseThrow();
		assertThat(names(folder)).containsExactlyInAnyOrder("job.md", "pack.json");
		assertThat(PackManifest.read(folder).orElseThrow().warnings())
			.anyMatch(w -> w.startsWith("The pack could not be built") && w.contains("prepare_application"));
	}

	@Test
	void prepareApplicationDoesNotWaitForAQueuedBuild() throws Exception {
		String queued = add("Platform Engineer", "Example Corp");
		String asked = add("Data Engineer", "Example Corp");
		java.util.concurrent.CountDownLatch inModel = new java.util.concurrent.CountDownLatch(1);
		java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
		java.util.concurrent.atomic.AtomicBoolean first = new java.util.concurrent.atomic.AtomicBoolean(true);
		PackDrafter slow = new PackDrafter((sys, user) -> {
			if (first.compareAndSet(true, false)) {
				inModel.countDown();
				try {
					release.await(30, java.util.concurrent.TimeUnit.SECONDS);
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
			return GOOD;
		}, "system", "test/model", new TruthCheck(new SkillNormaliser(new NormalisationProperties())));
		PackBuilder shared = new PackBuilder(profiles, details, jdbc, slow, embedder::embed, noConverter(), ROOT);
		Thread worker = new Thread(() -> shared.buildQueued(queued));
		worker.start();
		try {
			assertThat(inModel.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

			// The queued build is waiting on its model call; an interactive build goes ahead regardless.
			PackBuilder.Result r = shared.build(asked, null, "My own note.");

			assertThat(r.coverNote()).isEqualTo("My own note.");
			assertThat(worker.isAlive()).isTrue();
		}
		finally {
			release.countDown();
			worker.join(30_000);
		}
		assertThat(shared.existing(queued)).isPresent();
	}

	@Test
	void applicationsFolderSpelledInAnotherCaseIsStillRefused() throws Exception {
		Path upper = BASE.getParent().resolve(BASE.getFileName().toString().toUpperCase());
		assumeTrue(Files.isDirectory(upper.resolve("cvs")), "the disk is case-sensitive");
		PackBuilder.Originals originals = new PackBuilder.Originals(List.of(CVS.resolve("backend.docx")));

		assertThat(originals.firstUnder(upper.resolve("cvs"))).isPresent();
		assertThat(originals.firstUnder(upper)).isPresent();
		assertThat(originals.firstUnder(ROOT)).isEmpty();
	}

	void retitle(String id, String title) {
		jdbc.sql("update job_posting set title = :t where id = :id").param("t", title).param("id", id).update();
	}

	/** A builder whose first move of a file named {@code name} into a pack folder fails. */
	PackBuilder builderFailingOn(String name) throws IOException {
		return builderFailingOn(name, 1);
	}

	/** A builder whose first {@code times} moves of a file named {@code name} into a pack folder fail. */
	PackBuilder builderFailingOn(String name, int times) throws IOException {
		PackBuilder b = new PackBuilder(profiles, details, jdbc, drafterReturning(GOOD), embedder::embed, noConverter(),
				ROOT);
		AtomicInteger left = new AtomicInteger(times);
		b.mover = (from, to) -> {
			if (to.getFileName().toString().equals(name) && left.getAndDecrement() > 0) {
				throw new IOException("No space left on device");
			}
			Files.move(from, to);
		};
		return b;
	}

	@Test
	void suppliedNoteIsKeptByARebuildWithoutOne() throws Exception {
		String id = add("Platform Engineer", "Example Corp");
		Path folder = Path.of(json(packTools.prepareApplication(id, "backend", "My own note.")).get("folder").stringValue());

		JsonNode again = json(packTools.prepareApplication(id, "payments", null));

		assertThat(Files.readString(folder.resolve("cover-note.md"))).isEqualTo("My own note.");
		assertThat(again.get("cover_note").stringValue()).isEqualTo("My own note.");
		assertThat(strings(again.get("warnings"))).anyMatch(w -> w.startsWith("Kept your own cover note"));
		assertThat(PackManifest.read(folder).orElseThrow().noteSupplied()).isTrue();
		assertThat(PackManifest.read(folder).orElseThrow().cvVariant()).isEqualTo("payments");

		// Kept even when drafting fails; deleting the file asks for a drafted one.
		modelDown = true;
		json(packTools.prepareApplication(id, null, null));
		assertThat(Files.readString(folder.resolve("cover-note.md"))).isEqualTo("My own note.");
		modelDown = false;
		Files.delete(folder.resolve("cover-note.md"));
		JsonNode drafted = json(packTools.prepareApplication(id, null, null));
		assertThat(drafted.get("cover_note").stringValue()).startsWith("Hi,");
		assertThat(PackManifest.read(folder).orElseThrow().noteSupplied()).isFalse();
	}

	@Test
	void oldFilesThatCannotBePutBackAreKeptAndNamed() throws Exception {
		String id = add("Platform Engineer", "Example Corp");
		Path folder = builder.build(id, null, null).folder();
		String oldNote = Files.readString(folder.resolve("cover-note.md"));
		// Moving the new note in fails, and so does putting the old one back.
		PackBuilder failing = builderFailingOn(PackBuilder.NOTE_FILE, 2);

		Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(() -> failing.build(id, null, "New note."));

		assertThat(thrown).isInstanceOf(PackBuilder.PackException.class).hasMessageContaining("could not be put back");
		Path kept = Path.of(thrown.getMessage().replaceFirst("(?s).*kept in (.*?) \\(index\\.txt.*", "$1"));
		String index = Files.readString(kept.resolve("index.txt"));
		String entry = index.lines().filter(l -> l.endsWith("cover-note.md")).findFirst().orElseThrow();
		assertThat(Files.readString(kept.resolve(entry.substring(0, entry.indexOf(" -> "))))).isEqualTo(oldNote);
	}

	@Test
	void recentShortlistingsAreQueuedAgainAfterARestart() throws Exception {
		String recent = add("Platform Engineer", "Example Corp");
		String old = add("Data Engineer", "Example Corp");
		shortlistedAt(recent, Instant.now().minus(Duration.ofDays(2)));
		shortlistedAt(old, Instant.now().minus(Duration.ofDays(30)));

		queue.requeueAfterStart();
		awaitIdle();

		assertThat(builder.existing(recent)).isPresent();
		assertThat(builder.existing(old)).as("older shortlistings cost nothing at start").isEmpty();
	}

	@Test
	void aQueuedBuildStoppedAtShutdownWritesNothing() throws Exception {
		String id = add("Platform Engineer", "Example Corp");
		PackBuilder stopped = new PackBuilder(profiles, details, jdbc, drafterReturning(GOOD), embedder::embed,
				noConverter(), ROOT);
		stopped.stop();

		stopped.buildQueued(id);

		assertThat(names(ROOT)).isEmpty(); // no pack and no failure record, so the next start queues it again
	}

	/** The status as a restart finds it: stored, with its event, but never queued in this run. */
	void shortlistedAt(String id, Instant at) {
		jdbc.sql("update job_posting set status = 'SHORTLISTED' where id = :id").param("id", id).update();
		jdbc.sql("insert into job_status_event (job_id, status, at) values (:id, 'SHORTLISTED', :at)")
			.param("id", id)
			.param("at", Timestamp.from(at))
			.update();
	}

	@Autowired
	PackBuilder builder;

	static PackDrafter drafterReturning(String answer) throws IOException {
		return new PackDrafter((s, u) -> {
			calls.incrementAndGet();
			return answer;
		}, "system", "test/model", new TruthCheck(new SkillNormaliser(new NormalisationProperties())));
	}

	static PdfRenderer noConverter() {
		return new PdfRenderer(new PdfRenderer.Lookup(null, "No PDF was made: " + PdfRenderer.HOW_TO),
				BASE.resolve("lo-profile"), Duration.ofSeconds(30));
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
