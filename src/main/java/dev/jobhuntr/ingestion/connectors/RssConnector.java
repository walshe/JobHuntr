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
import dev.jobhuntr.ingestion.SourceConnector;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;

/**
 * Generic RSS connector (source-ingestion spec, design D3a): one instance per configured site, any
 * number of feeds. One raw document per {@code <item>} (its XML), keyed by guid, else link. The hash
 * covers only title, link and description (plus content:encoded when present), so a rebuilt channel
 * doesn't trigger re-extraction. The
 * same guid in several feeds is stored once. A failing feed doesn't stop the others; it is reported
 * by number and host only, never by URL, because feed URLs often contain personal tokens.
 */
public class RssConnector implements SourceConnector {

	private final String id;

	private final List<String> feeds;

	private final HttpFetcher http;

	public RssConnector(String id, List<String> feeds, HttpFetcher http) {
		this.id = id;
		this.feeds = List.copyOf(feeds);
		this.http = http;
	}

	@Override
	public String id() {
		return id;
	}

	@Override
	public Discovery discover(Instant since) {
		Map<String, ListingRef> refs = new LinkedHashMap<>();
		List<String> errors = new ArrayList<>();
		for (int i = 0; i < feeds.size(); i++) {
			String feed = feeds.get(i);
			URI uri;
			try {
				uri = URI.create(feed);
			}
			catch (IllegalArgumentException e) {
				// The exception message quotes the whole URL, token included: never pass it on.
				errors.add(label(i, feed) + ": invalid URL");
				continue;
			}
			try {
				Document doc = Jsoup.parse(http.get(uri), feed, Parser.xmlParser());
				if (doc.selectFirst("rss > channel") == null) {
					throw new IllegalArgumentException("not an RSS 2.0 feed");
				}
				for (Element item : doc.select("rss > channel > item")) {
					String title = text(item, "title");
					String link = text(item, "link");
					String description = text(item, "description");
					String guid = text(item, "guid");
					String ref = !guid.isBlank() ? guid : link;
					if (ref.isBlank()) {
						errors.add(label(i, feed) + ": skipped an item with neither guid nor link");
						continue;
					}
					// The full text some feeds put in content:encoded counts too, but only when present, so items
					// without it (JobServe, We Work Remotely) keep the hash they had before.
					Element full = contentEncoded(item);
					String hashInput = title + "\n" + link + "\n" + description
							+ (full == null ? "" : "\n" + full.text().trim());
					refs.putIfAbsent(ref, new ListingRef(ref, link.isBlank() ? null : link, "application/rss+xml",
							item.outerHtml(), hashInput));
				}
			}
			catch (RuntimeException e) {
				errors.add(label(i, feed) + ": " + redact(e.getMessage(), feed));
			}
		}
		return Discovery.of(new ArrayList<>(refs.values()), errors);
	}

	private static Element contentEncoded(Element item) {
		for (Element c : item.children()) {
			if (c.tagName().equalsIgnoreCase("content:encoded")) {
				return c;
			}
		}
		return null;
	}

	private static String text(Element item, String tag) {
		Element e = item.selectFirst(tag);
		return e == null ? "" : e.text().trim();
	}

	/** Removes the feed URL (and its query string) from a message, in case an underlying library quoted it. */
	static String redact(String message, String url) {
		if (message == null) {
			return "error";
		}
		String m = message.replace(url, "<feed URL>");
		int q = url.indexOf('?');
		return q < 0 ? m : m.replace(url.substring(q + 1), "<query>");
	}

	/** "feed 2 (www.jobserve.com)": identifies the feed without exposing tokens in its URL. */
	static String label(int index, String url) {
		String host;
		try {
			host = URI.create(url).getHost();
		}
		catch (IllegalArgumentException e) {
			host = null;
		}
		return "feed " + (index + 1) + " (" + (host == null ? "invalid URL" : host) + ")";
	}

}
