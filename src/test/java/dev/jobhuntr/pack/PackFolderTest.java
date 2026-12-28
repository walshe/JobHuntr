package dev.jobhuntr.pack;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import dev.jobhuntr.store.JobDetails;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/** application-pack spec, "Pack folder and files". All names are fictional. */
class PackFolderTest {

	@TempDir
	Path dir;

	@Test
	void namesFromTheJobAndProfile() {
		assertThat(PackFolder.folderName("Acme Ltd", "Senior AI Engineer (Contract)", "jp_7f3k2q"))
			.isEqualTo("acme-ltd-senior-ai-engineer-contract-jp_7f3k2q");
		assertThat(PackFolder.cvBaseName("Alex Example", "Senior AI Engineer (Contract)"))
			.isEqualTo("Alex Example CV - Senior AI Engineer (Contract)");
	}

	@Test
	void noNameInProfile() {
		assertThat(PackFolder.cvBaseName(null, "Senior AI Engineer")).isEqualTo("CV - Senior AI Engineer");
		assertThat(PackFolder.cvBaseName("  ", "Senior AI Engineer")).isEqualTo("CV - Senior AI Engineer");
	}

	@Test
	void fileNamesLoseCharactersNotAllowed() {
		assertThat(PackFolder.cvBaseName("Alex Example", "Go/Rust Engineer: Payments | \"Remote\"?"))
			.isEqualTo("Alex Example CV - Go Rust Engineer Payments Remote");
		assertThat(PackFolder.cvBaseName(null, "..hidden")).isEqualTo("CV - ..hidden");
		assertThat(PackFolder.cvBaseName("..Alex", null)).isEqualTo("Alex CV");
	}

	@Test
	void folderNamesAreAsciiCollapsedAndShort() {
		assertThat(PackFolder.folderName("Zürich Café  GmbH", "Ingénieur -- Données!!", "jp_abc123"))
			.isEqualTo("zurich-cafe-gmbh-ingenieur-donnees-jp_abc123");
		assertThat(PackFolder.folderName(null, "Engineer", "jp_abc123")).isEqualTo("engineer-jp_abc123");
		assertThat(PackFolder.folderName("", "", "jp_abc123")).isEqualTo("jp_abc123");
		assertThat(PackFolder.folderName("株式会社", "エンジニア", "jp_abc123")).isEqualTo("jp_abc123");

		String longName = PackFolder.folderName("The Very Long Example Company Name International Holdings Ltd",
				"Senior Staff Principal Distributed Systems and Platform Reliability Engineer for Payments and Ledgers",
				"jp_abc123");
		assertThat(longName).hasSizeLessThan(100).endsWith("-jp_abc123").startsWith("the-very-long-example-company");
		assertThat(longName).doesNotContain("--").matches("[a-z0-9_-]+");
	}

	@Test
	void titleChangesAfterAPackExists() throws IOException {
		Path root = dir.resolve("applications");
		Files.createDirectories(root.resolve("acme-ltd-senior-ai-engineer-contract-jp_7f3k2q"));
		Files.createDirectories(root.resolve("acme-ltd-other-jp_zzzzzz"));
		Files.writeString(root.resolve("notes-jp_7f3k2q"), "a file, not a folder");

		assertThat(PackFolder.find(root, "jp_7f3k2q"))
			.contains(root.resolve("acme-ltd-senior-ai-engineer-contract-jp_7f3k2q"));
		assertThat(PackFolder.find(root, "jp_000000")).isEmpty();
		assertThat(PackFolder.find(dir.resolve("missing"), "jp_7f3k2q")).isEmpty();
	}

	@Test
	void defaultRootIsOutsideTheRepoAndTildeIsExpanded() {
		String home = System.getProperty("user.home");
		assertThat(PackFolder.root(null)).isEqualTo(Path.of(home, "JobHuntr", "applications"));
		assertThat(PackFolder.root(" ")).isEqualTo(Path.of(home, "JobHuntr", "applications"));
		assertThat(PackFolder.root("~/packs")).isEqualTo(Path.of(home, "packs"));
		assertThat(PackFolder.root("/tmp/x/../packs")).isEqualTo(Path.of("/tmp/packs"));
		assertThat(PackFolder.root(null).startsWith(Path.of("").toAbsolutePath())).isFalse();
	}

	@Test
	void jobMarkdownHasThePostingDetails() {
		JobDetails.Detail d = new JobDetails.Detail("jp_7f3k2q", "remotive", "123", "https://example.com/jobs/1",
				"Senior AI Engineer (Contract)", "Acme Ltd", "CONTRACT", "REMOTE", "€600/day", null, null, "EUR", "DAY",
				new BigDecimal("648.4"), "HIGH", "REGION", List.of("EU", "UK"), null, List.of("Java"), "summary",
				"Build agentic systems.\n\nSix months, outside IR35.", Instant.now(), Instant.now(), Instant.now(),
				"SHORTLISTED", List.of(), "v1", List.of(), List.of());

		String md = PackFolder.jobMarkdown(d);

		assertThat(md).startsWith("# Senior AI Engineer (Contract)\n")
			.contains("- **Company:** Acme Ltd")
			.contains("- **Link:** https://example.com/jobs/1")
			.contains("- **Engagement:** CONTRACT")
			.contains("- **Rate:** €600/day (about $648/day)")
			.contains("- **Remote scope:** REGION")
			.contains("- **Allowed regions:** EU, UK")
			.contains("## Description\n\nBuild agentic systems.\n\nSix months, outside IR35.");
	}

	@Test
	void longTitlesInMultiByteScriptsFitAFileName() {
		String title = "高级平台工程师".repeat(15) + "😀"; // 105 CJK characters (3 bytes each), then 4 bytes
		String base = PackFolder.cvBaseName("Alex Example", title);

		assertThat((base + ".docx").getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(255);
		assertThat(base.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
			.isLessThanOrEqualTo(PackFolder.MAX_FILE_BYTES);
		assertThat(base).startsWith("Alex Example CV - 高级平台工程师");
		assertThat(PackFolder.cutBytes("a😀", 3)).isEqualTo("a"); // never half a character
		assertThat(PackFolder.cvBaseName("Alex Example", "Platform Engineer")).isEqualTo("Alex Example CV - Platform Engineer");
	}

	@Test
	void manifestRoundTrips() throws IOException {
		PackManifest m = new PackManifest("jp_7f3k2q", "agentic", false, Map.of("agentic", 0.61, "ai", 0.42),
				"Platform Engineer  |  Payments", "application-v1", "example/model", Instant.parse("2026-12-27T10:00:00Z"),
				PackFolder.generatedFiles("Alex Example CV - Engineer", true, true), List.of("No PDF was made"), false);

		m.write(dir.resolve("pack"));

		String json = Files.readString(dir.resolve("pack/pack.json"));
		assertThat(json).contains("\"job_id\" : \"jp_7f3k2q\"").contains("\"built_at\" : \"2026-12-27T10:00:00Z\"");
		assertThat(PackManifest.read(dir.resolve("pack"))).contains(m);
		assertThat(m.files()).containsExactly("Alex Example CV - Engineer.docx", "Alex Example CV - Engineer.pdf",
				"cover-note.md", "job.md", "pack.json");
	}

	@Test
	void brokenManifestReadsAsMissing() throws IOException {
		Files.writeString(dir.resolve("pack.json"), "{ not json");

		assertThat(PackManifest.read(dir)).isEmpty();
		assertThat(PackManifest.read(dir.resolve("nowhere"))).isEmpty();
	}

}
