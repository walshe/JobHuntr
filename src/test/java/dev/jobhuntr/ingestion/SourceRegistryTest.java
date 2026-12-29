package dev.jobhuntr.ingestion;

import java.time.Clock;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SourceRegistryTest {

	@Test
	void indexedFeedUrlWithCommasIsBoundAsOneFeed() {
		String url = "https://www.jobs.example.test/MySearch.rss?type=Contract,Temporary&token=X";
		var source = new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(
				java.util.Map.of("jobhuntr.sources.rss.jobserve.feeds[0]", url));
		SourcesProperties p = new org.springframework.boot.context.properties.bind.Binder(source)
			.bind("jobhuntr.sources", SourcesProperties.class)
			.get();
		assertThat(p.getRss().get("jobserve").usableFeeds()).containsExactly(url);
	}

	@Test
	void environmentVariableTurnsAnRssSourceOff() {
		// The documented off switch for a source with a default feed (e.g. We Work Remotely).
		var env = new org.springframework.core.env.SystemEnvironmentPropertySource("env",
				java.util.Map.of("JOBHUNTR_SOURCES_RSS_WEWORKREMOTELY_ENABLED", "false"));
		var defaults = new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(
				java.util.Map.of("jobhuntr.sources.rss.weworkremotely.feeds[0]", "https://feeds.example.test/a.rss"));
		SourcesProperties p = new org.springframework.boot.context.properties.bind.Binder(
				org.springframework.boot.context.properties.source.ConfigurationPropertySource.from(env), defaults)
			.bind("jobhuntr.sources", SourcesProperties.class)
			.get();
		assertThat(p.getRss().get("weworkremotely").isEnabled()).isFalse();
		assertThat(p.getRss().get("weworkremotely").usableFeeds()).hasSize(1);
	}

	@Test
	void disabledSourcesAndRssWithoutFeedsAreNotRegistered() {
		SourcesProperties p = new SourcesProperties();
		p.getHn().setEnabled(false);
		p.getGetwork().setEnabled(false);
		SourcesProperties.Rss withFeed = new SourcesProperties.Rss();
		withFeed.setFeeds(List.of("https://feeds.example.test/a.rss"));
		SourcesProperties.Rss blank = new SourcesProperties.Rss();
		blank.setFeeds(List.of("")); // unset env var
		SourcesProperties.Rss off = new SourcesProperties.Rss();
		off.setFeeds(List.of("https://feeds.example.test/b.rss"));
		off.setEnabled(false);
		p.getRss().put("jobserve", withFeed);
		p.getRss().put("weworkremotely", blank);
		p.getRss().put("other", off);

		SourceRegistry r = new SourceRegistry(p, new FakeHttp(), Clock.systemUTC(), d -> {
		});
		assertThat(r.ids()).containsExactly("remotive", "jobserve");
	}

}
