package dev.jobhuntr.ingestion;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

import dev.jobhuntr.ingestion.connectors.GetworkConnector;
import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;
import tools.jackson.databind.json.JsonMapper;

/** When the source says a listing was posted: Remotive publication_date, RSS pubDate, getwork published_at. */
public final class PostedDate {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private PostedDate() {
	}

	/** Null when the source gives no date, or one that can't be read. */
	public static Instant of(RawDocument doc) {
		try {
			return switch (doc.contentType()) {
				case "application/json" -> {
					String d = JSON.readTree(doc.body()).path("publication_date").asString("");
					yield d.isBlank() ? null : LocalDateTime.parse(d).toInstant(ZoneOffset.UTC);
				}
				case "application/rss+xml" -> {
					String d = Jsoup.parse(doc.body(), "", Parser.xmlParser()).select("pubDate").text();
					yield d.isBlank() ? null
							: ZonedDateTime.parse(d, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
				}
				case GetworkConnector.CONTENT_TYPE -> parse(JSON.readTree(doc.body()).path("published_at").asString(""));
				default -> null; // HN comments: the thread month is known, the comment time isn't stored
			};
		}
		catch (RuntimeException e) {
			return null;
		}
	}

	/** An ISO-8601 instant, or null when it is blank or can't be read. */
	public static Instant parse(String iso) {
		try {
			return iso.isBlank() ? null : Instant.parse(iso);
		}
		catch (RuntimeException e) {
			return null;
		}
	}

}
