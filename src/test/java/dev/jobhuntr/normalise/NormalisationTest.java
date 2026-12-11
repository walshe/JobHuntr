package dev.jobhuntr.normalise;

import java.math.BigDecimal;
import java.util.List;

import dev.jobhuntr.extraction.ExtractedPosting.RateConfidence;
import dev.jobhuntr.extraction.ExtractedPosting.RatePeriod;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Rate, skill and region normalisation (posting-extraction spec). */
class NormalisationTest {

	final NormalisationProperties props = new NormalisationProperties();

	final RateNormaliser rates = new RateNormaliser(props);

	@Test
	void hourlyRate() {
		RateNormaliser.Result r = rates.normalise(90.0, 90.0, "USD", RatePeriod.HOUR, RateConfidence.STATED);
		assertThat(r.usdDayEst()).isEqualByComparingTo("720");
	}

	@Test
	void yearlySalaryUsesMaxAndFx() {
		// £100k–£120k/year: max 120000 / 220 × 1.27
		RateNormaliser.Result r = rates.normalise(100000.0, 120000.0, "GBP", RatePeriod.YEAR, RateConfidence.STATED);
		assertThat(r.usdDayEst()).isEqualByComparingTo("692.73");
	}

	@Test
	void dailyEuroAndMonthlyAndWeekly() {
		assertThat(rates.normalise(600.0, null, "EUR", RatePeriod.DAY, RateConfidence.STATED).usdDayEst())
			.isEqualByComparingTo("648");
		assertThat(rates.normalise(null, 21000.0, "USD", RatePeriod.MONTH, RateConfidence.STATED).usdDayEst())
			.isEqualByComparingTo("1000");
		assertThat(rates.normalise(5000.0, 5000.0, "USD", RatePeriod.WEEK, RateConfidence.STATED).usdDayEst())
			.isEqualByComparingTo("1000");
	}

	@Test
	void noRate() {
		RateNormaliser.Result r = rates.normalise(null, null, null, null, RateConfidence.NONE);
		assertThat(r.usdDayEst()).isNull();
		assertThat(r.warnings()).isEmpty();
	}

	@Test
	void unknownCurrencyGivesNoEstimateAndAWarning() {
		RateNormaliser.Result r = rates.normalise(500.0, 500.0, "XYZ", RatePeriod.DAY, RateConfidence.STATED);
		assertThat(r.usdDayEst()).isNull();
		assertThat(r.warnings()).singleElement().asString().contains("XYZ");
	}

	@Test
	void skillAliasesMapped() throws Exception {
		SkillNormaliser s = new SkillNormaliser(props);
		assertThat(s.normalise(List.of("K8s", "Golang", "Spring-Boot", " Java ", "java", "Postgres")))
			.containsExactly("kubernetes", "go", "spring boot", "java", "postgresql");
	}

	@Test
	void skillsCappedAt12() throws Exception {
		SkillNormaliser s = new SkillNormaliser(props);
		List<String> many = java.util.stream.IntStream.range(0, 20).mapToObj(i -> "skill" + i).toList();
		assertThat(s.normalise(many)).hasSize(12);
	}

	@Test
	void regionsNormalisedAndUnknownDropped() throws Exception {
		Regions r = new Regions(props);
		Regions.Result res = r.normalise(List.of("UK", "eu", "North America", "ie", "Mars"));
		assertThat(res.regions()).containsExactly("GB", "EU", "NORTH_AMERICA", "IE");
		assertThat(res.warnings()).singleElement().asString().contains("Mars");
	}

	@Test
	void regionTokensCoverTheirCountries() throws Exception {
		Regions r = new Regions(props);
		assertThat(r.covers(List.of("EU"), "IE")).isTrue();
		assertThat(r.covers(List.of("EU"), "GB")).isFalse();
		assertThat(r.covers(List.of("EMEA"), "GB")).isTrue();
		assertThat(r.covers(List.of("EEA"), "NO")).isTrue();
		assertThat(r.covers(List.of("AMERICAS"), "BR")).isTrue();
		assertThat(r.covers(List.of("AMERICAS"), "US")).isTrue();
		assertThat(r.covers(List.of("GB"), "GB")).isTrue();
		assertThat(r.tokens()).containsExactlyInAnyOrder("EU", "EEA", "EMEA", "NORTH_AMERICA", "LATAM", "AMERICAS", "APAC");
	}

	@Test
	void bigDecimalScale() {
		assertThat(rates.normalise(1.0, 1.0, "USD", RatePeriod.DAY, RateConfidence.STATED).usdDayEst())
			.isEqualTo(new BigDecimal("1.00"));
	}

}
