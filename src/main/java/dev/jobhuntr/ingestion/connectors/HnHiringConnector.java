package dev.jobhuntr.ingestion.connectors;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import dev.jobhuntr.ingestion.Discovery;
import dev.jobhuntr.ingestion.HttpFetcher;
import dev.jobhuntr.ingestion.ListingRef;
import dev.jobhuntr.ingestion.SourceConnector;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Hacker News "Ask HN: Who is hiring?" threads for the current and previous month, via the Algolia
 * API (source-ingestion spec). Threads are found by exact title, whichever account posted them; when
 * several match exactly, the one with most comments wins (impostor threads are small). One raw
 * document per top-level comment; replies and deleted comments are ignored, and non-job comments are
 * left to extraction. Freelancer threads are not ingested (spike 2: no hiring posts).
 */
public class HnHiringConnector implements SourceConnector {

	static final String SEARCH = "https://hn.algolia.com/api/v1/search";

	static final String ITEMS = "https://hn.algolia.com/api/v1/items/";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final HttpFetcher http;

	private final Clock clock;

	public HnHiringConnector(HttpFetcher http, Clock clock) {
		this.http = http;
		this.clock = clock;
	}

	@Override
	public String id() {
		return "hn";
	}

	static String threadTitle(YearMonth month) {
		return "Ask HN: Who is hiring? (" + month.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " "
				+ month.getYear() + ")";
	}

	@Override
	public Discovery discover(Instant since) {
		YearMonth current = YearMonth.from(clock.instant().atZone(ZoneOffset.UTC));
		List<ListingRef> refs = new ArrayList<>();
		List<String> errors = new ArrayList<>();
		for (YearMonth month : List.of(current, current.minusMonths(1))) {
			String title = threadTitle(month);
			try {
				Optional<String> threadId = findThread(title);
				if (threadId.isEmpty()) {
					continue; // not posted yet (early in the month) or not indexed: not an error
				}
				JsonNode item = JSON.readTree(http.get(URI.create(ITEMS + threadId.get())));
				for (JsonNode c : item.path("children")) {
					String text = c.path("text").asString(null);
					if (text == null || text.isBlank()) {
						continue; // deleted or empty
					}
					String id = c.path("id").asString();
					refs.add(new ListingRef(id, "https://news.ycombinator.com/item?id=" + id, "text/html", text, null));
				}
			}
			catch (RuntimeException e) {
				errors.add("'" + title + "': " + e.getMessage());
			}
		}
		return Discovery.of(refs, errors);
	}

	private Optional<String> findThread(String title) {
		URI uri = UriComponentsBuilder.fromUriString(SEARCH)
			.queryParam("tags", "story")
			.queryParam("query", "\"" + title + "\"")
			.queryParam("hitsPerPage", 10)
			.encode()
			.build()
			.toUri();
		JsonNode best = null;
		for (JsonNode h : JSON.readTree(http.get(uri)).path("hits")) {
			if (title.equals(h.path("title").asString())
					&& (best == null || h.path("num_comments").asInt() > best.path("num_comments").asInt())) {
				best = h;
			}
		}
		return Optional.ofNullable(best).map(h -> h.path("objectID").asString());
	}

}
