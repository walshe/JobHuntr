package dev.jobhuntr.extraction;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import dev.jobhuntr.ingestion.FakeHttp;
import dev.jobhuntr.ingestion.RawDocument;
import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** posting-extraction spec, "RSS item extraction input", against real items from each board. */
class RssExtractionInputTest {

	/** The raw document body the RSS connector stores: the item's XML. */
	static RawDocument item(String fixture) {
		String item = Jsoup.parse(FakeHttp.read(fixture), "", Parser.xmlParser())
			.selectFirst("rss > channel > item")
			.outerHtml();
		return RawDocument.of("rss", "ref", null, Instant.now(), "application/rss+xml", item);
	}

	static List<String> lines(String text) {
		return Arrays.asList(text.split("\n"));
	}

	@Test
	void fullTextComesFromContentEncodedWhenPresent() {
		String text = ExtractionInput.toText(item("rss-jobicy-item.xml"));
		// Jobicy's description is a short teaser; content:encoded holds the whole job (~3,300 chars).
		assertThat(text.length()).isGreaterThan(2000);
		assertThat(lines(text)).contains("job_listing:job_type: Contract", "job_listing:location: LATAM");
	}

	@Test
	void fallsBackToDescriptionAndPassesFeedFieldsAsHints() {
		String text = ExtractionInput.toText(item("rss-wwr-item.xml"));
		assertThat(text.length()).isGreaterThan(3000);
		List<String> lines = lines(text);
		assertThat(lines.get(0)).startsWith("Title: ");
		assertThat(lines.get(1)).startsWith("Published: ");
		assertThat(lines).contains("region: Anywhere in the World", "type: Full-Time");
		// Hints come before the text, which starts after the first blank line.
		assertThat(lines.indexOf("type: Full-Time")).isLessThan(lines.indexOf(""));
	}

	@Test
	void repeatedFieldsAreJoinedAndNoiseIsLeftOut() {
		String text = ExtractionInput.toText(item("rss-himalayas-item.xml"));
		List<String> tz = lines(text).stream().filter(l -> l.startsWith("himalayasJobs:timezoneRestriction: ")).toList();
		assertThat(tz).hasSize(1);
		assertThat(tz.get(0)).contains(", ");
		assertThat(lines(text)).contains("himalayasJobs:locationRestriction: United States");
		assertThat(text).doesNotContain("companyLogo", "media:content", "guid:", "cdn-images.himalayas.app");
	}

	@Test
	void longValuesAreDroppedAndFieldLinesAreCapped() {
		StringBuilder xml = new StringBuilder("<item><title>T</title><description>Body</description>");
		xml.append("<summary_note>").append("x".repeat(ExtractionInput.MAX_FIELD_CHARS + 1)).append("</summary_note>");
		for (int i = 0; i < 40; i++) {
			xml.append("<field").append(i).append(">").append("v".repeat(60)).append("</field").append(i).append(">");
		}
		xml.append("</item>");
		var item = Jsoup.parse(xml.toString(), "", Parser.xmlParser()).selectFirst("item");
		List<String> fields = ExtractionInput.feedFields(item);
		assertThat(fields).noneMatch(l -> l.startsWith("summary_note"));
		assertThat(String.join("\n", fields).length()).isLessThanOrEqualTo(ExtractionInput.MAX_FIELDS_CHARS);
		assertThat(fields).isNotEmpty().first().asString().startsWith("field0: ");
	}

	@Test
	void jobServeItemsHaveNoHintLines() throws Exception {
		// JobServe items have only title, link, guid, pubDate and description, so their input is unchanged.
		String body = JsonMapper.builder().build()
			.readTree(Files.readString(Path.of("src/test/resources/eval/extraction/jobserve-R09BB5DC39A04EC4828_jsap.json")))
			.path("body")
			.asString();
		String text = ExtractionInput.toText(RawDocument.of("jobserve", "r", null, Instant.now(), "application/rss+xml", body));
		assertThat(lines(text).get(2)).isEmpty();
	}

}
