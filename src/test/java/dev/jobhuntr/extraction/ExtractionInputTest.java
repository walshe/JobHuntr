package dev.jobhuntr.extraction;

import java.time.Instant;

import dev.jobhuntr.ingestion.FakeHttp;
import dev.jobhuntr.ingestion.RawDocument;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ExtractionInputTest {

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
