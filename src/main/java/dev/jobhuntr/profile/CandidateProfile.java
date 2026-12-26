package dev.jobhuntr.profile;

import java.util.List;

import dev.jobhuntr.domain.Engagement;
import dev.jobhuntr.domain.WorkMode;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * The user's profile (candidate-profile spec), read from YAML with snake_case keys. Fields that supply
 * search defaults are nullable: null means "no default". work_modes defaults to [REMOTE].
 *
 * <p>
 * {@code name}, {@code cv_snapshot} and {@code cv_variants} are optional and only used for application
 * packs (application-pack change); without {@code cv_variants}, packs are off.
 */
public record CandidateProfile(String homeCountry, String timezone, Integer minRateUsdDay,
		List<Engagement> engagements, List<WorkMode> workModes, List<String> coreSkills, List<String> avoid,
		String notes, @JsonDeserialize(using = LenientText.class) String name,
		@JsonDeserialize(using = LenientText.class) String cvSnapshot, CvVariants cvVariants) {

	public CandidateProfile {
		homeCountry = homeCountry == null ? null : homeCountry.trim().toUpperCase(java.util.Locale.ROOT);
		engagements = engagements == null ? null : List.copyOf(engagements);
		workModes = (workModes == null || workModes.isEmpty()) ? List.of(WorkMode.REMOTE) : List.copyOf(workModes);
		coreSkills = coreSkills == null ? List.of() : List.copyOf(coreSkills);
		avoid = avoid == null ? List.of() : List.copyOf(avoid);
		name = name == null || name.isBlank() ? null : name.strip();
		cvSnapshot = cvSnapshot == null || cvSnapshot.isBlank() ? null : cvSnapshot.strip();
		cvVariants = cvVariants == null ? CvVariants.NONE : cvVariants;
	}

	/** Whether application packs are on: at least one CV variant with both a docx and a headline. */
	public boolean packsEnabled() {
		return cvVariants.entries().stream().anyMatch(v -> v.docx() != null && v.headline() != null);
	}

}
