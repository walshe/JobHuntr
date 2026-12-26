package dev.jobhuntr.mcp;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.jobhuntr.ingestion.SourceRegistry;
import dev.jobhuntr.ingestion.SourcesProperties;
import dev.jobhuntr.ingestion.run.RunRepository;
import dev.jobhuntr.ingestion.run.RunRepository.LastRun;
import dev.jobhuntr.ingestion.run.SourceSummary;
import dev.jobhuntr.profile.CandidateProfile;
import dev.jobhuntr.profile.CvVariant;
import dev.jobhuntr.profile.PackSettings;
import dev.jobhuntr.profile.ProfileService;
import dev.jobhuntr.profile.ProfileState;
import org.springframework.ai.mcp.annotation.McpResource;
import org.springframework.stereotype.Component;

/**
 * Resources (mcp-surface spec): {@code profile://me} and {@code sources://status} are fixed, so Claude
 * Code can @-mention them; {@code job://{id}} is a template, read explicitly by clients and agents.
 */
@Component
public class JobhuntrResources {

	private final ProfileService profiles;

	private final GetJobService jobs;

	private final SourceRegistry registry;

	private final SourcesProperties sourceProps;

	private final RunRepository runs;

	public JobhuntrResources(ProfileService profiles, GetJobService jobs, SourceRegistry registry,
			SourcesProperties sourceProps, RunRepository runs) {
		this.profiles = profiles;
		this.jobs = jobs;
		this.registry = registry;
		this.sourceProps = sourceProps;
		this.runs = runs;
	}

	@McpResource(uri = "profile://me", name = "profile", title = "Candidate profile", mimeType = "text/markdown",
			description = "The user's job-search profile (home country, minimum rate, engagements, work modes, "
					+ "skills, things to avoid, notes) that supplies search defaults and guides triage, and the "
					+ "CV variants used for application packs. Shows any error loading it.")
	public String profile() {
		return profileMarkdown(profiles.current());
	}

	static String profileMarkdown(ProfileState s) {
		StringBuilder md = new StringBuilder("# Candidate profile\n\n");
		md.append("- **File:** ").append(s.path()).append('\n');
		if (s.ok()) {
			md.append("- **Status:** loaded; its values are the search defaults\n");
		}
		else {
			md.append("- **Status:** ERROR — ")
				.append(s.error())
				.append(" No profile defaults are applied to searches until this is fixed.\n");
		}
		if (s.ok()) {
			appendPacks(md, s);
		}
		if (s.rawText() != null) {
			md.append("\n```yaml\n").append(s.rawText().stripTrailing()).append("\n```\n");
		}
		return md.toString();
	}

	/** A path from the profile as resolved, or as written when it isn't a usable path. */
	private static String shown(String raw, ProfileState s) {
		return PackSettings.tryResolve(raw, s.path()).map(Path::toString).orElse(raw + " (not a usable path)");
	}

	/** Application packs: off, or the CV variants with their resolved files and any problems. */
	private static void appendPacks(StringBuilder md, ProfileState s) {
		CandidateProfile p = s.profile();
		md.append("\n## Application packs\n\n");
		if (!p.packsEnabled()) {
			md.append("Off: add `cv_variants` to the profile to prepare a CV and cover note when a job is "
					+ "shortlisted.\n");
			if (!p.cvVariants().issues().isEmpty()) {
				md.append("\n**Problems** (they affect packs only; search defaults still apply):\n\n");
				p.cvVariants().issues().forEach(issue -> md.append("- ").append(issue).append('\n'));
			}
			return;
		}
		if (p.cvSnapshot() != null) {
			md.append("- **Profile snapshot:** ").append(shown(p.cvSnapshot(), s)).append('\n');
		}
		for (CvVariant v : p.cvVariants().entries()) {
			md.append("- **CV variant `").append(v.name() == null ? "(no name)" : v.name()).append("`:** ");
			md.append(v.docx() == null ? "(no docx)" : shown(v.docx(), s));
			if (v.description() != null) {
				md.append(" (").append(v.description()).append(')');
			}
			md.append('\n');
		}
		List<String> problems = PackSettings.problems(p, s.path());
		if (!problems.isEmpty()) {
			md.append("\n**Problems** (they affect packs only; search defaults still apply):\n\n");
			problems.forEach(problem -> md.append("- ").append(problem).append('\n'));
		}
	}

	@McpResource(uri = "job://{id}", name = "job", title = "Job posting", mimeType = "text/markdown",
			description = "One stored job posting as markdown (same content as get_job, whole description). "
					+ "id is a job id from search_jobs, e.g. job://jp_7f3k2q.")
	public String job(String id) {
		return jobs.markdown(id);
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record SourceStatus(String source, boolean enabled, String note, String lastRunId, String lastRunStatus,
			Instant lastRunAt, SourceSummary lastRunCounts, String lastError) {
	}

	public record SourcesStatus(List<SourceStatus> sources, String runningRunId) {
	}

	@McpResource(uri = "sources://status", name = "sources", title = "Source status", mimeType = "application/json",
			description = "Each job source with whether it is enabled, its last ingestion run (id, status, time, "
					+ "counts) and last error, plus the run in progress if any. Source ids here are what "
					+ "refresh_sources accepts.")
	public String sources() {
		return ToolResults.JSON.writeValueAsString(sourcesStatus());
	}

	SourcesStatus sourcesStatus() {
		Map<String, LastRun> last = runs.lastRunBySource();
		Map<String, String> configured = new LinkedHashMap<>();
		registry.ids().forEach(id -> configured.put(id, null));
		if (!sourceProps.getRemotive().isEnabled()) {
			configured.put("remotive", "disabled in configuration");
		}
		if (!sourceProps.getHn().isEnabled()) {
			configured.put("hn", "disabled in configuration");
		}
		sourceProps.getRss().forEach((id, rss) -> {
			if (!rss.isEnabled()) {
				configured.putIfAbsent(id, "disabled in configuration");
			}
			else if (rss.usableFeeds().isEmpty()) {
				configured.putIfAbsent(id, "no feed URLs set (check the feed environment variables)");
			}
		});
		List<SourceStatus> out = new ArrayList<>();
		configured.forEach((id, note) -> {
			LastRun l = last.get(id);
			out.add(new SourceStatus(id, note == null, note, l == null ? null : l.runId(),
					l == null ? null : l.runStatus().name(), l == null ? null : l.startedAt(),
					l == null ? null : l.counts(), l == null ? null : l.counts().error()));
		});
		return new SourcesStatus(out, runs.running().orElse(null));
	}

}
