package dev.jobhuntr.ingestion.connectors;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import dev.jobhuntr.ingestion.Discovery;
import dev.jobhuntr.ingestion.FakeHttp;
import dev.jobhuntr.ingestion.ListingRef;
import dev.jobhuntr.ingestion.RawDocument;
import dev.jobhuntr.ingestion.SourcesProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GetworkConnectorTest {

	static final Instant NOW = Instant.parse("2026-12-29T12:00:00Z");

	final List<Duration> pauses = new ArrayList<>();

	@Test
	void searchesRemoteJobsPerPlaceAndListedCompaniesInAnyMode() {
		FakeHttp http = new FakeHttp().onBody("/api/jobs", list(0, 0, 0));
		connector(http, cfg()).discover(null);
		assertThat(http.calls).extracting(URI::getQuery).containsExactly(
				"country=IE&remote=remote&role=backend,ml&limit=100&offset=0",
				"country=IE&company=elastic&role=backend,ml&limit=100&offset=0",
				"country=HK&remote=remote&role=backend,ml&limit=100&offset=0",
				"country=HK&company=elastic&role=backend,ml&limit=100&offset=0",
				"region=europe&remote=remote&role=backend,ml&limit=100&offset=0",
				"region=europe&company=elastic&role=backend,ml&limit=100&offset=0");
		assertThat(pauses).hasSize(6).containsOnly(Duration.ofSeconds(1));
	}

	@Test
	void readsAllPagesAndKeepsAJobFoundTwiceOnce() {
		SourcesProperties.Getwork c = cfg();
		c.setAnyModeCompanies(List.of());
		FakeHttp http = new FakeHttp().onBody("region=europe&remote=remote&role=backend,ml&limit=100&offset=0", list(0, 100, 250))
			.onBody("region=europe&remote=remote&role=backend,ml&limit=100&offset=100", list(100, 200, 250))
			.onBody("region=europe&remote=remote&role=backend,ml&limit=100&offset=200", list(200, 250, 250))
			.onBody("country=IE", list(240, 260, 20))
			.onBody("country=HK", list(0, 0, 0));
		Discovery d = connector(http, c).discover(null);
		assertThat(d.errors()).isEmpty();
		assertThat(d.refs()).hasSize(260);
		ListingRef first = d.refs().get(0);
		assertThat(first.sourceRef()).isEqualTo("gh-acme-240");
		assertThat(first.url()).isEqualTo("https://getwork.dev/jobs/gh-acme-240/");
		assertThat(first.body()).isNull();
	}

	@Test
	void moreJobsThanCanBePagedThroughAreReadPerRole() {
		SourcesProperties.Getwork c = cfg();
		c.setAnyModeCompanies(List.of());
		c.setCountries(List.of());
		FakeHttp http = new FakeHttp().onBody("role=backend,ml", list(0, 100, 368))
			.onBody("role=backend&", list(0, 30, 30))
			.onBody("role=ml&", list(100, 200, 301));
		Discovery d = connector(http, c).discover(null);
		assertThat(d.refs()).hasSize(130);
		assertThat(d.errors()).singleElement().asString().contains("role=ml").contains("301 jobs");
		assertThat(http.calls).noneMatch(u -> u.getQuery().contains("offset=300"));
	}

	@Test
	void oneFailingSearchDoesNotStopTheOthers() {
		FakeHttp http = new FakeHttp().failOn("region=europe&remote", "HTTP 503")
			.onBody("country=HK&remote", "{\"error\":\"no\"}")
			.onBody("/api/jobs", "{\"total\":3,\"jobs\":[{\"id\":\"../admin\"},{\"title\":\"x\"},{\"id\":\"lv-b-1\"}]}");
		Discovery d = connector(http, cfg()).discover(null);
		assertThat(d.refs()).extracting(ListingRef::sourceRef).containsExactly("lv-b-1");
		assertThat(d.errors()).anyMatch(e -> e.contains("HTTP 503"))
			.anyMatch(e -> e.contains("no jobs list"))
			.anyMatch(e -> e.contains("without a usable id"));
	}

	@Test
	void fetchStoresTheJobDetailUnderTheListingsHash() {
		FakeHttp http = new FakeHttp().on("/api/jobs/ab-acme-1/", "getwork-job.json").onBody("/api/jobs/gone/", "{}");
		GetworkConnector c = connector(http, cfg());
		RawDocument doc = c.fetch(new ListingRef("ab-acme-1", "u", GetworkConnector.CONTENT_TYPE, null, "h"), NOW);
		assertThat(doc.source()).isEqualTo("getwork");
		assertThat(doc.body()).isEqualTo(FakeHttp.read("getwork-job.json"));
		assertThat(doc.contentHash()).isEqualTo(RawDocument.sha256("h"));
		assertThatThrownBy(() -> c.fetch(new ListingRef("gone", "u", GetworkConnector.CONTENT_TYPE, null, "h"), NOW))
			.hasMessageContaining("not this job");
	}

	@Test
	void stopsAskingWhenRateLimitedUntilTheNextRun() {
		FakeHttp http = new FakeHttp().failOn("/api/jobs/a/", "HTTP 429")
			.on("/api/jobs/ab-acme-1/", "getwork-job.json")
			.onBody("/api/jobs", list(0, 0, 0));
		GetworkConnector c = connector(http, cfg());
		ListingRef ok = new ListingRef("ab-acme-1", "u", GetworkConnector.CONTENT_TYPE, null, "h");
		assertThatThrownBy(() -> c.fetch(new ListingRef("a", "u", GetworkConnector.CONTENT_TYPE, null, "h"), NOW))
			.hasMessage("HTTP 429");
		assertThatThrownBy(() -> c.fetch(ok, NOW)).hasMessageContaining("rate limited");
		assertThat(http.calls).hasSize(1);

		c.discover(null);
		assertThat(c.fetch(ok, NOW).sourceRef()).isEqualTo("ab-acme-1");
	}

	@Test
	void onlyWhatTheEmployerStatesCountsAsAChange() {
		String base = "{\"id\":\"a\",\"title\":\"Dev\",\"location\":\"Ireland\",\"published_at\":\"2026-12-01T00:00:00Z\",\"stack\":[\"java\"]}";
		assertThat(hash(base.replace("2026-12-01", "2026-12-29").replace("java", "go"))).isEqualTo(hash(base));
		assertThat(hash(base.replace("Ireland", "Spain"))).isNotEqualTo(hash(base));
		assertThat(hash(base.replace("\"id\"", "\"salary\":{\"min\":1,\"max\":2,\"currency\":\"EUR\"},\"id\"")))
			.isNotEqualTo(hash(base));
	}

	@Test
	void theRefCarriesThePostingDate() {
		String jobs = "{\"id\":\"a\",\"published_at\":\"2026-12-28T10:00:00Z\"},{\"id\":\"b\"},{\"id\":\"c\",\"published_at\":\"soon\"}";
		assertThat(connector(new FakeHttp().onBody("/api/jobs", "{\"total\":3,\"jobs\":[" + jobs + "]}"), cfg())
			.discover(null)
			.refs()).extracting(ListingRef::postedAt)
			.containsExactly(Instant.parse("2026-12-28T10:00:00Z"), null, null);
	}

	private String hash(String job) {
		return connector(new FakeHttp().onBody("/api/jobs", "{\"total\":1,\"jobs\":[" + job + "]}"), cfg()).discover(null)
			.refs()
			.get(0)
			.hashInput();
	}

	private GetworkConnector connector(FakeHttp http, SourcesProperties.Getwork c) {
		return new GetworkConnector(http, c, pauses::add);
	}

	private static SourcesProperties.Getwork cfg() {
		SourcesProperties.Getwork c = new SourcesProperties.Getwork();
		c.setRegions(List.of("europe"));
		c.setCountries(List.of("IE", "HK"));
		c.setRoles(List.of("backend", "ml"));
		return c;
	}

	/** A list page with jobs gh-acme-from (inclusive) to gh-acme-to (exclusive). */
	private static String list(int from, int to, int total) {
		return "{\"total\":" + total + ",\"jobs\":[" + IntStream.range(from, to)
			.mapToObj(i -> "{\"id\":\"gh-acme-" + i + "\",\"title\":\"Job " + i + "\"}")
			.collect(Collectors.joining(",")) + "]}";
	}

}
