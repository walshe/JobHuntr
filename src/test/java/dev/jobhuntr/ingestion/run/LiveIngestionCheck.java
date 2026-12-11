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
 * {@code ./mvnw test -Dtest=LiveIngestionCheck -Dlive=true [-Dlive.sources=jobserve]}. Extraction runs
 * too when OPENROUTER_API_KEY is set (it costs money: about $0.8 per 1000 documents). Prints counts and
 * a sample of postings.
 */
@EnabledIfSystemProperty(named = "live", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TestcontainersConfiguration.class)
class LiveIngestionCheck {

	@Autowired
	IngestionRunService service;

	@Autowired
	org.springframework.jdbc.core.simple.JdbcClient jdbc;

	@Test
	void runAllSources() throws Exception {
		String only = System.getProperty("live.sources", "");
		List<String> sources = only.isBlank() ? List.of() : List.of(only.split(","));
		RunSummary s = service.start(Trigger.MANUAL, sources).completion().get(30, TimeUnit.MINUTES);
		System.out.println("LIVE " + s.runId() + " " + s.status());
		s.perSource().forEach(r -> System.out.println("LIVE   " + r));
		jdbc.sql("""
				select title, engagement, work_mode, remote_scope, allowed_regions, rate_text, usd_day_est, skills,
				       extraction_warnings, embedding is not null from job_posting order by first_seen_at desc limit 12""")
			.query((rs, i) -> String.join(" | ", rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
					rs.getString(5), String.valueOf(rs.getString(6)), String.valueOf(rs.getBigDecimal(7)),
					rs.getString(8), rs.getString(9), "emb=" + rs.getBoolean(10)))
			.list()
			.forEach(r -> System.out.println("LIVE   > " + r));
		jdbc.sql("select extraction_state, count(*) from raw_document group by 1")
			.query((rs, i) -> rs.getString(1) + "=" + rs.getInt(2))
			.list()
			.forEach(r -> System.out.println("LIVE   state " + r));
	}

}
