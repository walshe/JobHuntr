package dev.jobhuntr.extraction;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;

/**
 * What the LLM returns for one raw document. Field descriptions end up in the JSON schema the
 * model sees, so they are written as instructions.
 */
public record ExtractedPosting(
		@JsonPropertyDescription("true only if this text advertises a role the reader could apply for. false for people offering their own services (e.g. 'SEEKING WORK'), ads, or anything else.") boolean isJobPosting,
		@JsonPropertyDescription("Job title. If several roles are listed, the most senior engineering one.") String title,
		@JsonPropertyDescription("Hiring company; the end client if named, otherwise the agency.") String company,
		Engagement engagement,
		WorkMode workMode,
		@JsonPropertyDescription("The rate or salary exactly as written, or null.") String rateText,
		@JsonPropertyDescription("Lower bound of the stated rate as a plain number (e.g. 600 or 120000), or null.") Double rateMin,
		@JsonPropertyDescription("Upper bound of the stated rate as a plain number, or null. Equal to rateMin for a single figure.") Double rateMax,
		@JsonPropertyDescription("ISO 4217 code of the rate (USD, EUR, GBP, CAD...), or null.") String currency,
		RatePeriod ratePeriod,
		RateConfidence rateConfidence,
		RemoteScope remoteScope,
		@JsonPropertyDescription("Where candidates may live/work from: ISO 3166-1 alpha-2 codes (GB not UK) and/or tokens EU, EEA, EMEA, AMERICAS, NORTH_AMERICA, LATAM, APAC. For HYBRID/ONSITE, the country of the office. Empty if unrestricted or unknown.") List<String> allowedRegions,
		@JsonPropertyDescription("Timezone or working-hours constraint as written (e.g. '4h overlap with US Eastern'), or null.") String tzOverlap,
		@JsonPropertyDescription("Up to 12 concrete technical skills, lowercase (e.g. java, spring boot, kafka).") List<String> skills,
		@JsonPropertyDescription("One plain sentence, at most 200 characters, saying what the role is.") String summary,
		@JsonPropertyDescription("Anything ambiguous or guessed, as short notes (e.g. 'engagement not stated'). Empty if none.") List<String> warnings) {

	public enum Engagement { CONTRACT, FREELANCE, FIXED_TERM, PERMANENT, UNKNOWN }

	public enum WorkMode { REMOTE, HYBRID, ONSITE, UNKNOWN }

	public enum RatePeriod { HOUR, DAY, WEEK, MONTH, YEAR }

	public enum RateConfidence { STATED, INFERRED, NONE }

	public enum RemoteScope { WORLDWIDE, REGION_RESTRICTED, TIMEZONE_RESTRICTED, UNCLEAR }

}
