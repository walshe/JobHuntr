package dev.jobhuntr.mcp;

import java.util.List;

import dev.jobhuntr.domain.Engagement;
import dev.jobhuntr.domain.JobStatus;
import dev.jobhuntr.domain.WorkMode;
import dev.jobhuntr.mcp.ToolGroup.Group;
import dev.jobhuntr.pack.PackQueue;
import dev.jobhuntr.store.JobStatusService;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * The job tools: search_jobs and get_job (read), set_job_status (write). Parameter names are the MCP
 * argument names, hence snake_case.
 */
@Component
public class JobTools {

	private final SearchJobsService search;

	private final GetJobService jobs;

	private final JobStatusService statuses;

	private final PackQueue packs;

	/** set_job_status's result: the status outcome plus the pack builds it queued. */
	public record StatusResult(List<String> updated, List<String> unchanged, List<String> notFound,
			List<String> packsQueued) {
	}

	/**
	 * Work modes a search may ask for. UNKNOWN is left out of the schema: unknown-mode postings are
	 * controlled by include_unclear, and the server rejects it anyway.
	 */
	public enum SearchWorkMode {
		REMOTE, HYBRID, ONSITE;

		static List<WorkMode> toDomain(List<SearchWorkMode> modes) {
			return modes == null ? null : modes.stream().map(m -> m == null ? null : WorkMode.valueOf(m.name())).toList();
		}
	}

	public JobTools(SearchJobsService search, GetJobService jobs, JobStatusService statuses, PackQueue packs) {
		this.search = search;
		this.jobs = jobs;
		this.statuses = statuses;
		this.packs = packs;
	}

	@ToolGroup(Group.READ)
	@McpTool(name = "search_jobs", title = "Search jobs", description = """
			Search stored remote/contract job postings. Searches only what is already stored; it never \
			fetches from job sites (refresh_sources does that).
			Omitted filters default to the user's profile (engagement, work_modes, eligible_for, \
			min_rate_usd_day, max_posting_age_days); every filter actually used is echoed in applied_filters with its origin \
			(argument, profile or default) — tell the user about defaults that shaped the results. \
			Status defaults to everything except DISMISSED.
			Returns {applied_filters, results, next_cursor, total_estimate}. Rows are compact (no \
			description); call get_job with a row's id (jp_ plus six characters) for the full posting. \
			To page, repeat the same call with cursor set to next_cursor (null on the last page).""",
			annotations = @McpAnnotations(readOnlyHint = true, idempotentHint = true, destructiveHint = false,
					openWorldHint = false))
	public CallToolResult searchJobs(
			@McpToolParam(required = false, description = """
					Free text, matched by meaning (semantic search), e.g. "kafka streaming platform". \
					Sorts by relevance unless sort is given.""") String query,
			@McpToolParam(required = false, description = """
					Skills, any-of, e.g. ["java", "kafka"]. Aliases are normalised (k8s → kubernetes).""") List<String> skills,
			@McpToolParam(required = false, description = """
					Engagement types, any-of: CONTRACT, FREELANCE, FIXED_TERM, PERMANENT, UNKNOWN. \
					Default: the profile's engagements (no filter if the profile has none).""") List<Engagement> engagement,
			@McpToolParam(required = false, description = """
					Work modes, any-of: REMOTE, HYBRID, ONSITE. Default: the profile's work_modes, else \
					[REMOTE]. Postings whose mode is unknown are added when include_unclear is true.""") List<SearchWorkMode> work_modes,
			@McpToolParam(required = false, description = """
					ISO 3166-1 alpha-2 country the user works from, e.g. IE. Keeps postings open to that \
					country: WORLDWIDE, region-restricted to a region containing it (EU, EMEA, ...), and \
					timezone-restricted ones. Default: the profile's home_country and also_eligible_for \
					(postings open to any of them).""") String eligible_for,
			@McpToolParam(required = false, description = """
					Include postings whose remote eligibility is UNCLEAR or work mode UNKNOWN. Default true.""") Boolean include_unclear,
			@McpToolParam(required = false, description = """
					Minimum estimated rate in USD per day (hourly × 8, monthly ÷ 21, yearly ÷ 220). \
					Default: the profile's min_rate_usd_day.""") Integer min_rate_usd_day,
			@McpToolParam(required = false, description = """
					With a minimum rate, also include postings with no USD/day estimate (rate not \
					stated). Default true.""") Boolean include_unrated,
			@McpToolParam(required = false, description = """
					Statuses, any-of: NEW, SHORTLISTED, APPLIED, IN_PROCESS, OFFER, REJECTED, DISMISSED. \
					Default: all except DISMISSED. NEW means not yet reviewed.""") List<JobStatus> status,
			@McpToolParam(required = false, description = """
					Only postings first stored after this time. A duration counts back from now: "7d", \
					"48h", "30m", "2w", "P2W"; or an ISO-8601 instant ("2026-12-01T09:00:00Z") or date \
					("2026-12-01"). The resolved instant is shown in applied_filters. Use it for "new \
					since ..." questions.""") String first_seen_after,
			@McpToolParam(required = false, description = """
					Leave out unreviewed (NEW) jobs posted more than this many days ago, by their newest \
					listing; one without a posted date counts from when it was first stored. Jobs with any \
					other status are kept whatever their age. 0–60; 0 means no limit. Default: the profile's \
					max_posting_age_days, else no limit.""") Integer max_posting_age_days,
			@McpToolParam(required = false, description = """
					relevance (needs query), newest (first stored, newest first) or rate (highest \
					USD/day first, unrated last). Default: relevance with a query, otherwise newest.""") String sort,
			@McpToolParam(required = false, description = "Results per page, 1–50. Default 20.") Integer limit,
			@McpToolParam(required = false, description = """
					next_cursor from the previous page; repeat the other arguments unchanged.""") String cursor) {
		return ToolResults.run("search_jobs",
				() -> search.search(new SearchJobsService.Args(query, skills, engagement, SearchWorkMode.toDomain(work_modes), eligible_for,
						include_unclear, min_rate_usd_day, include_unrated, status, first_seen_after,
						max_posting_age_days, sort, limit,
						cursor)));
	}

	@ToolGroup(Group.READ)
	@McpTool(name = "get_job", title = "Get job", description = """
			Get one stored job posting in full: rate details, remote eligibility, skills, the description \
			(cut to description_chars, with truncated=true when cut), listings, status history and \
			extraction info (model, prompt version, warnings). Use it when a search row leaves rate, \
			eligibility or engagement unclear.""",
			annotations = @McpAnnotations(readOnlyHint = true, idempotentHint = true, destructiveHint = false,
					openWorldHint = false))
	public CallToolResult getJob(
			@McpToolParam(description = "Job id from search_jobs: jp_ plus six lowercase letters or digits, e.g. jp_7f3k2q.") String id,
			@McpToolParam(required = false, description = """
					Most description characters to return, 0–100000. Default 4000.""") Integer description_chars) {
		return ToolResults.run("get_job", () -> jobs.get(id, description_chars));
	}

	@ToolGroup(Group.WRITE)
	@McpTool(name = "set_job_status", title = "Set job status", description = """
			Set the status of one or more jobs: NEW (unreviewed), SHORTLISTED, APPLIED, IN_PROCESS, OFFER, \
			REJECTED or DISMISSED. Any status can follow any other. Each real change is recorded in the \
			job's history with the note; setting a job to the status it already has does nothing, so \
			retrying a call is safe. Returns {updated, unchanged, not_found, packs_queued}; unknown ids \
			don't stop the others. Moving a job to SHORTLISTED also queues an application pack (CV with \
			the headline suited to the job, cover note, job.md) when CV variants are set up in the \
			profile and the job has no pack yet; packs_queued lists those jobs. The pack is built in the \
			background; use prepare_application to rebuild one or to save your own cover note.""",
			annotations = @McpAnnotations(readOnlyHint = false, idempotentHint = true, destructiveHint = false,
					openWorldHint = false))
	public CallToolResult setJobStatus(
			@McpToolParam(description = "Job ids from search_jobs (jp_xxxxxx), 1–50.") List<String> ids,
			@McpToolParam(description = "New status: NEW, SHORTLISTED, APPLIED, IN_PROCESS, OFFER, REJECTED or DISMISSED.") JobStatus status,
			@McpToolParam(required = false, description = """
					Short reason, stored with each change, e.g. "US-only" or "strong Kafka fit".""") String note) {
		return ToolResults.run("set_job_status", () -> {
			if (ids == null || ids.isEmpty() || ids.size() > 50) {
				throw new ToolInputException("ids must list 1–50 job ids (got " + (ids == null ? 0 : ids.size())
						+ "); split larger batches into several calls.");
			}
			if (status == null) {
				throw new ToolInputException(
						"status is required: NEW, SHORTLISTED, APPLIED, IN_PROCESS, OFFER, REJECTED or DISMISSED.");
			}
			// setStatus commits before it returns, so a queued build never delays or undoes the change.
			JobStatusService.StatusChange change = statuses
				.setStatus(ids.stream().map(i -> i == null ? null : i.strip()).toList(), status, note);
			List<String> queued = status == JobStatus.SHORTLISTED ? packs.queue(change.updated()) : List.of();
			return new StatusResult(change.updated(), change.unchanged(), change.notFound(), queued);
		});
	}

}
