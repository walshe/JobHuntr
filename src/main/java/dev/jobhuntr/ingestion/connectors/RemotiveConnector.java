package dev.jobhuntr.ingestion.connectors;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.jobhuntr.ingestion.Discovery;
import dev.jobhuntr.ingestion.HttpFetcher;
import dev.jobhuntr.ingestion.ListingRef;
import dev.jobhuntr.ingestion.Pacer;
import dev.jobhuntr.ingestion.SourceConnector;
import dev.jobhuntr.ingestion.SourcesProperties;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Remotive public API (source-ingestion spec): one request per configured category, one raw document
 * per job keyed by the Remotive job id. Respects Remotive's terms: requests are spaced (no more than
 * 2 per minute) and the source is skipped if fetched within {@code minInterval} (Remotive advises at
 * most 4 fetches a day). The last fetch is the later of the last successful run (from the database,
 * so it survives restarts) and this instance's own last fetch. The free API returns only the latest ~13 jobs per request. Listings keep
 * Remotive's URL and the source id "remotive" so results link back to and credit Remotive, as its
 * terms require.
 */
public class RemotiveConnector implements SourceConnector {

	static final String API = "https://remotive.com/api/remote-jobs";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final HttpFetcher http;

	private final SourcesProperties.Remotive config;

	private final Clock clock;

	private final Pacer pacer;

	private Instant lastFetched;

	public RemotiveConnector(HttpFetcher http, SourcesProperties.Remotive config, Clock clock, Pacer pacer) {
		this.http = http;
		this.config = config;
		this.clock = clock;
		this.pacer = pacer;
	}

	@Override
	public String id() {
		return "remotive";
	}

	@Override
	public synchronized Discovery discover(Instant since) {
		Instant now = clock.instant();
		// since (last successful run, from the database) survives restarts; lastFetched (this process)
		// also covers runs where only some categories failed.
		Instant last = latest(since, lastFetched);
		if (last != null && Duration.between(last, now).compareTo(config.getMinInterval()) < 0) {
			return Discovery.skipped("fetched " + Duration.between(last, now).toMinutes()
					+ " min ago; Remotive asks for at most 4 fetches a day (min interval " + config.getMinInterval() + ")");
		}
		Map<String, ListingRef> refs = new LinkedHashMap<>();
		List<String> errors = new ArrayList<>();
		List<String> categories = config.getCategories();
		for (int i = 0; i < categories.size(); i++) {
			String category = categories.get(i);
			try {
				if (i > 0) {
					pacer.pause(config.getRequestSpacing());
				}
				URI uri = UriComponentsBuilder.fromUriString(API).queryParam("category", category).build().toUri();
				for (JsonNode job : JSON.readTree(http.get(uri)).path("jobs")) {
					String id = job.path("id").asString("");
					if (id.isBlank()) {
						errors.add("category " + category + ": skipped a job without an id");
						continue;
					}
					refs.putIfAbsent(id, new ListingRef(id, job.path("url").asString(), "application/json",
							JSON.writeValueAsString(job), null));
				}
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				errors.add("interrupted before category " + category);
				break;
			}
			catch (RuntimeException e) {
				errors.add("category " + category + ": " + e.getMessage());
			}
		}
		if (errors.size() < categories.size()) {
			lastFetched = now;
		}
		return Discovery.of(new ArrayList<>(refs.values()), errors);
	}

	private static Instant latest(Instant a, Instant b) {
		if (a == null) {
			return b;
		}
		return b == null || a.isAfter(b) ? a : b;
	}

}
