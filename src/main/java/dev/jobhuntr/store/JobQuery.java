package dev.jobhuntr.store;

import java.time.Instant;
import java.util.List;

import dev.jobhuntr.domain.Engagement;
import dev.jobhuntr.domain.JobStatus;
import dev.jobhuntr.domain.WorkMode;

/**
 * A store query (job-store spec, "Filtered and semantic query"). Every filter is already resolved: the
 * caller (search_jobs) fills profile defaults and normalises skills and the country. A null or empty
 * filter means "don't filter on this".
 *
 * @param text free text for semantic search; null for none
 * @param skills canonical skill names, any-of
 * @param engagements engagement set
 * @param workModes work mode set; UNKNOWN postings are added when includeUnclear is set
 * @param eligibleFor ISO countries; keeps postings open to any of them
 * @param includeUnclear include remote scope UNCLEAR and work mode UNKNOWN
 * @param minRateUsdDay lower bound on usd_day_est
 * @param includeUnrated with minRateUsdDay, also include postings that have no USD/day estimate
 * @param statuses status set
 * @param firstSeenAfter exclusive lower bound on first_seen_at
 * @param postedSince leaves out unreviewed (NEW) jobs with no listing posted at or after this time
 * @param sort null for the default: RELEVANCE with text, otherwise NEWEST
 * @param limit page size, at least 1
 * @param cursor next_cursor from the previous page of the same query; null for the first page
 */
public record JobQuery(String text, List<String> skills, List<Engagement> engagements, List<WorkMode> workModes,
		List<String> eligibleFor, boolean includeUnclear, Integer minRateUsdDay, boolean includeUnrated,
		List<JobStatus> statuses, Instant firstSeenAfter, Instant postedSince, Sort sort, int limit, String cursor) {

	public enum Sort {

		RELEVANCE, NEWEST, RATE

	}

	public JobQuery {
		text = text == null || text.isBlank() ? null : text.strip();
		skills = skills == null ? List.of() : List.copyOf(skills);
		engagements = engagements == null ? List.of() : List.copyOf(engagements);
		workModes = workModes == null ? List.of() : List.copyOf(workModes);
		statuses = statuses == null ? List.of() : List.copyOf(statuses);
		eligibleFor = eligibleFor == null ? List.of() : List.copyOf(eligibleFor);
		if (limit < 1) {
			throw new IllegalArgumentException("limit must be at least 1");
		}
		if (sort == Sort.RELEVANCE && text == null) {
			throw new IllegalArgumentException("sort 'relevance' needs a query; use 'newest' or 'rate' without one");
		}
	}

	/** The sort actually used. */
	public Sort effectiveSort() {
		return sort != null ? sort : (text != null ? Sort.RELEVANCE : Sort.NEWEST);
	}

	/** An empty query with the given page size: no filters, newest first. */
	public static JobQuery all(int limit) {
		return new JobQuery(null, null, null, null, null, true, null, true, null, null, null, null, limit, null);
	}

	/**
	 * Identifies the result set a cursor belongs to. first_seen_after and postedSince are left out because
	 * search_jobs resolves them against the current time, so they can move between pages.
	 */
	String fingerprint() {
		return String.join("|", String.valueOf(text), skills.toString(), engagements.toString(), workModes.toString(),
				eligibleFor.toString(), String.valueOf(includeUnclear), String.valueOf(minRateUsdDay),
				String.valueOf(includeUnrated), statuses.toString(), effectiveSort().name());
	}

}
