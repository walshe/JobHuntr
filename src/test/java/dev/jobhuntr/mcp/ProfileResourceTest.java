package dev.jobhuntr.mcp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import dev.jobhuntr.profile.ProfileService;
import dev.jobhuntr.profile.ProfileState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/** The application packs section of {@code profile://me} (candidate-profile spec). Fictional files. */
class ProfileResourceTest {

	@TempDir
	Path dir;

	@Test
	void profileResourceShowsVariantsAndProblems() throws IOException {
		Files.writeString(dir.resolve("backend.docx"), "x");
		ProfileState s = load("""
				cv_variants:
				  - {name: backend, docx: backend.docx, headline: Engineer, description: Backend roles}
				  - {name: ai, docx: ai.docx, headline: AI Engineer, description: AI roles}
				""");

		String md = JobhuntrResources.profileMarkdown(s);

		assertThat(md).contains("## Application packs")
			.contains("CV variant `backend`:** " + dir.resolve("backend.docx") + " (Backend roles)")
			.contains("CV variant `ai`:**")
			.contains("**Problems**")
			.contains("'ai' docx file not found");
	}

	@Test
	void profileResourceSaysPacksAreOffWithoutVariants() throws IOException {
		String md = JobhuntrResources.profileMarkdown(load("home_country: IE\n"));

		assertThat(md).contains("## Application packs").contains("Off: add `cv_variants`").doesNotContain("Problems");
	}

	@Test
	void profileResourceSurvivesUnusablePaths() throws IOException {
		String md = JobhuntrResources.profileMarkdown(load("""
				cv_snapshot: "bad\\0name.md"
				cv_variants:
				  - {name: root, docx: /, headline: H, description: d}
				  - {name: nul, docx: "cv\\0.docx", headline: H, description: d}
				"""));

		assertThat(md).contains("## Application packs").contains("CV variant `root`").contains("CV variant `nul`")
			.contains("not a usable path");
	}

	@Test
	void profileResourceShowsVariantProblemsEvenWhenPacksAreOff() throws IOException {
		String md = JobhuntrResources.profileMarkdown(load("min_rate_usd_day: 600\ncv_variants: backend.docx\n"));

		assertThat(md).contains("Status:** loaded")
			.contains("Off: add `cv_variants`")
			.contains("**Problems**")
			.contains("cv_variants must be a list");
	}

	@Test
	void profileResourceSaysPacksAreOffWhenNoVariantIsUsable() throws IOException {
		String md = JobhuntrResources.profileMarkdown(load("""
				cv_variants:
				  - {name: a, headline: H, description: d}
				"""));

		assertThat(md).contains("Off: no CV variant has a `name`, a `docx` and a `headline`")
			.contains("CV variant `a`:** (no docx)")
			.contains("'a' has no docx path");
	}

	private ProfileState load(String yaml) throws IOException {
		Path f = dir.resolve("profile.yaml");
		Files.writeString(f, yaml);
		return new ProfileService(f).current();
	}

}
