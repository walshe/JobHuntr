package dev.jobhuntr.ingestion.run;

import java.util.List;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Scheduled ingestion (default every 6 hours; set jobhuntr.ingestion.cron=- to disable). */
@Component
class IngestionScheduler {

	private final IngestionRunService service;

	IngestionScheduler(IngestionRunService service) {
		this.service = service;
	}

	@Scheduled(cron = "${jobhuntr.ingestion.cron:0 0 */6 * * *}")
	void scheduledRun() {
		service.start(Trigger.SCHEDULED, List.of());
	}

}
