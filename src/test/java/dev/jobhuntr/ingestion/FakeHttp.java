package dev.jobhuntr.ingestion;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/** Replays recorded responses from src/test/resources/fixtures/http by URI rule; records calls. */
public class FakeHttp implements HttpFetcher {

	private static final Path FIXTURES = Path.of("src/test/resources/fixtures/http");

	private final List<Rule> rules = new ArrayList<>();

	public final List<URI> calls = new ArrayList<>();

	private record Rule(Predicate<URI> match, Function<URI, String> body) {
	}

	public FakeHttp on(String uriContains, String fixture) {
		rules.add(new Rule(u -> u.toString().contains(uriContains), u -> read(fixture)));
		return this;
	}

	public FakeHttp onBody(String uriContains, String body) {
		rules.add(new Rule(u -> u.toString().contains(uriContains), u -> body));
		return this;
	}

	public FakeHttp failOn(String uriContains, String message) {
		rules.add(new Rule(u -> u.toString().contains(uriContains), u -> {
			throw new FetchException(message, null);
		}));
		return this;
	}

	@Override
	public String get(URI uri) {
		calls.add(uri);
		return rules.stream()
			.filter(r -> r.match().test(uri))
			.findFirst()
			.orElseThrow(() -> new FetchException("HTTP 404 (no fixture for " + uri + ")", null))
			.body()
			.apply(uri);
	}

	public static String read(String fixture) {
		try {
			return Files.readString(FIXTURES.resolve(fixture));
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

}
