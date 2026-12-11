package dev.jobhuntr.profile;

import java.util.List;

import dev.jobhuntr.domain.Engagement;
import dev.jobhuntr.domain.WorkMode;

/**
 * The user's profile (candidate-profile spec), read from YAML with snake_case keys. Fields that supply
 * search defaults are nullable: null means "no default". work_modes defaults to [REMOTE].
 */
public record CandidateProfile(String homeCountry, String timezone, Integer minRateUsdDay,
		List<Engagement> engagements, List<WorkMode> workModes, List<String> coreSkills, List<String> avoid,
		String notes) {

	public CandidateProfile {
		homeCountry = homeCountry == null ? null : homeCountry.trim().toUpperCase(java.util.Locale.ROOT);
		engagements = engagements == null ? null : List.copyOf(engagements);
		workModes = (workModes == null || workModes.isEmpty()) ? List.of(WorkMode.REMOTE) : List.copyOf(workModes);
		coreSkills = coreSkills == null ? List.of() : List.copyOf(coreSkills);
		avoid = avoid == null ? List.of() : List.copyOf(avoid);
	}

}
