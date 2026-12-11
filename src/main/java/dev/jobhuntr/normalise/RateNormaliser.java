package dev.jobhuntr.normalise;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.jobhuntr.extraction.ExtractedPosting.RateConfidence;
import dev.jobhuntr.extraction.ExtractedPosting.RatePeriod;
import org.springframework.stereotype.Component;

/**
 * USD/day estimate (posting-extraction spec, design D7): hour × 8, week ÷ 5, month ÷ 21, year ÷ 220,
 * converted with a static FX table, from rate_max when present else rate_min. Null when there is no
 * usable rate.
 */
@Component
public class RateNormaliser {

	public record Result(BigDecimal usdDayEst, List<String> warnings) {
	}

	private final Map<String, Double> usdPer;

	public RateNormaliser(NormalisationProperties props) {
		this.usdPer = props.getUsdPer();
	}

	public Result normalise(Double rateMin, Double rateMax, String currency, RatePeriod period,
			RateConfidence confidence) {
		Double amount = rateMax != null ? rateMax : rateMin;
		if (confidence == null || confidence == RateConfidence.NONE || amount == null || period == null
				|| currency == null) {
			return new Result(null, List.of());
		}
		Double fx = usdPer.get(currency.toUpperCase(Locale.ROOT));
		if (fx == null) {
			return new Result(null, List.of("no FX rate configured for " + currency + "; usd_day_est not computed"));
		}
		double perDay = switch (period) {
			case HOUR -> amount * 8;
			case DAY -> amount;
			case WEEK -> amount / 5;
			case MONTH -> amount / 21;
			case YEAR -> amount / 220;
		};
		return new Result(BigDecimal.valueOf(perDay * fx).setScale(2, RoundingMode.HALF_UP), List.of());
	}

}
