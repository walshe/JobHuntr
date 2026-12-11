package dev.jobhuntr.ingestion.run;

import java.util.List;
import java.util.concurrent.TimeUnit;

import dev.jobhuntr.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * Opt-in live run against the real sources into a throwaway database:
 * {@code ./mvnw test -Dtest=LiveIngestionCheck -Dlive=true}. Prints counts only.
 */
@EnabledIfSystemProperty(named = "live", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TestcontainersConfiguration.class)
class LiveIngestionCheck {

	@Autowired
	IngestionRunService service;

	@Test
	void runAllSources() throws Exception {
		RunSummary s = service.start(Trigger.MANUAL, List.of()).completion().get(10, TimeUnit.MINUTES);
		System.out.println("LIVE " + s.runId() + " " + s.status());
		s.perSource().forEach(r -> System.out.println("LIVE   " + r));
	}

}
