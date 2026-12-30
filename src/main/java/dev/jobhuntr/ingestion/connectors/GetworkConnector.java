package dev.jobhuntr.ingestion.connectors;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.jobhuntr.ingestion.Discovery;
import dev.jobhuntr.ingestion.HttpFetcher;
import dev.jobhuntr.ingestion.ListingRef;
import dev.jobhuntr.ingestion.Pacer;
import dev.jobhuntr.ingestion.PostedDate;
import dev.jobhuntr.ingestion.RawDocument;
import dev.jobhuntr.ingestion.SourceConnector;
import dev.jobhuntr.ingestion.SourcesProperties;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * getwork.dev JSON API (source-ingestion spec, getwork-source design): remote developer jobs for the
 * configured regions and countries, plus every job of a few companies whose remote jobs the site marks as
 * on-site. The lists have no descriptions, so discovery returns refs without a body, and {@link #fetch}
 * requests one job; the run skips that request for listings it already has unchanged (design D3).
 */
public class GetworkConnector implements SourceConnector {

	/** One job's detail JSON; its own type, because "application/json" means a Remotive job to extraction. */
	public static final String CONTENT_TYPE = "application/vnd.getwork.job+json";

	static final String API = "https://getwork.dev/api/jobs";

	static final int PAGE = 100;

	/** The API refuses a larger offset, so one query reaches at most {@code MAX_OFFSET + PAGE} jobs. */
	static final int MAX_OFFSET = 200;

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final HttpFetcher http;

	private final SourcesProperties.Getwork config;

	private final Pacer pacer;

	/** Set when the site answers 429 (too many requests): nothing more is requested until the next run. */
	private volatile boolean rateLimited;

	public GetworkConnector(HttpFetcher http, SourcesProperties.Getwork config, Pacer pacer) {
		this.http = http;
		this.config = config;
		this.pacer = pacer;
	}

	@Override
	public String id() {
		return "getwork";
	}

	@Override
	public Discovery discover(Instant since) {
		rateLimited = false;
		// One role posted for several places is listed once per search, as whichever posting the site picks. So
		// each country gets its own search: "europe" can show a role's UK posting and hide its Irish one.
		List<Map<String, String>> places = new ArrayList<>();
		config.getCountries().forEach(c -> places.add(Map.of("country", c)));
		config.getRegions().forEach(r -> places.add(Map.of("region", r)));
		Map<String, ListingRef> refs = new LinkedHashMap<>();
		List<String> errors = new ArrayList<>();
		for (Map<String, String> place : places) {
			search(with(place, "remote", "remote"), refs, errors);
			for (String company : config.getAnyModeCompanies()) {
				search(with(place, "company", company), refs, errors);
			}
		}
		return Discovery.of(new ArrayList<>(refs.values()), errors);
	}

	/** One search over all roles; when it has more results than can be paged through, one search per role. */
	private void search(Map<String, String> query, Map<String, ListingRef> refs, List<String> errors) {
		List<String> roles = config.getRoles();
		try {
			Map<String, String> all = roles.isEmpty() ? query : with(query, "role", String.join(",", roles));
			JsonNode first = page(all, 0);
			if (total(first) <= MAX_OFFSET + PAGE || roles.size() < 2) {
				collect(all, first, refs, errors);
				return;
			}
		}
		catch (RuntimeException e) {
			errors.add(query + ": " + e.getMessage());
			return;
		}
		for (String role : roles) {
			Map<String, String> one = with(query, "role", role);
			try {
				collect(one, page(one, 0), refs, errors);
			}
			catch (RuntimeException e) {
				errors.add(one + ": " + e.getMessage());
			}
		}
	}

	private void collect(Map<String, String> query, JsonNode first, Map<String, ListingRef> refs, List<String> errors) {
		int total = total(first);
		if (total > MAX_OFFSET + PAGE) {
			errors.add(query + ": " + total + " jobs, only the newest " + (MAX_OFFSET + PAGE) + " can be read");
		}
		JsonNode page = first;
		for (int offset = 0;;) {
			for (JsonNode job : page.path("jobs")) {
				String id = job.path("id").asString("");
				// The id becomes part of a request path.
				if (!id.matches("[A-Za-z0-9_-][A-Za-z0-9._-]*")) {
					errors.add(query + ": skipped a job without a usable id");
					continue;
				}
				refs.putIfAbsent(id,
						new ListingRef(id, "https://getwork.dev/jobs/" + id + "/", CONTENT_TYPE, null, hashInput(job),
								PostedDate.parse(job.path("published_at").asString(""))));
			}
			offset += PAGE;
			if (offset >= total || offset > MAX_OFFSET || page.path("jobs").isEmpty()) {
				return;
			}
			page = page(query, offset);
		}
	}

	/**
	 * What counts as a change to a job (design D3): what the employer states. Left out are the publication
	 * date, which moves when a posting is refreshed (it travels in the ref instead), and the
	 * tags the site derives (stack, seniority, role).
	 */
	private static String hashInput(JsonNode job) {
		ObjectNode h = JSON.createObjectNode();
		h.put("title", job.path("title").asString(""));
		h.put("company", job.path("company").path("name").asString(""));
		h.put("location", job.path("location").asString(""));
		h.put("remote", job.path("remote").asString(""));
		JsonNode salary = job.path("salary");
		h.put("salary", salary.path("min").asString("") + "-" + salary.path("max").asString("") + " "
				+ salary.path("currency").asString(""));
		return JSON.writeValueAsString(h);
	}

	@Override
	public RawDocument fetch(ListingRef ref, Instant now) {
		String body = get(URI.create(API + "/" + ref.sourceRef() + "/"));
		JsonNode job = JSON.readTree(body);
		if (!ref.sourceRef().equals(job.path("id").asString(""))
				|| job.path("untrusted_description").asString("").isBlank()) {
			throw new IllegalStateException("the response is not this job, or has no description");
		}
		return new RawDocument(id(), ref.sourceRef(), ref.url(), now, ref.contentType(), body,
				RawDocument.sha256(ref.hashInput()));
	}

	private JsonNode page(Map<String, String> query, int offset) {
		UriComponentsBuilder uri = UriComponentsBuilder.fromUriString(API);
		query.forEach(uri::queryParam);
		JsonNode page = JSON
			.readTree(get(uri.queryParam("limit", PAGE).queryParam("offset", offset).encode().build().toUri()));
		if (!page.path("jobs").isArray()) {
			throw new IllegalStateException("unexpected response: no jobs list");
		}
		return page;
	}

	private static int total(JsonNode page) {
		return page.path("total").asInt(page.path("jobs").size());
	}

	/** Every request waits first: it is a small free service, and a first run makes hundreds of them. */
	private String get(URI uri) {
		if (rateLimited) {
			throw new HttpFetcher.FetchException("not requested: rate limited, will retry next run", null);
		}
		try {
			pacer.pause(config.getRequestSpacing());
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("interrupted", e);
		}
		try {
			return http.get(uri);
		}
		catch (HttpFetcher.FetchException e) {
			rateLimited = "HTTP 429".equals(e.getMessage());
			throw e;
		}
	}

	private static Map<String, String> with(Map<String, String> query, String name, String value) {
		Map<String, String> q = new LinkedHashMap<>(query);
		q.put(name, value);
		return q;
	}

}
