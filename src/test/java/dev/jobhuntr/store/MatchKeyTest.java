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
		// Only source categories: seniority in brackets is part of the title.
		assertThat(MatchKey.title("(Senior) Data Engineer")).isNotEqualTo(MatchKey.title("Data Engineer"));
		assertThat(MatchKey.title("(Lead) Data Engineer")).isNotEqualTo(MatchKey.title("Data Engineer"));
	}

	@Test
	void onlyRealGenderMarkersAreRemoved() {
		for (String marker : new String[] { "(m/w/d)", "(w/m/d)", "(d/m/w)", "(m/f/d)", "(f/m/d)", "(f/m/x)",
				"(d/f/m)", "(h/f)", "(m/f)", "(m/w/x/d)", "( M / W / D )", "[m/w/d]", "(m/v/x)", "(m/v)", "(h/m)",
				"(m/w/div)", "(gn)", "(all genders)", "[divers]" }) {
			assertThat(MatchKey.title("Test Engineer " + marker)).as(marker).isEqualTo("testengineer");
		}
		for (String abbreviation : new String[] { "(H/W)", "(S/W)", "(F/D)", "(D/X)", "(M/M)", "(W/F/H)" }) {
			assertThat(MatchKey.title("Test Engineer " + abbreviation)).as(abbreviation).isNotEqualTo("testengineer");
		}
	}

	@Test
	void accentsWrittenEitherWayAgree() {
		String composed = "M\u00fcller GmbH";
		String decomposed = "Mu\u0308ller GmbH";
		assertThat(MatchKey.of(decomposed, "Entwickler", "CONTRACT", "x"))
			.isEqualTo(MatchKey.of(composed, "Entwickler", "CONTRACT", "y"));
		assertThat(MatchKey.of(null, "Entwickler", "CONTRACT", "Gr\u00fc\u00dfe aus K\u00f6ln."))
			.isEqualTo(MatchKey.of(null, "Entwickler", "CONTRACT", "Gru\u0308\u00dfe\u00a0aus Ko\u0308ln"));
	}

	@Test
	void descriptionPunctuationAndSpacesDoNotMatter() {
		String a = MatchKey.of(null, "Analyst", "CONTRACT", "We\u2019re hiring \u2013 apply now.");
		assertThat(MatchKey.of(null, "Analyst", "CONTRACT", "we're hiring - apply\u00a0now")).isEqualTo(a);
		// Words stay apart in the description.
		assertThat(MatchKey.of(null, "Analyst", "CONTRACT", "were hiring apply now")).isNotEqualTo(a);
	}

	@Test
	void symbolsThatNameTechnologiesKeepJobsApart() {
		String cSharp = MatchKey.of("Acme", "C# Developer", "CONTRACT", "x");
		String cPlusPlus = MatchKey.of("Acme", "C++ Developer", "CONTRACT", "x");
		String c = MatchKey.of("Acme", "C Developer", "CONTRACT", "x");
		assertThat(cSharp).isNotEqualTo(cPlusPlus).isNotEqualTo(c);
		assertThat(cPlusPlus).isNotEqualTo(c);
		assertThat(MatchKey.of("Acme", "(IT) C# Developer (m/w/d)", "CONTRACT", "y")).isEqualTo(cSharp);
	}

	@Test
	void placeholderCompaniesCountAsNoCompany() {
		for (String placeholder : new String[] { "unknown", "N/A", "Confidential", "Confidential Healthcare AI Startup",
				"Stealth", "stealth name", "Undisclosed", "Undisclosed Client", "Unknown Company", "Private Client",
				"Our Client", "Our Client - Fintech", "Not Specified", "Not Provided", "Unnamed", "Hidden", "Various",
				"Multiple Clients", "A Leading Bank", "Recruitment Agency", "Company" }) {
			String a = MatchKey.of(placeholder, "Java Developer", "CONTRACT", "Client one: payments.");
			String b = MatchKey.of(placeholder, "Java Developer", "CONTRACT", "Client two: trading.");
			assertThat(a).as(placeholder).startsWith("d:").isNotEqualTo(b);
		}
		// Agencies count as companies (design D2: same agency, title and engagement is one job).
		assertThat(MatchKey.of("Acme Recruitment Ltd", "Java Developer", "CONTRACT", "x")).startsWith("c:");
		assertThat(MatchKey.of("Hidden Road", "Java Developer", "CONTRACT", "x")).startsWith("c:");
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
	void noCompanyAndNoDescriptionNeverMatches() {
		assertThat(MatchKey.of(null, "Software Engineer", "CONTRACT", null)).isNull();
		assertThat(MatchKey.of("", "Software Engineer", "CONTRACT", "  \n ")).isNull();
		assertThat(MatchKey.of("Confidential", "Software Engineer", "CONTRACT", "")).isNull();
	}

	@Test
	void noUsableTitleNeverMatches() {
		assertThat(MatchKey.of("Acme", "  ", "CONTRACT", "x")).isNull();
		assertThat(MatchKey.of("Acme", "(IT) (m/w/d)", "CONTRACT", "x")).isNull();
		assertThat(MatchKey.of("Acme", null, "CONTRACT", "x")).isNull();
	}

}
