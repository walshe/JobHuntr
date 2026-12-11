package dev.jobhuntr.ingestion.run;

import java.util.List;
import java.util.function.Consumer;

/**
 * Work that runs after a source's documents are stored, within the same run: extraction plugs in
 * here and fills the extracted / new_jobs / failed counts (updates to counts must synchronise on it).
 */
public interface RunStep {

	/** Returns problems to record on the source's run row (empty if none). */
	List<String> afterFetch(String runId, SourceCounts counts, Consumer<String> progress);

}
