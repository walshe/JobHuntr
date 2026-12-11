package dev.jobhuntr.ingestion.run;

/**
 * Work that runs after a source's documents are stored, within the same run: extraction plugs in
 * here (task group 6) and fills the extracted / new_jobs / failed counts.
 */
public interface RunStep {

	void afterFetch(String runId, SourceCounts counts, java.util.function.Consumer<String> progress);

}
