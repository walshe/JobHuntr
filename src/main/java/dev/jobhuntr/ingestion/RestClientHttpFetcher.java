package dev.jobhuntr.ingestion;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** {@link HttpFetcher} over Spring's RestClient, with timeouts and a generic User-Agent. */
@Component
public class RestClientHttpFetcher implements HttpFetcher {

	private final RestClient client;

	public RestClientHttpFetcher() {
		HttpClient http = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(10))
			.followRedirects(HttpClient.Redirect.NORMAL)
			.build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
		factory.setReadTimeout(Duration.ofSeconds(60));
		this.client = RestClient.builder()
			.requestFactory(factory)
			.defaultHeader("User-Agent", "jobhuntr/0.1 (personal job search tool)")
			.build();
	}

	@Override
	public String get(URI uri) {
		try {
			String body = client.get().uri(uri).retrieve().body(String.class);
			return body == null ? "" : body;
		}
		catch (RestClientResponseException e) {
			throw new FetchException("HTTP " + e.getStatusCode().value(), e);
		}
		catch (RestClientException e) {
			throw new FetchException(e.getMostSpecificCause().getClass().getSimpleName() + ": "
					+ e.getMostSpecificCause().getMessage(), e);
		}
	}

}
