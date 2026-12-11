package dev.jobhuntr.ingestion.run;

public record SourceSummary(String source, int fetched, int unchanged, int extracted, int newJobs, int failed,
		String error) {
}
