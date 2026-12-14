package dev.jobhuntr.mcp;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SinceTest {

	static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");

	@Test
	void shortDurations() {
		assertThat(Since.parse("7d", NOW)).isEqualTo(NOW.minus(Duration.ofDays(7)));
		assertThat(Since.parse("48h", NOW)).isEqualTo(NOW.minus(Duration.ofHours(48)));
		assertThat(Since.parse("30m", NOW)).isEqualTo(NOW.minus(Duration.ofMinutes(30)));
		assertThat(Since.parse(" 2W ", NOW)).isEqualTo(NOW.minus(Duration.ofDays(14)));
	}

	@Test
	void isoDurations() {
		assertThat(Since.parse("P2W", NOW)).isEqualTo(NOW.minus(Duration.ofDays(14)));
		assertThat(Since.parse("PT48H", NOW)).isEqualTo(NOW.minus(Duration.ofHours(48)));
		assertThat(Since.parse("p1dt2h", NOW)).isEqualTo(NOW.minus(Duration.ofHours(26)));
		assertThat(Since.parse("P1M", NOW)).isEqualTo(Instant.parse("2026-11-13T12:00:00Z"));
	}

	@Test
	void absoluteTimes() {
		assertThat(Since.parse("2026-12-01T09:00:00Z", NOW)).isEqualTo(Instant.parse("2026-12-01T09:00:00Z"));
		assertThat(Since.parse("2026-12-01T09:00:00+01:00", NOW)).isEqualTo(Instant.parse("2026-12-01T08:00:00Z"));
		assertThat(Since.parse("2026-12-01", NOW)).isEqualTo(Instant.parse("2026-12-01T00:00:00Z"));
	}

	@Test
	void rejectsOtherTextWithTheAcceptedForms() {
		assertThatThrownBy(() -> Since.parse("last week", NOW)).isInstanceOf(ToolInputException.class)
			.hasMessageContaining("\"7d\"")
			.hasMessageContaining("2026-12-01");
		assertThatThrownBy(() -> Since.parse("7 days", NOW)).isInstanceOf(ToolInputException.class);
		assertThatThrownBy(() -> Since.parse("P", NOW)).isInstanceOf(ToolInputException.class);
	}

}
