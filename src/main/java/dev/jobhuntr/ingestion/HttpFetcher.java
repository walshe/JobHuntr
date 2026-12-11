package dev.jobhuntr.ingestion;

import java.net.URI;

/** Minimal HTTP GET, so connectors can be tested against recorded responses. */
public interface HttpFetcher {

	/** Returns the response body; throws {@link FetchException} on network errors or non-2xx status. */
	String get(URI uri);

	class FetchException extends RuntimeException {

		public FetchException(String message, Throwable cause) {
			super(message, cause);
		}

	}

}
