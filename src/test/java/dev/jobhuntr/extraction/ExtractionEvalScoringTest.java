package dev.jobhuntr.extraction;

import java.util.List;

import dev.jobhuntr.domain.Engagement;
import dev.jobhuntr.domain.WorkMode;
import dev.jobhuntr.extraction.ExtractedPosting.RateConfidence;
import dev.jobhuntr.extraction.ExtractedPosting.RatePeriod;
import dev.jobhuntr.extraction.ExtractedPosting.RemoteScope;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** Checks the eval's scoring and pass marks without any LLM calls, so it runs in the normal build. */
class ExtractionEvalScoringTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final JsonNode LABEL = JSON.readTree("""
			{"is_job": true, "engagement": ["CONTRACT", "FREELANCE"], "work_mode": ["REMOTE"],
			 "remote_scope": ["REGION_RESTRICTED"], "regions_any": ["GB"],
			 "rate": {"currency": "GBP", "period": ["DAY"], "max": 600}}""");

	@Test
	void matchingPostingScoresEveryFieldAndAcceptsAlternativesAndUkAsGb() {
		ExtractionEvalTest.Score sc = new ExtractionEvalTest.Score();
		List<String> misses = sc.score("a.json", LABEL, ok(posting(Engagement.FREELANCE, List.of("uk"), 600.0)));
		assertThat(misses).isEmpty();
		assertThat(sc.fields).containsOnlyKeys(ExtractionEvalTest.FIELDS);
		assertThat(sc.belowPassMarks(1)).isEmpty();
	}

	@Test
	void wrongValuesAreReportedAsMissesAndFailTheirPassMark() {
		ExtractionEvalTest.Score sc = new ExtractionEvalTest.Score();
		List<String> misses = sc.score("a.json", LABEL, ok(posting(Engagement.PERMANENT, List.of("US"), 650.0)));
		assertThat(misses).hasSize(3);
		assertThat(sc.belowPassMarks(1)).hasSize(3)
			.anyMatch(m -> m.startsWith("engagement 0/1"))
			.anyMatch(m -> m.startsWith("regions 0/1"))
			.anyMatch(m -> m.startsWith("rate 0/1"));
	}

	@Test
	void passMarksAllowAFewMissesButNotMore() {
		ExtractionEvalTest.Score sc = new ExtractionEvalTest.Score();
		for (int i = 0; i < 29; i++) {
			sc.score("ok" + i, LABEL, ok(posting(Engagement.CONTRACT, List.of("GB"), 600.0)));
		}
		sc.score("miss", LABEL, ok(posting(Engagement.PERMANENT, List.of("GB"), 600.0)));
		assertThat(sc.belowPassMarks(30)).as("29/30 engagement is above 90%").isEmpty();

		for (int i = 0; i < 3; i++) {
			sc.score("miss" + i, LABEL, ok(posting(Engagement.PERMANENT, List.of("GB"), 600.0)));
		}
		assertThat(sc.belowPassMarks(33)).containsExactly("engagement 29/33 < 90%");
	}

	@Test
	void parseFailuresAboveFivePercentFail() {
		ExtractionEvalTest.Score sc = new ExtractionEvalTest.Score();
		for (int i = 0; i < 30; i++) {
			sc.score("ok" + i, LABEL, ok(posting(Engagement.CONTRACT, List.of("GB"), 600.0)));
		}
		LlmExtractor.Outcome failed = new LlmExtractor.Outcome(null, 2, "empty content", 0, 0, 0);
		sc.score("f1", LABEL, failed);
		assertThat(sc.belowPassMarks(31)).as("1/31 is under 5%").isEmpty();
		sc.score("f2", LABEL, failed);
		assertThat(sc.belowPassMarks(32)).containsExactly("parse failures 2/32 > 5%");
	}

	@Test
	void costColumnUsesTokensActuallyUsedAtListPrice() {
		ExtractionEvalTest.Score sc = new ExtractionEvalTest.Score();
		LlmExtractor.Outcome o = ok(posting(Engagement.CONTRACT, List.of("GB"), 600.0)); // 100 in, 50 out
		sc.score("a.json", LABEL, o);
		// (100 x $1/M + 50 x $2/M) per doc = $0.0002, so $0.20 per 1000 docs
		assertThat(sc.row("m", true, List.of(o), new double[] { 1e-6, 2e-6 })).contains("| 0.20 |");
		assertThat(sc.row("m", true, List.of(o), null)).contains("| ? |");
	}

	@Test
	void callsThatFailedBeforeUsingTokensDontMakeAModelLookCheaper() {
		ExtractionEvalTest.Score sc = new ExtractionEvalTest.Score();
		LlmExtractor.Outcome o = ok(posting(Engagement.CONTRACT, List.of("GB"), 600.0));
		LlmExtractor.Outcome rateLimited = new LlmExtractor.Outcome(null, 1, "429", 0, 0, 10, true);
		double[] price = { 1e-6, 2e-6 };
		assertThat(sc.row("m", true, List.of(o, rateLimited, rateLimited), price)).contains("| 100 | 50 | 0.20 |");
		assertThat(sc.row("m", false, List.of(rateLimited), price)).contains("| ? |");
	}

	private static LlmExtractor.Outcome ok(ExtractedPosting p) {
		return new LlmExtractor.Outcome(p, 1, null, 100, 50, 1000);
	}

	private static ExtractedPosting posting(Engagement engagement, List<String> regions, Double rate) {
		return new ExtractedPosting(true, "Engineer", "Acme", engagement, WorkMode.REMOTE, "£" + rate + "/day", rate,
				rate, "GBP", RatePeriod.DAY, RateConfidence.STATED, RemoteScope.REGION_RESTRICTED, regions, null,
				List.of("java"), "A role.", List.of());
	}

}
