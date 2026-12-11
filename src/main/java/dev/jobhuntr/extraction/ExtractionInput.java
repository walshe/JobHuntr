package dev.jobhuntr.extraction;

import java.util.ArrayList;
import java.util.List;

import dev.jobhuntr.ingestion.RawDocument;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.parser.Parser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Turns a raw document into compact plain text for the LLM (design D4: cut tokens). */
public final class ExtractionInput {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private ExtractionInput() {
	}

	public static String toText(RawDocument doc) {
		return switch (doc.contentType()) {
			case "application/json" -> remotive(doc.body());
			case "application/rss+xml" -> rssItem(doc.body());
			default -> htmlToText(doc.body());
		};
	}

	static String htmlToText(String html) {
		Document d = Jsoup.parse(html);
		d.outputSettings().prettyPrint(false);
		d.select("br").after("\\n");
		d.select("p, li, div, h1, h2, h3, h4").before("\\n");
		String text = d.text().replace("\\n", "\n");
		return text.replaceAll("[ \\t\\x0B\\f\\r]+", " ").replaceAll("\\n\\s*\\n+", "\n").trim();
	}

	private static String rssItem(String xml) {
		Document item = Jsoup.parse(xml, "", Parser.xmlParser());
		String title = item.select("title").text();
		String pubDate = item.select("pubDate").text();
		String description = htmlToText(item.select("description").text());
		return "Title: " + title + "\nPublished: " + pubDate + "\n\n" + description;
	}

	/** Remotive JSON: structured fields go first as hints, then the cleaned description. */
	private static String remotive(String json) {
		JsonNode j = JSON.readTree(json);
		List<String> lines = new ArrayList<>();
		for (String f : List.of("title", "company_name", "job_type", "candidate_required_location", "salary",
				"publication_date")) {
			String v = j.path(f).asString("");
			if (!v.isBlank()) {
				lines.add(f + ": " + v);
			}
		}
		lines.add("");
		lines.add(htmlToText(j.path("description").asString("")));
		return String.join("\n", lines);
	}

}
