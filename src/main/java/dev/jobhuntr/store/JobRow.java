package dev.jobhuntr.store;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * One search result: the compact posting fields search_jobs shows (no description).
 *
 * @param distance cosine distance to the query (0 = same meaning), or null without a query
 * @param listings the job's postings: 1 plus its copies (duplicate-postings change)
 */
public record JobRow(String id, String title, String company, String engagement, String rateText,
		BigDecimal usdDayEst, String rateConfidence, String workMode, String remoteScope, List<String> allowedRegions,
		String tzOverlap, List<String> skills, String summary, Instant firstSeenAt, String status, Double distance,
		int listings) {

}
