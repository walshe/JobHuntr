package dev.jobhuntr.mcp;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.jobhuntr.domain.Engagement;
import dev.jobhuntr.domain.JobStatus;
import dev.jobhuntr.domain.WorkMode;
import dev.jobhuntr.normalise.SkillNormaliser;
import dev.jobhuntr.profile.CandidateProfile;
import dev.jobhuntr.profile.ProfileService;
import dev.jobhuntr.profile.ProfileState;
import dev.jobhuntr.store.JobPage;
import dev.jobhuntr.store.JobQuery;
import dev.jobhuntr.store.JobQuery.Sort;
import dev.jobhuntr.store.JobRow;
import dev.jobhuntr.store.JobSearch;
import org.springframework.stereotype.Service;

/**
 * search_jobs (mcp-surface spec, design D9): fills omitted arguments from the profile, validates the
 * rest, runs the store query and shapes compact rows. Every filter applied is echoed with its origin, so
 * the agent can see and explain defaults it didn't ask for.
 */
@Service
public class SearchJobsService {

	public static final int MAX_LIMIT = 50;

	public static final int DEFAULT_LIMIT = 20;

	static final int ROW_SKILLS = 6;

	/** Statuses searched when none are given: everything except DISMISSED. */
	static final List<JobStatus> DEFAULT_STATUSES = Arrays.stream(JobStatus.values())
		.filter(s -> s != JobStatus.DISMISSED)
		.toList();

	private static final Set<String> ISO_COUNTRIES = Set.of(Locale.getISOCountries());

	private static final Map<String, String> COUNTRY_SYNONYMS = Map.of("UK", "GB");

	/** Where a filter value came from. */
	public enum Origin {

		ARGUMENT, PROFILE, DEFAULT;

		@Override
		public String toString() {
			return name().toLowerCase(Locale.ROOT);
		}

	}

	/** search_jobs arguments as received; null means omitted. */
	public record Args(String query, List<String> skills, List<Engagement> engagement, List<WorkMode> workModes,
			String eligibleFor, Boolean includeUnclear, Integer minRateUsdDay, Boolean includeUnrated,
			List<JobStatus> status, String firstSeenAfter, Integer maxPostingAgeDays, String sort, Integer limit, String cursor) {

		public static Args none() {
			return new Args(null, null, null, null, null, null, null, null, null, null, null, null, null, null);
		}

	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Applied(Object value, String origin, String input) {

		static Applied of(Object value, Origin origin) {
			return new Applied(value, origin.toString(), null);
		}

	}

	public record Rate(String text, BigDecimal usdDayEst, String confidence) {
	}

	public record Remote(String mode, String scope, List<String> regions, String tz) {
	}

	public record Row(String id, String title, String company, String engagement, Rate rate, Remote remote,
			List<String> skills, String summary, LocalDate firstSeen, String status, int listings) {
	}

	public record Result(Map<String, Object> appliedFilters, List<Row> results, String nextCursor,
			long totalEstimate) {
	}

	private final JobSearch search;

	private final ProfileService profiles;

	private final SkillNormaliser skills;

	private final Clock clock;

	public SearchJobsService(JobSearch search, ProfileService profiles, SkillNormaliser skills, Clock clock) {
		this.search = search;
		this.profiles = profiles;
		this.skills = skills;
		this.clock = clock;
	}

	public Result search(Args a) {
		ProfileState state = profiles.current();
		CandidateProfile p = state.profile(); // null when missing or invalid: no profile defaults
		Map<String, Object> applied = new LinkedHashMap<>();
		if (!state.ok()) {
			applied.put("profile_error", state.error() + " No profile defaults were applied.");
		}

		int limit = a.limit() == null ? DEFAULT_LIMIT : a.limit();
		if (limit < 1 || limit > MAX_LIMIT) {
			throw new ToolInputException("limit " + limit + " is out of range; use 1–" + MAX_LIMIT + " (default "
					+ DEFAULT_LIMIT + "), and next_cursor for more.");
		}

		String text = a.query() == null || a.query().isBlank() ? null : a.query().strip();
		if (text != null) {
			applied.put("query", Applied.of(text, Origin.ARGUMENT));
		}

		List<String> skillList = List.of();
		if (a.skills() != null && !a.skills().isEmpty()) {
			skillList = skills.normalise(a.skills());
			applied.put("skills", Applied.of(skillList, Origin.ARGUMENT));
		}

		List<Engagement> engagements = List.of();
		if (a.engagement() != null && !a.engagement().isEmpty()) {
			engagements = a.engagement();
			applied.put("engagement", Applied.of(engagements, Origin.ARGUMENT));
		}
		else if (p != null && p.engagements() != null) {
			engagements = p.engagements();
			applied.put("engagement", Applied.of(engagements, Origin.PROFILE));
		}

		List<WorkMode> workModes;
		if (a.workModes() != null && !a.workModes().isEmpty()) {
			if (a.workModes().contains(WorkMode.UNKNOWN)) {
				throw new ToolInputException("work_modes accepts REMOTE, HYBRID and ONSITE; postings with an unknown "
						+ "work mode are included with include_unclear=true (the default).");
			}
			workModes = a.workModes();
			applied.put("work_modes", Applied.of(workModes, Origin.ARGUMENT));
		}
		else if (p != null) {
			workModes = p.workModes();
			applied.put("work_modes", Applied.of(workModes, Origin.PROFILE));
		}
		else {
			workModes = List.of(WorkMode.REMOTE);
			applied.put("work_modes", Applied.of(workModes, Origin.DEFAULT));
		}

		List<String> countries = List.of();
		if (a.eligibleFor() != null && !a.eligibleFor().isBlank()) {
			countries = List.of(country(a.eligibleFor()));
			applied.put("eligible_for", Applied.of(countries.getFirst(), Origin.ARGUMENT));
		}
		else if (p != null && !p.eligibleCountries().isEmpty()) {
			countries = p.eligibleCountries();
			applied.put("eligible_for",
					Applied.of(countries.size() == 1 ? countries.getFirst() : countries, Origin.PROFILE));
		}

		boolean includeUnclear = a.includeUnclear() == null || a.includeUnclear();
		applied.put("include_unclear",
				Applied.of(includeUnclear, a.includeUnclear() == null ? Origin.DEFAULT : Origin.ARGUMENT));

		Integer minRate = null;
		if (a.minRateUsdDay() != null) {
			if (a.minRateUsdDay() < 0) {
				throw new ToolInputException("min_rate_usd_day must be 0 or more (USD per day; hourly × 8).");
			}
			minRate = a.minRateUsdDay();
			applied.put("min_rate_usd_day", Applied.of(minRate, Origin.ARGUMENT));
		}
		else if (p != null && p.minRateUsdDay() != null) {
			minRate = p.minRateUsdDay();
			applied.put("min_rate_usd_day", Applied.of(minRate, Origin.PROFILE));
		}
		boolean includeUnrated = a.includeUnrated() == null || a.includeUnrated();
		if (minRate != null) {
			applied.put("include_unrated",
					Applied.of(includeUnrated, a.includeUnrated() == null ? Origin.DEFAULT : Origin.ARGUMENT));
		}

		List<JobStatus> statuses;
		if (a.status() != null && !a.status().isEmpty()) {
			statuses = a.status();
			applied.put("status", Applied.of(statuses, Origin.ARGUMENT));
		}
		else {
			statuses = DEFAULT_STATUSES;
			applied.put("status", Applied.of(statuses, Origin.DEFAULT));
		}

		Instant firstSeenAfter = null;
		if (a.firstSeenAfter() != null && !a.firstSeenAfter().isBlank()) {
			firstSeenAfter = Since.parse(a.firstSeenAfter(), clock.instant());
			applied.put("first_seen_after",
					new Applied(firstSeenAfter.toString(), Origin.ARGUMENT.toString(), a.firstSeenAfter().strip()));
		}

		Integer maxAge = null;
		if (a.maxPostingAgeDays() != null) {
			if (a.maxPostingAgeDays() < 0 || a.maxPostingAgeDays() > CandidateProfile.MAX_POSTING_AGE_DAYS) {
				throw new ToolInputException("max_posting_age_days must be 0 to "
						+ CandidateProfile.MAX_POSTING_AGE_DAYS + "; 0 means no limit.");
			}
			maxAge = a.maxPostingAgeDays();
			applied.put("max_posting_age_days", Applied.of(maxAge, Origin.ARGUMENT));
		}
		else if (p != null && p.maxPostingAgeDays() != null) {
			maxAge = p.maxPostingAgeDays();
			applied.put("max_posting_age_days", Applied.of(maxAge, Origin.PROFILE));
		}
		// Whole days (UTC), so a posting from exactly that many days ago is still shown.
		Instant postedSince = maxAge == null || maxAge == 0 ? null
				: LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC)
					.minusDays(maxAge)
					.atStartOfDay(ZoneOffset.UTC)
					.toInstant();

		Sort sort = sort(a.sort(), text);
		applied.put("sort", Applied.of(sort.name().toLowerCase(Locale.ROOT),
				a.sort() == null || a.sort().isBlank() ? Origin.DEFAULT : Origin.ARGUMENT));

		JobPage page = search.search(new JobQuery(text, skillList, engagements, workModes, countries, includeUnclear,
				minRate, includeUnrated, statuses, firstSeenAfter, postedSince, sort, limit, blankToNull(a.cursor())));
		return new Result(applied, page.rows().stream().map(SearchJobsService::row).toList(), page.nextCursor(),
				page.total());
	}

	private static Sort sort(String value, String text) {
		if (value == null || value.isBlank()) {
			return text != null ? Sort.RELEVANCE : Sort.NEWEST;
		}
		Sort s;
		try {
			s = Sort.valueOf(value.strip().toUpperCase(Locale.ROOT));
		}
		catch (IllegalArgumentException e) {
			throw new ToolInputException("sort '" + value + "' is not valid; use relevance, newest or rate.");
		}
		if (s == Sort.RELEVANCE && text == null) {
			throw new ToolInputException("sort 'relevance' needs a query; give query, or use sort newest or rate.");
		}
		return s;
	}

	private static String country(String value) {
		String c = value.strip().toUpperCase(Locale.ROOT);
		c = COUNTRY_SYNONYMS.getOrDefault(c, c);
		if (!ISO_COUNTRIES.contains(c)) {
			throw new ToolInputException("eligible_for '" + value
					+ "' is not an ISO 3166-1 alpha-2 country code; use e.g. IE, GB, DE or US.");
		}
		return c;
	}

	private static String blankToNull(String s) {
		return s == null || s.isBlank() ? null : s.strip();
	}

	static Row row(JobRow r) {
		return new Row(r.id(), r.title(), r.company(), r.engagement(),
				new Rate(r.rateText(), r.usdDayEst(), r.rateConfidence()),
				new Remote(r.workMode(), r.remoteScope(), r.allowedRegions(), r.tzOverlap()),
				r.skills().size() > ROW_SKILLS ? r.skills().subList(0, ROW_SKILLS) : r.skills(), r.summary(),
				LocalDate.ofInstant(r.firstSeenAt(), ZoneOffset.UTC), r.status(), r.listings());
	}

}
