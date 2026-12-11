package dev.jobhuntr.extraction;

import dev.jobhuntr.ingestion.RawDocument;

/** Turns a raw document into posting fields (design D3). */
public interface Extractor {

	/** Recorded on postings and raw documents; a change makes them eligible for re-extraction. */
	String version();

	LlmExtractor.Outcome extract(RawDocument doc);

}
