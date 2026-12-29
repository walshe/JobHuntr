package dev.jobhuntr.mcp;

import java.util.List;
import java.util.Locale;

import dev.jobhuntr.profile.ProfileService;
import dev.jobhuntr.profile.ProfileState;
import io.modelcontextprotocol.spec.McpSchema.GetPromptResult;
import io.modelcontextprotocol.spec.McpSchema.PromptMessage;
import io.modelcontextprotocol.spec.McpSchema.Role;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import org.springframework.ai.mcp.annotation.McpArg;
import org.springframework.ai.mcp.annotation.McpPrompt;
import org.springframework.stereotype.Component;

/**
 * The triage_new prompt (mcp-surface spec, design D12): sorts unreviewed (NEW) postings already in the
 * store into shortlist / dismiss / leave. The server only supplies the profile and the workflow; the
 * client model does the judging with search_jobs, get_job and set_job_status. It never fetches. In Claude
 * Desktop the text arrives as an attached file, so it must read as complete instructions on its own.
 */
@Component
public class TriagePrompt {

	static final int DEFAULT_LIMIT = 25;

	static final int MAX_LIMIT = 50;

	private final ProfileService profiles;

	public TriagePrompt(ProfileService profiles) {
		this.profiles = profiles;
	}

	@McpPrompt(name = "triage_new", title = "Triage new jobs", description = """
			Review and sort the job postings already in the store that you haven't reviewed yet (status \
			NEW): Claude proposes shortlist, dismiss or leave for each against your profile, shows a \
			table, and updates statuses (after you confirm, unless autoapply). Does not fetch new jobs; \
			use refresh_sources for that.""")
	public GetPromptResult triageNew(
			@McpArg(name = "limit", description = "How many NEW postings to review, 1–50 (default 25).") String limit,
			@McpArg(name = "autoapply", description = "true to update statuses without asking first (default false).") String autoapply) {
		int n = parseLimit(limit);
		boolean auto = parseBool(autoapply);
		return new GetPromptResult("Triage NEW job postings",
				List.of(new PromptMessage(Role.USER, new TextContent(text(profiles.current(), n, auto)))));
	}

	static int parseLimit(String value) {
		if (value == null || value.isBlank()) {
			return DEFAULT_LIMIT;
		}
		try {
			return Math.max(1, Math.min(MAX_LIMIT, Integer.parseInt(value.strip())));
		}
		catch (NumberFormatException e) {
			return DEFAULT_LIMIT;
		}
	}

	static boolean parseBool(String value) {
		return value != null && List.of("true", "yes", "y", "1").contains(value.strip().toLowerCase(Locale.ROOT));
	}

	static String text(ProfileState profile, int limit, boolean autoapply) {
		String profileBlock = profile.ok() ? "```yaml\n" + profile.rawText().stripTrailing() + "\n```"
				: "The profile could not be loaded: " + profile.error()
						+ "\nJudge on general fit only, say so in your summary, and suggest fixing the profile.";
		String apply = autoapply ? """
				6. Apply the decisions now, without asking: call `set_job_status` once with all SHORTLIST ids \
				and status SHORTLISTED, and once with all DISMISS ids and status DISMISSED. Give each call a \
				short note (e.g. "triage: US-only" or "triage: strong Kafka fit"); when reasons differ, \
				group ids by reason into separate calls. Then report the `updated` / `unchanged` / \
				`not_found` counts."""
				: """
						6. Ask me to confirm or adjust the decisions. Do not call `set_job_status` until I reply. \
						Then call it once with the SHORTLIST ids (status SHORTLISTED) and once with the DISMISS \
						ids (status DISMISSED), each with a short note such as "triage: US-only"; when reasons \
						differ, group ids by reason into separate calls. Report the `updated` / `unchanged` / \
						`not_found` counts.""";
		return """
				# Triage my NEW job postings

				Go through job postings that are already stored in JobHuntr and that I haven't reviewed yet \
				(status NEW), and sort each into SHORTLIST, DISMISS or LEAVE. Work only with the JobHuntr \
				tools `search_jobs`, `get_job` and `set_job_status`. Do not fetch new postings: never call \
				`refresh_sources` during triage.

				## My profile

				%s

				## Steps

				1. Call `search_jobs` with `status: ["NEW"]`, `sort: "newest"` and `limit: %d`. Keep the \
				other filters at their defaults, and read `applied_filters` so you know which profile \
				defaults narrowed the list. If there are no results, say there is nothing to triage and stop.
				2. For any posting whose rate, remote eligibility or engagement is unclear from its row \
				(e.g. remote scope UNCLEAR, work mode UNKNOWN, no rate, engagement UNKNOWN), call `get_job` \
				for it and read the description.
				3. Decide for each posting, judging in this order:
				   1. **Eligibility** — can I work it from my home country, remotely, under my work modes? A \
				posting open only to a country in my `also_eligible_for` counts as eligible. If clearly not, DISMISS.
				   2. **Rate** — clearly below my minimum → DISMISS; not stated is not a reason to dismiss.
				   3. **Skills fit** — against my core skills and the things I want to avoid.
				   4. **My notes** — anything else in the profile.
				   Use SHORTLIST for good fits worth applying to, DISMISS for clear mismatches, and LEAVE \
				when you can't tell and I should look myself.
				4. Show one table grouped by decision, SHORTLIST first, then LEAVE, then DISMISS, with \
				columns: decision, title, company, rate, reason (12 words at most). Include the job id.
				5. LEAVE means no change: never call `set_job_status` for LEAVE postings; they stay NEW.
				%s
				""".formatted(profileBlock, limit, apply);
	}

}
