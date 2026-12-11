package dev.jobhuntr.extraction;

import java.util.List;

import dev.jobhuntr.ingestion.SourceRegistry;
import dev.jobhuntr.ingestion.run.IngestionRunService;
import dev.jobhuntr.ingestion.run.Trigger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Re-extraction after a prompt or model change (task 6.7): start the app with
 * {@code JOBHUNTR_REEXTRACT=true} to requeue every document with an outdated extractor version and
 * start a run that extracts them. Postings keep their id, status, history and first_seen_at.
 */
@Component
@ConditionalOnBooleanProperty("jobhuntr.extraction.reextract-outdated")
class ReextractOnStartup {

	private static final Logger log = LoggerFactory.getLogger(ReextractOnStartup.class);

	private final ExtractionService extraction;

	private final IngestionRunService runs;

	private final SourceRegistry sources;

	private final ExtractionConfigCheck config;

	ReextractOnStartup(ExtractionService extraction, IngestionRunService runs, SourceRegistry sources,
			ExtractionConfigCheck config) {
		this.extraction = extraction;
		this.runs = runs;
		this.sources = sources;
		this.config = config;
	}

	@EventListener(ApplicationReadyEvent.class)
	void requeueAndRun() {
		if (!config.apiKeyConfigured()) {
			log.warn("Re-extraction requested but OPENROUTER_API_KEY is not set: nothing requeued");
			return;
		}
		// Only enabled sources: a run processes those, so nothing is left queued with no run to extract it.
		int n = extraction.requeueOutdated(sources.ids());
		log.info("Re-extraction: {} document(s) with an outdated extractor version queued (sources {})", n,
				sources.ids());
		if (n > 0) {
			log.info("Re-extraction: started {}", runs.start(Trigger.MANUAL, List.of()).runId());
		}
	}

}
