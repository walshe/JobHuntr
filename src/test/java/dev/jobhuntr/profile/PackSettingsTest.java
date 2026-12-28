package dev.jobhuntr.profile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The application-pack fields of the profile (candidate-profile spec, "CV variants declared" and "CV
 * variant file missing"): parsing, path resolution, and problems reported as warnings that leave the
 * search defaults in place. All names and files are fictional.
 */
class PackSettingsTest {

	@TempDir
	Path dir;

	@Test
	void variantsAndPackFieldsParse() throws IOException {
		Files.createDirectories(dir.resolve("cv"));
		Files.writeString(dir.resolve("cv/backend.docx"), "x");
		Files.writeString(dir.resolve("cv/ai.docx"), "x");
		Files.writeString(dir.resolve("cv/snapshot.md"), "# Alex Example");
		ProfileState s = load("""
				home_country: IE
				name: Alex Example
				cv_snapshot: cv/snapshot.md
				cv_variants:
				  - name: backend
				    docx: cv/backend.docx
				    headline: "Software Engineer  |  Payments Systems, Go, Postgres"
				    description: Backend and platform roles
				  - name: ai
				    docx: cv/ai.docx
				    headline: AI Engineer
				    description: AI and agentic systems roles
				""");

		assertThat(s.error()).isNull();
		CandidateProfile p = s.profile();
		assertThat(p.name()).isEqualTo("Alex Example");
		assertThat(p.packsEnabled()).isTrue();
		assertThat(p.cvVariants().entries()).extracting(CvVariant::name).containsExactly("backend", "ai");
		assertThat(p.cvVariants().entries().get(0).headline()).isEqualTo("Software Engineer  |  Payments Systems, Go, Postgres");
		assertThat(PackSettings.resolve(p.cvSnapshot(), s.path())).isEqualTo(dir.resolve("cv/snapshot.md"));
		assertThat(PackSettings.problems(p, s.path())).isEmpty();
	}

	@Test
	void profileWithoutPackFieldsIsUnchanged() throws IOException {
		CandidateProfile p = load("home_country: IE\nmin_rate_usd_day: 500\n").profile();

		assertThat(p.packsEnabled()).isFalse();
		assertThat(p.cvVariants().entries()).isEmpty();
		assertThat(p.name()).isNull();
		assertThat(p.cvSnapshot()).isNull();
		assertThat(PackSettings.problems(p, dir.resolve("profile.yaml"))).isEmpty();
	}

	@Test
	void missingCvFileIsAWarningAndTheProfileStillLoads() throws IOException {
		ProfileState s = load("""
				min_rate_usd_day: 600
				cv_variants:
				  - name: backend
				    docx: cv/missing.docx
				    headline: Software Engineer
				    description: Backend roles
				""");

		assertThat(s.ok()).isTrue();
		assertThat(s.profile().minRateUsdDay()).isEqualTo(600);
		assertThat(PackSettings.problems(s.profile(), s.path()))
			.anySatisfy(problem -> assertThat(problem).contains("'backend'")
				.contains("not found")
				.contains(dir.resolve("cv/missing.docx").toString()));
	}

	@Test
	void fileThatAppearsLaterIsPickedUpWithoutEditingTheProfile() throws IOException {
		ProfileService svc = new ProfileService(write("""
				cv_variants:
				  - {name: backend, docx: backend.docx, headline: Engineer, description: Backend roles}
				"""));
		assertThat(PackSettings.problems(svc.current().profile(), svc.current().path()))
			.anySatisfy(p -> assertThat(p).contains("docx file not found"));

		Files.writeString(dir.resolve("backend.docx"), "x");

		assertThat(PackSettings.problems(svc.current().profile(), svc.current().path()))
			.noneSatisfy(p -> assertThat(p).contains("docx file not found"));
	}

	@Test
	void eachVariantProblemIsNamed() throws IOException {
		ProfileState s = load("""
				cv_snapshot: nowhere.md
				cv_variants:
				  - {docx: a.docx, headline: Engineer, description: x}
				  - {name: dup, docx: cv.pdf, headline: Engineer, description: x}
				  - {name: DUP, headline: Engineer, description: x}
				  - {name: bare, docx: b.docx}
				""");

		assertThat(s.ok()).isTrue();
		assertThat(PackSettings.problems(s.profile(), s.path())).satisfiesExactlyInAnyOrder(
				p -> assertThat(p).contains("cv_snapshot file not found").contains("nowhere.md"),
				p -> assertThat(p).contains("entry 1").contains("no name"),
				p -> assertThat(p).contains("entry 1").contains("docx file not found"),
				p -> assertThat(p).contains("'dup'").contains("must be a .docx"),
				p -> assertThat(p).contains("'DUP'").contains("more than once"),
				p -> assertThat(p).contains("'DUP'").contains("no docx path"),
				p -> assertThat(p).contains("'bare'").contains("no headline"),
				p -> assertThat(p).contains("'bare'").contains("docx file not found"),
				p -> assertThat(p).contains("'bare'").contains("no description"));
	}

	@Test
	void variantsWithoutSnapshotAreToldFactsComeFromTheProfileOnly() throws IOException {
		Files.writeString(dir.resolve("a.docx"), "x");
		ProfileState s = load("""
				cv_variants:
				  - {name: a, docx: a.docx, headline: Engineer, description: x}
				""");

		assertThat(PackSettings.problems(s.profile(), s.path())).singleElement()
			.satisfies(p -> assertThat(p).contains("cv_snapshot is not set"));
	}

	/** Design D9: a typo in CV settings is a pack warning; the profile, and its search defaults, still load. */
	@Test
	void misspeltVariantFieldIsAWarningNotAProfileError() throws IOException {
		ProfileState s = load("""
				min_rate_usd_day: 600
				cv_variants:
				  - {name: a, docx: a.docx, headlin: Engineer, description: x}
				""");

		assertThat(s.ok()).isTrue();
		assertThat(s.profile().minRateUsdDay()).isEqualTo(600);
		assertThat(PackSettings.problems(s.profile(), s.path()))
			.anySatisfy(p -> assertThat(p).contains("'a'").contains("unknown field 'headlin'").contains("headline"))
			.anySatisfy(p -> assertThat(p).contains("'a'").contains("no headline"));
	}

	@Test
	void wronglyShapedVariantsAreWarningsNotProfileErrors() throws IOException {
		ProfileState notAList = load("min_rate_usd_day: 600\ncv_variants: backend.docx\n");
		assertThat(notAList.ok()).isTrue();
		assertThat(notAList.profile().minRateUsdDay()).isEqualTo(600);
		assertThat(notAList.profile().packsEnabled()).isFalse();
		assertThat(notAList.profile().cvVariants().issues()).singleElement()
			.satisfies(p -> assertThat(p).contains("must be a list").contains("packs are off"));

		ProfileState aMapping = load("cv_variants: {name: a, docx: a.docx}\n");
		assertThat(aMapping.ok()).isTrue();
		assertThat(aMapping.profile().cvVariants().issues()).singleElement()
			.satisfies(p -> assertThat(p).contains("must be a list").contains("a mapping"));

		ProfileState badEntries = load("""
				cv_variants:
				  - just-a-string
				  - {name: a, docx: [x.docx], headline: H, description: d}
				""");
		assertThat(badEntries.ok()).isTrue();
		assertThat(badEntries.profile().cvVariants().entries()).extracting(CvVariant::name).containsExactly("a");
		assertThat(PackSettings.problems(badEntries.profile(), badEntries.path()))
			.anySatisfy(p -> assertThat(p).contains("entry 1").contains("must be a mapping"))
			.anySatisfy(p -> assertThat(p).contains("'a'").contains("'docx' must be text"))
			.anySatisfy(p -> assertThat(p).contains("'a'").contains("no docx path"));
	}

	@Test
	void wronglyShapedNameOrSnapshotIsAWarningNotAProfileError() throws IOException {
		ProfileState s = load("""
				min_rate_usd_day: 600
				name: {first: Alex}
				cv_snapshot: [cv/a.md]
				""");

		assertThat(s.ok()).isTrue();
		assertThat(s.profile().minRateUsdDay()).isEqualTo(600);
		assertThat(s.profile().name()).isNull();
		assertThat(s.profile().cvSnapshot()).isNull();
		assertThat(PackSettings.problems(s))
			.anySatisfy(p -> assertThat(p).contains("name must be text").contains("a mapping"))
			.anySatisfy(p -> assertThat(p).contains("cv_snapshot must be text").contains("a list"));
	}

	/** A variant needs a docx and a headline to be usable; packs are on only when one is. */
	@Test
	void variantsWithNothingUsableLeavePacksOff() throws IOException {
		ProfileState empty = load("cv_variants: [{}]\n");
		assertThat(empty.profile().packsEnabled()).isFalse();
		assertThat(empty.profile().cvVariants().entries()).isEmpty();
		assertThat(PackSettings.problems(empty)).anySatisfy(p -> assertThat(p).contains("entry 1").contains("ignored"));

		ProfileState misspelt = load("cv_variants: [{nme: a, dox: a.docx}]\n");
		assertThat(misspelt.profile().packsEnabled()).isFalse();
		assertThat(PackSettings.problems(misspelt)).anySatisfy(p -> assertThat(p).contains("unknown field 'nme'"));

		ProfileState noDocx = load("cv_variants: [{name: a, headline: H, description: d}]\n");
		assertThat(noDocx.profile().packsEnabled()).as("a variant without a docx can't be used").isFalse();

		ProfileState noName = load("cv_variants: [{docx: a.docx, headline: H, description: d}]\n");
		assertThat(noName.profile().packsEnabled()).as("a variant without a name can't be used").isFalse();
	}

	@Test
	void emptyVariantsMeanPacksOff() throws IOException {
		assertThat(load("cv_variants:\n").profile().packsEnabled()).isFalse();
		assertThat(load("cv_variants: []\n").profile().packsEnabled()).isFalse();
	}

	/** An odd path is a problem line, never an exception that takes down profile://me. */
	@Test
	void unusablePathsAreProblemsNotCrashes() throws IOException {
		ProfileState s = load("""
				cv_snapshot: "bad\\0name.md"
				cv_variants:
				  - {name: root, docx: /, headline: H, description: d}
				  - {name: nul, docx: "cv\\0.docx", headline: H, description: d}
				""");

		assertThat(s.ok()).isTrue();
		assertThat(PackSettings.problems(s.profile(), s.path())).satisfiesExactlyInAnyOrder(
				p -> assertThat(p).contains("cv_snapshot").contains("not a usable path"),
				p -> assertThat(p).contains("'root'").contains("must be a .docx"),
				p -> assertThat(p).contains("'nul'").contains("not a usable path"));
	}

	/** The commented-out example in profile.example.yaml, uncommented, must be a valid profile. */
	@Test
	void exampleCvSettingsParseWhenUncommented() throws IOException {
		String example = Files.readString(Path.of("profile.example.yaml"))
			.replaceAll("(?m)^#(name|cv_snapshot|cv_variants|  )", "$1");
		ProfileState s = load(example);

		assertThat(s.error()).isNull();
		assertThat(s.profile().name()).isEqualTo("Alex Example");
		assertThat(s.profile().cvVariants().entries()).extracting(CvVariant::name).containsExactly("backend", "ai");
		assertThat(s.profile().cvVariants().entries()).allSatisfy(v -> assertThat(v.headline()).isNotNull());
	}

	@Test
	void pathsResolveHomeRelativeAndAbsolute() {
		Path profile = dir.resolve("profile.yaml");
		String home = System.getProperty("user.home");

		assertThat(PackSettings.resolve("~/cv/a.docx", profile)).isEqualTo(Path.of(home, "cv/a.docx"));
		assertThat(PackSettings.resolve("~", profile)).isEqualTo(Path.of(home));
		assertThat(PackSettings.resolve("cv/a.docx", profile)).isEqualTo(dir.resolve("cv/a.docx"));
		assertThat(PackSettings.resolve("../a.docx", profile)).isEqualTo(dir.getParent().resolve("a.docx"));
		assertThat(PackSettings.resolve("/abs/a.docx", profile)).isEqualTo(Path.of("/abs/a.docx"));
		assertThat(PackSettings.resolve("~other/a.docx", profile)).as("only ~ and ~/ mean home")
			.isEqualTo(dir.resolve("~other/a.docx"));
	}

	private ProfileState load(String yaml) throws IOException {
		return new ProfileService(write(yaml)).current();
	}

	private Path write(String yaml) throws IOException {
		Path f = dir.resolve("profile.yaml");
		Files.writeString(f, yaml);
		return f;
	}

}
