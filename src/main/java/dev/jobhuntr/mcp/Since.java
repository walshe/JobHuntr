package dev.jobhuntr.mcp;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses search_jobs' {@code first_seen_after}: an absolute time, or a duration meaning "that long before
 * now". Accepted: "7d", "48h", "30m", "2w"; ISO-8601 durations "P2W", "P3D", "PT48H", "P1M"; instants
 * "2026-12-01T09:00:00Z" (or with an offset); dates "2026-12-01" (midnight UTC).
 */
final class Since {

	static final String FORMS = "a duration like \"7d\", \"48h\", \"30m\", \"2w\" or \"P2W\", an ISO-8601 instant "
			+ "like \"2026-12-01T09:00:00Z\", or a date like \"2026-12-01\"";

	private static final Pattern SHORT = Pattern.compile("^(\\d{1,6})\\s*([mhdw])$");

	private Since() {
	}

	static Instant parse(String value, Instant now) {
		String v = value.strip();
		Matcher m = SHORT.matcher(v.toLowerCase(Locale.ROOT));
		if (m.matches()) {
			long n = Long.parseLong(m.group(1));
			return now.minus(switch (m.group(2)) {
				case "m" -> Duration.ofMinutes(n);
				case "h" -> Duration.ofHours(n);
				case "d" -> Duration.ofDays(n);
				default -> Duration.ofDays(7 * n);
			});
		}
		try {
			String upper = v.toUpperCase(Locale.ROOT);
			if (upper.startsWith("P")) {
				// Duration handles PT48H and P3DT4H; Period handles weeks, months and years.
				return upper.contains("T") ? now.minus(Duration.parse(upper))
						: now.atOffset(ZoneOffset.UTC).minus(Period.parse(upper)).toInstant();
			}
			if (v.contains("T")) {
				return OffsetDateTime.parse(v).toInstant();
			}
			return LocalDate.parse(v).atStartOfDay(ZoneOffset.UTC).toInstant();
		}
		catch (DateTimeException | ArithmeticException e) {
			throw new ToolInputException("first_seen_after '" + value + "' is not understood; use " + FORMS + ".");
		}
	}

}
