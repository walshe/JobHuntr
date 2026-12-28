package dev.jobhuntr.store;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MatchKeyTest {

	@Test
	void categoryTagGenderMarkersCaseAndPunctuationAreIgnored() {
		String a = MatchKey.of("Example GmbH", "(IT) AI Architect (m/w/d) Machine Learning & Data", "CONTRACT", "one");
		String b = MatchKey.of("example gmbh", "AI Architect (w/m/d) - Machine Learning and Data", "CONTRACT", "two");
		String c = MatchKey.of("Example GmbH.", "(Engineering) AI Architect (f/m/x) Machine-Learning & Data!",
				"CONTRACT", "three");

		assertThat(a).isNotNull().isEqualTo(c);
		// "&" and "and" are different words: no guessing beyond punctuation.
		assertThat(b).isNotEqualTo(a);
		assertThat(MatchKey.title("Software Architekt C#/.NET (m/w/d)"))
			.isEqualTo(MatchKey.title("(IT) Software Architekt C#/.NET (d/f/m)"));
		assertThat(MatchKey.title("Wissenschaftliche/r Mitarbeiter/in (w/m/d)"))
			.isEqualTo(MatchKey.title("Wissenschaftliche r Mitarbeiter in"));
	}

	@Test
	void bracketedTextThatIsPartOfTheTitleIsKept() {
		assertThat(MatchKey.title("Senior Back-End Engineer (.NET/Azure)"))
			.isNotEqualTo(MatchKey.title("Senior Back-End Engineer"));
		assertThat(MatchKey.title("Full Stack Developer (React / Node.js)"))
			.isNotEqualTo(MatchKey.title("Full Stack Developer (Android/iOS)"));
		// Only a leading tag is a category; the same word later in the title stays.
		assertThat(MatchKey.title("Head of (IT)")).isEqualTo("headofit");
	}

	@Test
	void differentCompanyOrEngagementIsADifferentJob() {
		String base = MatchKey.of("Acme", "Java Developer", "CONTRACT", "x");
		assertThat(MatchKey.of("Other Ltd", "Java Developer", "CONTRACT", "x")).isNotEqualTo(base);
		assertThat(MatchKey.of("Acme", "Java Developer", "PERMANENT", "x")).isNotEqualTo(base);
		assertThat(MatchKey.of("Acme", "Java Developer", "CONTRACT", "another description")).isEqualTo(base);
	}

	@Test
	void withoutACompanyTheDescriptionMustMatchToo() {
		String a = MatchKey.of(null, "Research Assistant (m/w/d)", "CONTRACT", "Join  our lab\nin Berlin.");
		String sameText = MatchKey.of("  ", "(IT) Research Assistant", "CONTRACT", "join our lab in berlin.");
		String otherText = MatchKey.of(null, "Research Assistant", "CONTRACT", "Join our lab in Munich.");

		assertThat(a).startsWith("d:").isEqualTo(sameText);
		assertThat(otherText).isNotEqualTo(a);
		// Never the same key as a posting that has a company.
		assertThat(MatchKey.of("Lab", "Research Assistant", "CONTRACT", "Join our lab in Berlin.")).startsWith("c:");
	}

	@Test
	void noUsableTitleNeverMatches() {
		assertThat(MatchKey.of("Acme", "  ", "CONTRACT", "x")).isNull();
		assertThat(MatchKey.of("Acme", "(IT) (m/w/d)", "CONTRACT", "x")).isNull();
		assertThat(MatchKey.of("Acme", null, "CONTRACT", "x")).isNull();
	}

}
