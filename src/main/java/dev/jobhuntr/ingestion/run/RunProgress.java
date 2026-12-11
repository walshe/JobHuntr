package dev.jobhuntr.ingestion.run;

/**
 * A progress event for a waiting refresh_sources call (design D11). {@code done}/{@code total} count
 * steps across the whole run, so a client can show one progress bar.
 */
public record RunProgress(String runId, String source, String message, int done, int total) {
}
