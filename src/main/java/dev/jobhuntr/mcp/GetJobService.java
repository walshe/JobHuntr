package dev.jobhuntr.mcp;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

import dev.jobhuntr.store.JobDetails;
import dev.jobhuntr.store.JobDetails.Detail;
import dev.jobhuntr.store.JobDetails.StatusEvent;
import dev.jobhuntr.store.JobIds;
import org.springframework.stereotype.Service;

/**
 * get_job and the {@code job://{id}} resource (mcp-surface spec): the full posting with its description
 * cut to a size the agent chose, its listings (its own and its copies'), status history and how it was
 * extracted. A copy's id returns its job.
 */
@Service
public class GetJobService {

	public static final int DEFAULT_DESCRIPTION_CHARS = 4000;

	public static final int MAX_DESCRIPTION_CHARS = 100_000;

	public record Rate(String text, BigDecimal min, BigDecimal max, String currency, String period,
			BigDecimal usdDayEst, String confidence) {
	}

	public record Remote(String mode, String scope, List<String> regions, String tz) {
	}

	public record Listing(String source, String url, Instant postedAt) {
	}

	public record Extraction(String model, String version, List<String> warnings) {
	}

	public record Job(String id, String title, String company, String engagement, Rate rate, Remote remote,
			List<String> skills, String summary, String status, Instant firstSeenAt, Instant lastSeenAt,
			String description, boolean truncated, int descriptionChars, List<Listing> listings,
			List<StatusEvent> history, Extraction extraction) {
	}

	private final JobDetails details;

	public GetJobService(JobDetails details) {
		this.details = details;
	}

	public Job get(String id, Integer descriptionChars) {
		int max = descriptionChars == null ? DEFAULT_DESCRIPTION_CHARS : descriptionChars;
		if (max < 0 || max > MAX_DESCRIPTION_CHARS) {
			throw new ToolInputException("description_chars " + max + " is out of range; use 0–"
					+ MAX_DESCRIPTION_CHARS + " (default " + DEFAULT_DESCRIPTION_CHARS + ").");
		}
		Detail d = find(id);
		String description = d.description() == null ? "" : d.description();
		boolean truncated = description.length() > max;
		if (truncated) {
			int end = max;
			if (end > 0 && Character.isHighSurrogate(description.charAt(end - 1))) {
				end--; // don't split a surrogate pair
			}
			description = description.substring(0, end);
		}
		String version = d.extractorVersion();
		int slash = version.indexOf('/');
		Extraction extraction = slash < 0 ? new Extraction(null, version, d.warnings())
				: new Extraction(version.substring(slash + 1), version.substring(0, slash), d.warnings());
		return new Job(d.id(), d.title(), d.company(), d.engagement(),
				new Rate(d.rateText(), d.rateMin(), d.rateMax(), d.currency(), d.ratePeriod(), d.usdDayEst(),
						d.rateConfidence()),
				new Remote(d.workMode(), d.remoteScope(), d.allowedRegions(), d.tzOverlap()), d.skills(), d.summary(),
				d.status(), d.firstSeenAt(), d.lastSeenAt(), description, truncated,
				d.description() == null ? 0 : d.description().length(),
				d.listings().stream().map(l -> new Listing(l.source(), l.url(), l.postedAt())).toList(), d.history(),
				extraction);
	}

	/** The job as markdown for {@code job://{id}}: the same content as get_job, with the whole description. */
	public String markdown(String id) {
		Detail d = find(id);
		StringBuilder md = new StringBuilder();
		md.append("# ").append(d.title()).append(d.company() == null ? "" : " — " + d.company()).append("\n\n");
		md.append("- **Id:** ").append(d.id()).append('\n');
		md.append("- **Status:** ").append(d.status()).append('\n');
		md.append("- **Engagement:** ").append(d.engagement()).append('\n');
		md.append("- **Rate:** ").append(rate(d)).append('\n');
		md.append("- **Remote:** ").append(d.workMode()).append(", ").append(d.remoteScope());
		if (!d.allowedRegions().isEmpty()) {
			md.append(" (").append(String.join(", ", d.allowedRegions())).append(')');
		}
		if (d.tzOverlap() != null) {
			md.append("; timezone: ").append(d.tzOverlap());
		}
		md.append('\n');
		if (!d.skills().isEmpty()) {
			md.append("- **Skills:** ").append(String.join(", ", d.skills())).append('\n');
		}
		md.append("- **First seen:** ").append(d.firstSeenAt()).append('\n');
		md.append(d.listings().size() == 1 ? "- **Listing:**" : "- **Listings (" + d.listings().size() + "):**");
		for (JobDetails.Listing l : d.listings()) {
			md.append(d.listings().size() == 1 ? " " : "\n  - ").append(l.source());
			if (l.url() != null) {
				md.append(" — ").append(l.url());
			}
			if (l.postedAt() != null) {
				md.append(" (posted ").append(l.postedAt()).append(')');
			}
		}
		md.append('\n');
		if (d.summary() != null) {
			md.append("\n> ").append(d.summary()).append('\n');
		}
		md.append("\n## Description\n\n").append(d.description() == null ? "_none_" : d.description()).append('\n');
		if (!d.history().isEmpty()) {
			md.append("\n## Status history\n\n");
			d.history()
				.forEach(e -> md.append("- ")
					.append(e.at())
					.append(": ")
					.append(e.status())
					.append(e.note() == null ? "" : " — " + e.note())
					.append('\n'));
		}
		md.append("\n## Extraction\n\n- **Version:** ").append(d.extractorVersion()).append('\n');
		if (!d.warnings().isEmpty()) {
			md.append("- **Warnings:** ").append(String.join("; ", d.warnings())).append('\n');
		}
		return md.toString();
	}

	private static String rate(Detail d) {
		String usd = d.usdDayEst() == null ? null : "≈ $" + d.usdDayEst().toBigInteger() + "/day";
		String text = d.rateText();
		if (text == null && usd == null) {
			return "not stated";
		}
		return java.util.stream.Stream.of(text, usd, "confidence " + d.rateConfidence())
			.filter(s -> s != null)
			.collect(Collectors.joining(" · "));
	}

	private Detail find(String id) {
		String v = id == null ? "" : id.strip();
		if (!JobIds.isValid(v)) {
			throw new ToolInputException("id '" + id + "' is not a job id; ids look like jp_7f3k2q (jp_ plus six "
					+ "lowercase letters or digits). Get ids from search_jobs.");
		}
		return details.find(v)
			.orElseThrow(() -> new ToolInputException(
					"Job " + v + " was not found. Get current ids from search_jobs."));
	}

}
