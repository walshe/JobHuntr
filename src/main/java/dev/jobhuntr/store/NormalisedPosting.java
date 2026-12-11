package dev.jobhuntr.store;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** A posting ready to store: extracted, then normalised (rates, skills, regions). */
public record NormalisedPosting(String title, String company, String engagement, String workMode, String rateText,
		BigDecimal rateMin, BigDecimal rateMax, String currency, String ratePeriod, BigDecimal usdDayEst,
		String rateConfidence, String remoteScope, List<String> allowedRegions, String tzOverlap,
		List<String> skills, String summary, String description, Instant postedAt, List<String> warnings) {

	/** What gets embedded (design D5): title, company, summary and skills. */
	public String embeddingText() {
		return String.join("\n", title, company == null ? "" : company, summary == null ? "" : summary,
				String.join(", ", skills));
	}

}
