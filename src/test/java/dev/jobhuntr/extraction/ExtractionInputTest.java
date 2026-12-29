package dev.jobhuntr.extraction;

import java.time.Instant;

import dev.jobhuntr.ingestion.FakeHttp;
import dev.jobhuntr.ingestion.RawDocument;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ExtractionInputTest {

	@Test
	void getworkJobGivesTheEmployersFieldsThenTheDescription() {
		String body = FakeHttp.read("getwork-job.json");
		RawDocument doc = RawDocument.of("getwork", "r", null, Instant.now(),
				dev.jobhuntr.ingestion.connectors.GetworkConnector.CONTENT_TYPE, body);
		assertThat(ExtractionInput.toText(doc)).isEqualTo("""
				title: Senior Backend Engineer
				company_name: Acme
				employment_type: full-time
				work_mode: remote
				location: Remote; EMEA; Canada
				candidates: worldwide
				salary: 140000-230000 USD per year
				published: 2026-12-09T17:15:17Z

				Acme builds things.
				You bring:
				- Java
				- Latency <5 ms & more""");
		assertThat(ExtractionInput.postedAt(doc)).isEqualTo(Instant.parse("2026-12-09T17:15:17Z"));

		// "onsite" is unreliable on this site, so the text decides.
		RawDocument onsite = RawDocument.of("getwork", "r", null, Instant.now(), doc.contentType(),
				body.replace("\"remote\": \"remote\"", "\"remote\": \"onsite\""));
		assertThat(ExtractionInput.toText(onsite)).doesNotContain("work_mode").doesNotContain("onsite");
	}

	@Test
	void postedAtFromRssPubDateAndRemotivePublicationDate() {
		String item = "<item><title>t</title><pubDate>Fri, 11 Dec 2026 10:00:00 GMT</pubDate></item>";
		assertThat(ExtractionInput.postedAt(RawDocument.of("s", "r", null, Instant.now(), "application/rss+xml", item)))
			.isEqualTo(Instant.parse("2026-12-11T10:00:00Z"));
		String job = "{\"id\":1,\"publication_date\":\"2026-12-08T21:48:02\"}";
		assertThat(ExtractionInput.postedAt(RawDocument.of("s", "r", null, Instant.now(), "application/json", job)))
			.isEqualTo(Instant.parse("2026-12-08T21:48:02Z"));
		assertThat(ExtractionInput.postedAt(RawDocument.of("s", "r", null, Instant.now(), "text/html", "<p>x</p>")))
			.isNull();
		assertThat(FakeHttp.read("rss-feed-a.xml")).isNotBlank();
	}

}
