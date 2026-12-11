package dev.jobhuntr.ingestion;

import java.util.List;

/**
 * The result of {@link SourceConnector#discover}: the listings found, plus problems that did not stop
 * the whole source (e.g. one RSS feed of several failing). {@code skipped} explains a deliberate
 * no-op (e.g. a rate-limit interval), which is not a failure.
 */
public record Discovery(List<ListingRef> refs, List<String> errors, String skipped) {

	public static Discovery of(List<ListingRef> refs) {
		return new Discovery(List.copyOf(refs), List.of(), null);
	}

	public static Discovery of(List<ListingRef> refs, List<String> errors) {
		return new Discovery(List.copyOf(refs), List.copyOf(errors), null);
	}

	public static Discovery skipped(String reason) {
		return new Discovery(List.of(), List.of(), reason);
	}

}
