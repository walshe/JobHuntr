package dev.jobhuntr.ingestion.connectors;

import java.time.Instant;
import java.util.List;

import dev.jobhuntr.ingestion.Discovery;
import dev.jobhuntr.ingestion.FakeHttp;
import dev.jobhuntr.ingestion.ListingRef;
import dev.jobhuntr.ingestion.RawDocument;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** RSS scenarios from the source-ingestion spec. */
class RssConnectorTest {

	static final String A = "https://www.jobs.example.test/MySearch/SECRETTOKENA.rss";

	static final String B = "https://www.jobs.example.test/MySearch/SECRETTOKENB.rss";

	@Test
	void sameJobInSeveralFeedsOfOneSourceIsStoredOnce() {
		FakeHttp http = new FakeHttp().on("SECRETTOKENA", "rss-feed-a.xml").on("SECRETTOKENB", "rss-feed-b.xml");
		Discovery d = new RssConnector("jobserve", List.of(A, B), http).discover(null);
		assertThat(d.errors()).isEmpty();
		assertThat(d.refs()).extracting(ListingRef::sourceRef)
			.containsExactly("https://jobs.example.test/ie/en/R1.jsap", "https://jobs.example.test/ie/en/R2.jsap",
					"https://jobs.example.test/ie/en/R3.jsap");
	}

	@Test
	void itemWithoutGuidIsKeyedByLink() {
		FakeHttp http = new FakeHttp().on("SECRETTOKENB", "rss-feed-b.xml");
		ListingRef r3 = new RssConnector("jobserve", List.of(B), http).discover(null).refs().get(1);
		assertThat(r3.sourceRef()).isEqualTo("https://jobs.example.test/ie/en/R3.jsap");
		assertThat(r3.body()).startsWith("<item>").contains("Kafka Consultant");
	}

	@Test
	void unchangedItemHasSameHashWhenChannelDatesChange() {
		String feed = FakeHttp.read("rss-feed-a.xml");
		String rebuilt = feed.replace("Fri, 11 Dec 2026 11:59:31 GMT", "Sat, 12 Dec 2026 06:00:00 GMT");
		RssConnector first = new RssConnector("s", List.of(A), new FakeHttp().onBody("SECRETTOKENA", feed));
		RssConnector second = new RssConnector("s", List.of(A), new FakeHttp().onBody("SECRETTOKENA", rebuilt));
		Instant now = Instant.now();
		RawDocument d1 = first.fetch(first.discover(null).refs().get(0), now);
		RawDocument d2 = second.fetch(second.discover(null).refs().get(0), now);
		assertThat(d1.contentHash()).isEqualTo(d2.contentHash());
	}

	@Test
	void itemWithoutContentEncodedKeepsItsHash() {
		// Pinned before content:encoded joined the hash: stored JobServe/WWR items must not look changed.
		RssConnector c = new RssConnector("s", List.of(A), new FakeHttp().on("SECRETTOKENA", "rss-feed-a.xml"));
		assertThat(c.fetch(c.discover(null).refs().get(0), Instant.now()).contentHash())
			.isEqualTo("a83f436e3ac21b6fa1280b2498033dde1f7ca192703e868cbc72f90f0e757a05");
	}

	@Test
	void changeOnlyInContentEncodedChangesTheHash() {
		String feed = FakeHttp.read("rss-jobicy-item.xml");
		int at = feed.indexOf("<content:encoded>") + "<content:encoded>".length();
		String edited = feed.substring(0, at) + "<![CDATA[<p>Rate: 500 USD per day.</p>]]>" + feed.substring(at);
		assertThat(edited).isNotEqualTo(feed);
		RssConnector a = new RssConnector("s", List.of(A), new FakeHttp().onBody("SECRETTOKENA", feed));
		RssConnector b = new RssConnector("s", List.of(A), new FakeHttp().onBody("SECRETTOKENA", edited));
		Instant now = Instant.now();
		assertThat(a.fetch(a.discover(null).refs().get(0), now).contentHash())
			.isNotEqualTo(b.fetch(b.discover(null).refs().get(0), now).contentHash());
	}

	@Test
	void changedDescriptionChangesTheHash() {
		String feed = FakeHttp.read("rss-feed-a.xml");
		String edited = feed.replace("550 per day", "600 per day");
		RssConnector a = new RssConnector("s", List.of(A), new FakeHttp().onBody("SECRETTOKENA", feed));
		RssConnector b = new RssConnector("s", List.of(A), new FakeHttp().onBody("SECRETTOKENA", edited));
		Instant now = Instant.now();
		assertThat(a.fetch(a.discover(null).refs().get(0), now).contentHash())
			.isNotEqualTo(b.fetch(b.discover(null).refs().get(0), now).contentHash());
	}

	@Test
	void emptyFeedIsNotAnError() {
		Discovery d = new RssConnector("s", List.of(A), new FakeHttp().on("SECRETTOKENA", "rss-feed-empty.xml"))
			.discover(null);
		assertThat(d.refs()).isEmpty();
		assertThat(d.errors()).isEmpty();
	}

	@Test
	void failingFeedIsReportedByNumberAndHostWithoutLeakingItsUrl() {
		FakeHttp http = new FakeHttp().failOn("SECRETTOKENA", "HTTP 500").on("SECRETTOKENB", "rss-feed-b.xml");
		Discovery d = new RssConnector("jobserve", List.of(A, B), http).discover(null);
		assertThat(d.refs()).hasSize(2);
		assertThat(d.errors()).singleElement()
			.asString()
			.contains("feed 1 (www.jobs.example.test)")
			.contains("HTTP 500")
			.doesNotContain("SECRETTOKEN");
	}

	@Test
	void malformedFeedUrlIsReportedWithoutLeakingIt() {
		String bad = "https://www.jobs.example.test/MySearch.rss?q=java|kafka&token=SECRETTOKENC";
		Discovery d = new RssConnector("s", List.of(bad), new FakeHttp()).discover(null);
		assertThat(d.errors()).singleElement().asString().contains("invalid URL").doesNotContain("SECRETTOKEN");
	}

	@Test
	void urlQuotedInAnUnderlyingErrorIsRedacted() {
		String url = "https://www.jobs.example.test/feed.rss?token=SECRETTOKEND";
		FakeHttp http = new FakeHttp().failOn("SECRETTOKEND", "I/O error on GET request for \"" + url + "\"");
		Discovery d = new RssConnector("s", List.of(url), http).discover(null);
		assertThat(d.errors()).singleElement().asString().contains("<feed URL>").doesNotContain("SECRETTOKEN");
	}

	@Test
	void nonRssResponseIsAFeedError() {
		FakeHttp http = new FakeHttp().onBody("SECRETTOKENA", "<html><body>Login required</body></html>");
		Discovery d = new RssConnector("s", List.of(A), http).discover(null);
		assertThat(d.errors()).singleElement().asString().contains("not an RSS 2.0 feed");
	}

}
