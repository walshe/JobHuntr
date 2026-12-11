package dev.jobhuntr.ingestion.run;

/** Per-source counts of one run (source-ingestion spec); mutable while the run executes. */
public final class SourceCounts {

	public final String source;

	public int fetched;

	public int unchanged;

	public int extracted;

	public int newJobs;

	public int failed;

	public String error;

	public SourceCounts(String source) {
		this.source = source;
	}

	public SourceSummary snapshot() {
		return new SourceSummary(source, fetched, unchanged, extracted, newJobs, failed, error);
	}

}
