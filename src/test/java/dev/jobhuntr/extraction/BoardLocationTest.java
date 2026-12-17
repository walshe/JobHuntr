package dev.jobhuntr.extraction;

import java.time.Instant;
import java.util.List;

import dev.jobhuntr.domain.Engagement;
import dev.jobhuntr.domain.WorkMode;
import dev.jobhuntr.extraction.ExtractedPosting.RemoteScope;
import dev.jobhuntr.ingestion.RawDocument;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** "Remote scope classification": the board's country field restricts allowed regions. */
class BoardLocationTest {

	static RawDocument wwr(String country) {
		return RawDocument.of("weworkremotely", "x", "https://example.test", Instant.now(), "application/rss+xml",
				"<item><title>Backend Engineer</title><region>Anywhere in the World</region>"
						+ (country == null ? "" : "<country>" + country + "</country>")
						+ "<description>Remote role</description></item>");
	}

	static ExtractedPosting posting(RemoteScope scope, List<String> regions) {
		return new ExtractedPosting(true, "Backend Engineer", "GitLab", Engagement.PERMANENT, WorkMode.REMOTE, null,
				null, null, null, null, ExtractedPosting.RateConfidence.NONE, scope, regions, null, List.of("go"),
				"Backend role", List.of());
	}

	@Test
	void flagsGiveTheCountryCodes() {
		assertThat(BoardLocation.wwrCountries(wwr(
				"🇨🇦 Canada, 🇵🇱 Poland, and 🇬🇧 United Kingdom of Great Britain and Northern Ireland").body()))
			.containsExactly("CA", "PL", "GB");
	}

	@Test
	void plainNamesAreMatchedWhenThereAreNoFlags() {
		assertThat(BoardLocation.wwrCountries(wwr("Canada and Germany").body())).containsExactly("CA", "DE");
	}

	@Test
	void worldwideIsOverriddenByTheCountryField() {
		ExtractedPosting p = BoardLocation.apply(wwr("🇬🇧 United Kingdom of Great Britain and Northern Ireland"),
				posting(RemoteScope.WORLDWIDE, List.of()));
		assertThat(p.remoteScope()).isEqualTo(RemoteScope.REGION_RESTRICTED);
		assertThat(p.allowedRegions()).containsExactly("GB");
		assertThat(p.warnings()).singleElement().asString().contains("country field");
	}

	@Test
	void restrictedAnswersAndOtherSourcesAreLeftAlone() {
		ExtractedPosting restricted = posting(RemoteScope.REGION_RESTRICTED, List.of("US", "CA"));
		assertThat(BoardLocation.apply(wwr("🇨🇦 Canada"), restricted)).isSameAs(restricted);
		ExtractedPosting worldwide = posting(RemoteScope.WORLDWIDE, List.of());
		assertThat(BoardLocation.apply(wwr(null), worldwide)).isSameAs(worldwide);
		RawDocument jobicy = RawDocument.of("jobicy", "x", "u", Instant.now(), "application/rss+xml",
				"<item><country>🇨🇦 Canada</country></item>");
		assertThat(BoardLocation.apply(jobicy, worldwide)).isSameAs(worldwide);
	}

}
