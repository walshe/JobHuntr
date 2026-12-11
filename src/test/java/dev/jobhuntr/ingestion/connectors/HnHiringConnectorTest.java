package dev.jobhuntr.ingestion.connectors;

import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;

import dev.jobhuntr.ingestion.Discovery;
import dev.jobhuntr.ingestion.FakeHttp;
import dev.jobhuntr.ingestion.ListingRef;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HnHiringConnectorTest {

	final Clock december = Clock.fixed(Instant.parse("2026-12-11T12:00:00Z"), ZoneOffset.UTC);

	FakeHttp recorded() {
		return new FakeHttp().on("December%202026", "hn-search-december-2026.json")
			.on("November%202026", "hn-search-november-2026.json")
			.on("/items/50716606", "hn-item-50716606.json")
			.on("/items/50338728", "hn-item-50338728.json");
	}

	@Test
	void topLevelCommentsOfCurrentAndPreviousMonthBecomeDocuments() {
		Discovery d = new HnHiringConnector(recorded(), december).discover(null);
		assertThat(d.errors()).isEmpty();
		// December fixture: 3 comments + 1 deleted; November: 2 comments. Nested replies are ignored.
		assertThat(d.refs()).extracting(ListingRef::sourceRef)
			.containsExactly("50716612", "50716634", "50716636", "50338732", "50338736");
		ListingRef first = d.refs().get(0);
		assertThat(first.url()).isEqualTo("https://news.ycombinator.com/item?id=50716612");
		assertThat(first.contentType()).isEqualTo("text/html");
		assertThat(first.body()).isNotBlank();
	}

	@Test
	void threadIsLocatedByExactTitleIgnoringLookalikes() {
		FakeHttp http = recorded();
		new HnHiringConnector(http, december).discover(null);
		// The November search also returns "Ask HN: Who Is Hiring? (November 2026 – We Give a Shit Edition)".
		assertThat(http.calls).extracting(Object::toString)
			.anyMatch(u -> u.endsWith("/items/50338728"))
			.noneMatch(u -> u.endsWith("/items/50564979"));
	}

	@Test
	void freelancerThreadsAreNeverRequested() {
		FakeHttp http = recorded();
		new HnHiringConnector(http, december).discover(null);
		assertThat(http.calls).extracting(Object::toString).noneMatch(u -> u.contains("Freelancer"));
	}

	@Test
	void missingThreadIsNotAnError() {
		FakeHttp http = new FakeHttp().onBody("algolia.com/api/v1/search", "{\"hits\":[]}");
		Discovery d = new HnHiringConnector(http, december).discover(null);
		assertThat(d.refs()).isEmpty();
		assertThat(d.errors()).isEmpty();
	}

	@Test
	void titleFormat() {
		assertThat(HnHiringConnector.threadTitle(YearMonth.of(2027, 1))).isEqualTo("Ask HN: Who is hiring? (January 2027)");
	}

}
