package dev.jobhuntr.ingestion;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import dev.jobhuntr.ingestion.connectors.GetworkConnector;
import dev.jobhuntr.ingestion.connectors.HnHiringConnector;
import dev.jobhuntr.ingestion.connectors.RemotiveConnector;
import dev.jobhuntr.ingestion.connectors.RssConnector;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The enabled sources, built from {@link SourcesProperties}. Disabled sources, and RSS sources with no
 * usable feed URL, are not registered: they are neither run nor reported (source-ingestion spec).
 */
@Component
public class SourceRegistry {

	private final Map<String, SourceConnector> enabled = new LinkedHashMap<>();

	@Autowired
	public SourceRegistry(SourcesProperties props, HttpFetcher http, Clock clock, Pacer pacer) {
		this(build(props, http, clock, pacer));
	}

	public SourceRegistry(List<SourceConnector> connectors) {
		connectors.forEach(c -> {
			if (enabled.putIfAbsent(c.id(), c) != null) {
				throw new IllegalStateException("Duplicate source id: " + c.id());
			}
		});
	}

	private static List<SourceConnector> build(SourcesProperties props, HttpFetcher http, Clock clock, Pacer pacer) {
		List<SourceConnector> list = new ArrayList<>();
		if (props.getRemotive().isEnabled()) {
			list.add(new RemotiveConnector(http, props.getRemotive(), clock, pacer));
		}
		if (props.getHn().isEnabled()) {
			list.add(new HnHiringConnector(http, clock));
		}
		if (props.getGetwork().isEnabled()) {
			list.add(new GetworkConnector(http, props.getGetwork(), pacer));
		}
		props.getRss().forEach((id, rss) -> {
			if (rss.isEnabled() && !rss.usableFeeds().isEmpty()) {
				list.add(new RssConnector(id, rss.usableFeeds(), http));
			}
		});
		return list;
	}

	public List<SourceConnector> all() {
		return List.copyOf(enabled.values());
	}

	public List<String> ids() {
		return List.copyOf(enabled.keySet());
	}

	public Optional<SourceConnector> find(String id) {
		return Optional.ofNullable(enabled.get(id));
	}

}
