package dev.jobhuntr.extraction;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.jobhuntr.extraction.ExtractedPosting.RemoteScope;
import dev.jobhuntr.ingestion.RawDocument;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;

/**
 * Spec "Remote scope classification": a location the job board states for the posting restricts
 * allowed regions. The prompt asks for this, but the model doesn't always follow it (the eval's
 * GitLab item came out WORLDWIDE in one run of two), so for We Work Remotely, whose {@code <country>}
 * field is the posting's location, it is enforced here (design D1).
 */
final class BoardLocation {

	private static final int REGIONAL_INDICATOR_A = 0x1F1E6;

	private BoardLocation() {
	}

	static ExtractedPosting apply(RawDocument doc, ExtractedPosting p) {
		if (p == null || !"weworkremotely".equals(doc.source())
				|| (p.remoteScope() != RemoteScope.WORLDWIDE && p.remoteScope() != RemoteScope.UNCLEAR)) {
			return p;
		}
		List<String> countries = wwrCountries(doc.body());
		if (countries.isEmpty()) {
			return p;
		}
		List<String> warnings = new ArrayList<>(p.warnings() == null ? List.of() : p.warnings());
		warnings.add("remoteScope " + p.remoteScope() + " overridden by the board's country field " + countries);
		return new ExtractedPosting(p.isJobPosting(), p.title(), p.company(), p.engagement(), p.workMode(),
				p.rateText(), p.rateMin(), p.rateMax(), p.currency(), p.ratePeriod(), p.rateConfidence(),
				RemoteScope.REGION_RESTRICTED, countries, p.tzOverlap(), p.skills(), p.summary(), warnings);
	}

	/** ISO codes from an item's {@code <country>}, e.g. "🇨🇦 Canada, and 🇬🇧 United Kingdom" -> [CA, GB]. */
	static List<String> wwrCountries(String itemXml) {
		Element item = Jsoup.parse(itemXml == null ? "" : itemXml, "", Parser.xmlParser()).selectFirst("item");
		Element country = item == null ? null : item.children().stream()
			.filter(e -> e.tagName().equalsIgnoreCase("country"))
			.findFirst()
			.orElse(null);
		if (country == null || country.text().isBlank()) {
			return List.of();
		}
		String text = country.text();
		Set<String> codes = new LinkedHashSet<>();
		int[] cps = text.codePoints().toArray();
		for (int i = 0; i + 1 < cps.length; i++) {
			if (isIndicator(cps[i]) && isIndicator(cps[i + 1])) {
				codes.add("" + (char) ('A' + cps[i] - REGIONAL_INDICATOR_A) + (char) ('A' + cps[i + 1] - REGIONAL_INDICATOR_A));
				i++;
			}
		}
		if (codes.isEmpty()) {
			// No flags: match plain English names ("Canada, Poland and Germany").
			for (String part : text.split(",|\\band\\b")) {
				String name = part.trim();
				for (String cc : Locale.getISOCountries()) {
					if (!name.isEmpty() && Locale.of("", cc).getDisplayCountry(Locale.ENGLISH).equalsIgnoreCase(name)) {
						codes.add(cc);
					}
				}
			}
		}
		Set<String> valid = Set.of(Locale.getISOCountries());
		codes.retainAll(valid);
		return List.copyOf(codes);
	}

	private static boolean isIndicator(int cp) {
		return cp >= REGIONAL_INDICATOR_A && cp <= REGIONAL_INDICATOR_A + 25;
	}

}
