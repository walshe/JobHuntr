package dev.jobhuntr.profile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import dev.jobhuntr.domain.Engagement;
import dev.jobhuntr.domain.WorkMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/** Scenarios from the candidate-profile spec, plus loader edge cases. */
class ProfileServiceTest {

	@TempDir
	Path dir;

	@Test
	void exampleProfileInRepoIsValid() {
		ProfileState s = new ProfileService(Path.of("profile.example.yaml")).current();
		assertThat(s.error()).isNull();
		CandidateProfile p = s.profile();
		assertThat(p.homeCountry()).isEqualTo("IE");
		assertThat(p.timezone()).isEqualTo("Europe/Dublin");
		assertThat(p.minRateUsdDay()).isEqualTo(500);
		assertThat(p.engagements()).containsExactly(Engagement.CONTRACT, Engagement.FREELANCE);
		assertThat(p.workModes()).containsExactly(WorkMode.REMOTE);
		assertThat(p.coreSkills()).contains("java", "kafka");
		assertThat(p.notes()).isNotBlank();
	}

	@Test
	void editedProfileTakesEffectWithoutRestart() throws IOException {
		Path f = write("home_country: IE\nmin_rate_usd_day: 500\n");
		ProfileService svc = new ProfileService(f);
		assertThat(svc.current().profile().minRateUsdDay()).isEqualTo(500);

		Files.writeString(f, "home_country: IE\nmin_rate_usd_day: 600\n");
		assertThat(svc.current().profile().minRateUsdDay()).isEqualTo(600);
	}

	@Test
	void unchangedFileIsNotReparsed() throws IOException {
		ProfileService svc = new ProfileService(write("home_country: IE\n"));
		assertThat(svc.current()).isSameAs(svc.current());
	}

	@Test
	void missingFileGivesNoProfileAndAHelpfulError() {
		ProfileState s = new ProfileService(dir.resolve("profile.yaml")).current();
		assertThat(s.ok()).isFalse();
		assertThat(s.error()).contains("not found").contains("profile.example.yaml");
	}

	@Test
	void unparseableYamlIsReported() throws IOException {
		ProfileState s = new ProfileService(write("home_country: [IE\n")).current();
		assertThat(s.ok()).isFalse();
		assertThat(s.error()).startsWith("Profile is invalid");
		assertThat(s.rawText()).contains("home_country");
	}

	@Test
	void unknownFieldIsNamed() throws IOException {
		ProfileState s = new ProfileService(write("home_country: IE\nmin_rate: 500\n")).current();
		assertThat(s.error()).contains("unknown field 'min_rate'").contains("min_rate_usd_day");
	}

	@Test
	void maxPostingAgeIsOneToSixtyDays() throws IOException {
		assertThat(new ProfileService(write("max_posting_age_days: 14\n")).current().profile().maxPostingAgeDays())
			.isEqualTo(14);
		assertThat(new ProfileService(write("max_posting_age_days: 0\n")).current().error())
			.contains("max_posting_age_days must be 1 to 60");
		assertThat(new ProfileService(write("max_posting_age_days: 60\n")).current().ok()).isTrue();
		assertThat(new ProfileService(write("max_posting_age_days: 61\n")).current().error())
			.contains("max_posting_age_days must be 1 to 60");
	}

	@Test
	void badEnumListsAllowedValues() throws IOException {
		ProfileState s = new ProfileService(write("engagements: [CONTRACT, GIG]\n")).current();
		assertThat(s.error()).contains("'GIG'").contains("FREELANCE");
	}

	@Test
	void enumValuesAreCaseInsensitive() throws IOException {
		ProfileState s = new ProfileService(write("engagements: [contract]\nwork_modes: [remote, hybrid]\n")).current();
		assertThat(s.profile().engagements()).containsExactly(Engagement.CONTRACT);
		assertThat(s.profile().workModes()).containsExactly(WorkMode.REMOTE, WorkMode.HYBRID);
	}

	@Test
	void invalidCountryAndTimezoneAreReported() throws IOException {
		ProfileState s = new ProfileService(write("home_country: Ireland\ntimezone: Dublin\n")).current();
		assertThat(s.error()).contains("home_country 'IRELAND'").contains("timezone 'Dublin'");
	}

	@Test
	void otherEligibleCountriesComeAfterHome() throws IOException {
		CandidateProfile p = new ProfileService(write("home_country: IE\nalso_eligible_for: [gb, IE]\n")).current().profile();
		assertThat(p.eligibleCountries()).containsExactly("IE", "GB");

		ProfileState bad = new ProfileService(write("home_country: IE\nalso_eligible_for: [UK]\n")).current();
		assertThat(bad.error()).contains("also_eligible_for 'UK'").contains("GB for the UK");
	}

	@Test
	void workModesDefaultToRemoteAndOmittedDefaultsStayNull() throws IOException {
		CandidateProfile p = new ProfileService(write("home_country: ie\n")).current().profile();
		assertThat(p.homeCountry()).isEqualTo("IE");
		assertThat(p.workModes()).isEqualTo(List.of(WorkMode.REMOTE));
		assertThat(p.engagements()).isNull();
		assertThat(p.minRateUsdDay()).isNull();
	}

	@Test
	void emptyFileIsReported() throws IOException {
		assertThat(new ProfileService(write("")).current().error()).contains("empty");
	}

	@Test
	void fixingABrokenFileRecovers() throws IOException {
		Path f = write("min_rate_usd_day: lots\n");
		ProfileService svc = new ProfileService(f);
		assertThat(svc.current().ok()).isFalse();
		Files.writeString(f, "min_rate_usd_day: 450\n");
		assertThat(svc.current().profile().minRateUsdDay()).isEqualTo(450);
	}

	@Test
	void deletingTheFileIsNoticed() throws IOException {
		Path f = write("home_country: IE\n");
		ProfileService svc = new ProfileService(f);
		assertThat(svc.current().ok()).isTrue();
		Files.delete(f);
		assertThat(svc.current().ok()).isFalse();
	}

	private Path write(String yaml) throws IOException {
		Path f = dir.resolve("profile.yaml");
		Files.writeString(f, yaml);
		return f;
	}

}
