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

	/** When the source says the listing was posted (Remotive publication_date, RSS pubDate); else null. */
	public static java.time.Instant postedAt(RawDocument doc) {
		try {
			return switch (doc.contentType()) {
				case "application/json" -> {
					String d = JSON.readTree(doc.body()).path("publication_date").asString("");
					yield d.isBlank() ? null
							: java.time.LocalDateTime.parse(d).toInstant(java.time.ZoneOffset.UTC);
				}
				case "application/rss+xml" -> {
					String d = Jsoup.parse(doc.body(), "", Parser.xmlParser()).select("pubDate").text();
					yield d.isBlank() ? null
							: java.time.ZonedDateTime.parse(d, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
								.toInstant();
				}
				default -> null; // HN comments: the thread month is known, the comment time isn't stored
			};
		}
		catch (RuntimeException e) {
			return null;
		}
	}

	static String htmlToText(String html) {
		Document d = Jsoup.parse(html);
		d.outputSettings().prettyPrint(false);
		d.select("br").after("\\n");
		d.select("p, li, div, h1, h2, h3, h4").before("\\n");
		String text = d.text().replace("\\n", "\n");
		return text.replaceAll("[ \\t\\x0B\\f\\r]+", " ").replaceAll("\\n\\s*\\n+", "\n").trim();
	}

	/** RSS elements that are never feed-field hints: the header, the text itself, and identifiers. */
	private static final java.util.Set<String> NOT_FIELDS = java.util.Set.of("title", "link", "guid", "pubdate",
			"description", "content:encoded");

	static final int MAX_FIELD_CHARS = 300;

	static final int MAX_FIELDS_CHARS = 1500;

	/**
	 * RSS item (posting-extraction spec, "RSS item extraction input"): title and date, then the feed's own
	 * fields as {@code name: value} hint lines, then the full text: {@code content:encoded} when the feed
	 * provides it (Himalayas, Jobicy), else {@code description} (JobServe, We Work Remotely).
	 */
	private static String rssItem(String xml) {
		Document d = Jsoup.parse(xml, "", Parser.xmlParser());
		org.jsoup.nodes.Element item = d.selectFirst("item");
		if (item == null) {
			item = d;
		}
		String full = child(item, "content:encoded");
		if (full.isBlank()) {
			full = child(item, "description");
		}
		StringBuilder sb = new StringBuilder("Title: ").append(child(item, "title"))
			.append("\nPublished: ").append(child(item, "pubDate"));
		List<String> fields = feedFields(item);
		if (!fields.isEmpty()) {
			sb.append("\n").append(String.join("\n", fields));
		}
		return sb.append("\n\n").append(htmlToText(full)).toString();
	}

	private static String child(org.jsoup.nodes.Element item, String name) {
		for (org.jsoup.nodes.Element c : item.children()) {
			if (c.tagName().equalsIgnoreCase(name)) {
				return c.text().trim();
			}
		}
		return "";
	}

	/**
	 * The item's other short child elements, e.g. WWR {@code type: Contract}, Jobicy
	 * {@code job_listing:salary_min: 25}. Media/image elements, URLs, empty and long values are left out;
	 * repeated elements become one line; lines stop once they would pass {@link #MAX_FIELDS_CHARS}.
	 */
	static List<String> feedFields(org.jsoup.nodes.Element item) {
		java.util.Map<String, java.util.LinkedHashSet<String>> byName = new java.util.LinkedHashMap<>();
		for (org.jsoup.nodes.Element c : item.children()) {
			String name = c.tagName();
			String lower = name.toLowerCase(java.util.Locale.ROOT);
			if (NOT_FIELDS.contains(lower) || lower.startsWith("media:") || lower.contains("image")) {
				continue;
			}
			String value = c.text().replaceAll("\\s+", " ").trim();
			if (value.isEmpty() || value.length() > MAX_FIELD_CHARS || value.matches("(?i)https?://\\S+")) {
				continue;
			}
			byName.computeIfAbsent(name, k -> new java.util.LinkedHashSet<>()).add(value);
		}
		List<String> lines = new ArrayList<>();
		int total = 0;
		for (var e : byName.entrySet()) {
			String line = e.getKey() + ": " + String.join(", ", e.getValue());
			if (total + line.length() > MAX_FIELDS_CHARS) {
				break;
			}
			lines.add(line);
			total += line.length() + 1;
		}
		return lines;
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
