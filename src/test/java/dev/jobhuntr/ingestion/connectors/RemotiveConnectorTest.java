package dev.jobhuntr.ingestion.connectors;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import dev.jobhuntr.ingestion.Discovery;
import dev.jobhuntr.ingestion.FakeHttp;
import dev.jobhuntr.ingestion.ListingRef;
import dev.jobhuntr.ingestion.RawDocument;
import dev.jobhuntr.ingestion.SourcesProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RemotiveConnectorTest {

	final List<Duration> pauses = new ArrayList<>();

	final MutableClock clock = new MutableClock(Instant.parse("2026-12-11T12:00:00Z"));

	@Test
	void listingsFetchedForConfiguredCategoriesKeyedByRemotiveId() {
		SourcesProperties.Remotive cfg = cfg(List.of("software-development", "data"));
		FakeHttp http = new FakeHttp().on("category=software-development", "remotive-software-development.json")
			.on("category=data", "remotive-software-development.json");
		Discovery d = new RemotiveConnector(http, cfg, clock, pauses::add).discover(null);

		assertThat(http.calls).hasSize(2);
		assertThat(d.errors()).isEmpty();
		assertThat(d.refs()).hasSize(3); // same jobs in both categories: stored once
		ListingRef first = d.refs().get(0);
		assertThat(first.sourceRef()).matches("\\d+");
		assertThat(first.url()).startsWith("https://remotive.com/");
		assertThat(first.contentType()).isEqualTo("application/json");
		assertThat(first.body()).contains("\"id\"").contains("\"description\"");
	}

	@Test
	void requestsAreSpacedToRespectRemotiveRateLimit() {
		FakeHttp http = new FakeHttp().on("remotive.com", "remotive-software-development.json");
		new RemotiveConnector(http, cfg(List.of("a", "b", "c")), clock, pauses::add).discover(null);
		assertThat(pauses).containsExactly(Duration.ofSeconds(35), Duration.ofSeconds(35));
	}

	@Test
	void skippedWhenFetchedWithinMinInterval() {
		FakeHttp http = new FakeHttp().on("remotive.com", "remotive-software-development.json");
		RemotiveConnector c = new RemotiveConnector(http, cfg(List.of("software-development")), clock, pauses::add);
		c.discover(null);
		clock.advance(Duration.ofHours(2));
		Discovery again = c.discover(null);
		assertThat(again.skipped()).contains("4 fetches a day");
		assertThat(http.calls).hasSize(1);
		clock.advance(Duration.ofHours(5));
		assertThat(c.discover(null).refs()).hasSize(3);
	}

	@Test
	void lastSuccessfulRunFromTheDatabaseIsRespectedAfterARestart() {
		FakeHttp http = new FakeHttp().on("remotive.com", "remotive-software-development.json");
		RemotiveConnector fresh = new RemotiveConnector(http, cfg(List.of("x")), clock, pauses::add);
		assertThat(fresh.discover(clock.instant().minus(Duration.ofHours(1))).skipped()).isNotNull();
		assertThat(http.calls).isEmpty();
	}

	@Test
	void scheduledRunSixHoursLaterIsNotSkippedDespiteJitter() {
		FakeHttp http = new FakeHttp().on("remotive.com", "remotive-software-development.json");
		RemotiveConnector c = new RemotiveConnector(http, cfg(List.of("x")), clock, pauses::add);
		Instant lastRunStart = clock.instant().minus(Duration.ofHours(6)).plusMillis(40);
		assertThat(c.discover(lastRunStart).skipped()).isNull();
		assertThat(http.calls).hasSize(1);
	}

	@Test
	void jobsWithoutAnIdAreSkippedAndReported() {
		FakeHttp http = new FakeHttp().onBody("remotive.com",
				"{\"jobs\":[{\"url\":\"https://remotive.com/a\"},{\"id\":null},{\"id\":7,\"url\":\"https://remotive.com/b\"}]}");
		Discovery d = new RemotiveConnector(http, cfg(List.of("x")), clock, pauses::add).discover(null);
		assertThat(d.refs()).extracting(ListingRef::sourceRef).containsExactly("7");
		assertThat(d.errors()).hasSize(2).allMatch(e -> e.contains("without an id"));
	}

	@Test
	void oneFailingCategoryDoesNotStopOthers() {
		FakeHttp http = new FakeHttp().failOn("category=devops", "HTTP 503")
			.on("category=data", "remotive-software-development.json");
		Discovery d = new RemotiveConnector(http, cfg(List.of("devops", "data")), clock, pauses::add).discover(null);
		assertThat(d.refs()).hasSize(3);
		assertThat(d.errors()).singleElement().asString().contains("devops").contains("503");
	}

	@Test
	void fetchHashesTheWholeJobJson() {
		FakeHttp http = new FakeHttp().on("remotive.com", "remotive-software-development.json");
		RemotiveConnector c = new RemotiveConnector(http, cfg(List.of("x")), clock, pauses::add);
		ListingRef ref = c.discover(null).refs().get(0);
		RawDocument doc = c.fetch(ref, clock.instant());
		assertThat(doc.source()).isEqualTo("remotive");
		assertThat(doc.contentHash()).isEqualTo(RawDocument.sha256(ref.body()));
	}

	private static SourcesProperties.Remotive cfg(List<String> categories) {
		SourcesProperties.Remotive cfg = new SourcesProperties.Remotive();
		cfg.setCategories(categories);
		return cfg;
	}

	static final class MutableClock extends Clock {

		private Instant now;

		MutableClock(Instant now) {
			this.now = now;
		}

		void advance(Duration d) {
			now = now.plus(d);
		}

		@Override
		public Instant instant() {
			return now;
		}

		@Override
		public java.time.ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(java.time.ZoneId zone) {
			return this;
		}

	}

}
