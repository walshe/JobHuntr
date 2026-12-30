package dev.jobhuntr.profile;

import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import dev.jobhuntr.domain.Engagement;
import dev.jobhuntr.domain.WorkMode;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * The user's profile (candidate-profile spec), read from YAML with snake_case keys. Fields that supply
 * search defaults are nullable: null means "no default". work_modes defaults to [REMOTE].
 *
 * <p>
 * {@code also_eligible_for} lists other countries whose postings the user can take while living in
 * {@code home_country} (also-eligible-countries change). {@code max_posting_age_days} keeps old unreviewed
 * postings out of searches (max-posting-age change).
 *
 * <p>
 * {@code name}, {@code cv_snapshot} and {@code cv_variants} are optional and only used for application
 * packs (application-pack change); without {@code cv_variants}, packs are off.
 */
public record CandidateProfile(String homeCountry, String timezone, Integer minRateUsdDay,
		List<Engagement> engagements, List<WorkMode> workModes, List<String> coreSkills, List<String> avoid,
		String notes, @JsonDeserialize(using = LenientText.class) String name,
		@JsonDeserialize(using = LenientText.class) String cvSnapshot, CvVariants cvVariants,
		List<String> alsoEligibleFor, Integer maxPostingAgeDays) {

	public static final int MAX_POSTING_AGE_DAYS = 60;

	public CandidateProfile {
		homeCountry = homeCountry == null ? null : homeCountry.trim().toUpperCase(Locale.ROOT);
		alsoEligibleFor = alsoEligibleFor == null ? List.of()
				: alsoEligibleFor.stream().map(c -> c == null ? "" : c.trim().toUpperCase(Locale.ROOT)).toList();
		engagements = engagements == null ? null : List.copyOf(engagements);
		workModes = (workModes == null || workModes.isEmpty()) ? List.of(WorkMode.REMOTE) : List.copyOf(workModes);
		coreSkills = coreSkills == null ? List.of() : List.copyOf(coreSkills);
		avoid = avoid == null ? List.of() : List.copyOf(avoid);
		name = name == null || name.isBlank() ? null : name.strip();
		cvSnapshot = cvSnapshot == null || cvSnapshot.isBlank() ? null : cvSnapshot.strip();
		cvVariants = cvVariants == null ? CvVariants.NONE : cvVariants;
	}

	/** The countries searches check eligibility for by default: home_country, then also_eligible_for. */
	public List<String> eligibleCountries() {
		return Stream.concat(Stream.ofNullable(homeCountry), alsoEligibleFor.stream()).distinct().toList();
	}

	/** Whether application packs are on: at least one CV variant with both a docx and a headline. */
	public boolean packsEnabled() {
		return cvVariants.entries().stream().anyMatch(CvVariant::usable);
	}

}
