package dev.jobhuntr.ingestion.run;

import java.util.List;
import java.util.function.Consumer;

/**
 * Work that runs after a source's documents are stored, within the same run: extraction plugs in
 * here and fills the extracted / new_jobs / failed counts (updates to counts must synchronise on it).
 */
public interface RunStep {

	/**
	 * Starts a problem that is recorded on the source's run row but says nothing about the fetch, which
	 * worked: such a source does not count as failed, and its fetch counts as a success (llm-key-errors).
	 * It must come first in the row's error, so it only applies when it is the only problem.
	 */
	String NOT_A_FETCH_PROBLEM = "extraction stopped:";

	/** Whether a source's recorded error says the fetch failed (not only a skip or a stopped extraction). */
	static boolean fetchFailed(String error) {
		return error != null && !error.startsWith("skipped:") && !error.startsWith(NOT_A_FETCH_PROBLEM);
	}

	/** Returns problems to record on the source's run row (empty if none). */
	List<String> afterFetch(String runId, SourceCounts counts, Consumer<String> progress);

}
