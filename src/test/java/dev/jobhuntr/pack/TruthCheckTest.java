package dev.jobhuntr.pack;

import java.util.List;

import dev.jobhuntr.normalise.NormalisationProperties;
import dev.jobhuntr.normalise.SkillNormaliser;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TruthCheckTest {

	static final String MATERIAL = """
			# Alex Example
			Software engineer. Payments systems in Java and Go on Kubernetes, PostgreSQL, Kafka.
			Built REST APIs with Spring Boot for Example Payments Ltd.
			""";

	final TruthCheck check = new TruthCheck(new SkillNormaliser(new NormalisationProperties()));

	TruthCheckTest() throws Exception {
	}

	@Test
	void jobSkillMissingFromMaterialIsCaught() {
		assertThat(check.unsupported("Hi, I am experienced in Rust and Java.", List.of("rust", "java"), MATERIAL))
			.containsExactly("Rust");
	}

	@Test
	void aliasesCountBothWays() {
		// Written as aliases in the note, as canonical names (or other aliases) in the material.
		assertThat(check.unsupported("I run Golang services on k8s with Postgres.", List.of(), MATERIAL)).isEmpty();
	}

	@Test
	void tableSkillNotInTheJobIsStillCaught() {
		assertThat(check.unsupported("I also know Terraform.", List.of(), MATERIAL)).containsExactly("Terraform");
	}

	@Test
	void everydayWordsAreNotSkills() {
		String note = "I would love to go through it. Happy to rest my case: spring is near. Go ahead!";
		assertThat(check.unsupported(note, List.of("go"), "no skills here")).isEmpty();
	}

	@Test
	void technicalSpellingOfAnEverydayWordIsASkill() {
		assertThat(check.unsupported("I built services in Go and REST APIs.", List.of(), "Java only"))
			.containsExactly("Go", "REST");
	}

	@Test
	void wordsInsideLongerSkillsDoNotCount() {
		// "java" is not in "JavaScript", "c" is not in "C++".
		assertThat(check.unsupported("I write JavaScript and C++.", List.of("java", "c"), "javascript, c++")).isEmpty();
	}

	@Test
	void eachSkillIsReportedOnceAsWritten() {
		assertThat(check.unsupported("Rust, rust and RUST.", List.of("Rust"), MATERIAL)).containsExactly("Rust");
	}

	@Test
	void noMaterialMeansEveryMentionedSkillIsUnsupported() {
		assertThat(check.unsupported("Java and Kafka.", List.of("java"), null)).containsExactly("Java", "Kafka");
	}

	@Test
	void roleLimits() {
		assertThat(TruthCheck.roleProblems("Platform Engineer", 17)).isEmpty();
		assertThat(TruthCheck.roleProblems("Platform Engineers", 17)).singleElement()
			.asString()
			.contains("18 characters", "at most 17");
		assertThat(TruthCheck.roleProblems("Engineer | Go", 40)).singleElement().asString().contains("|");
		assertThat(TruthCheck.roleProblems("Engineer\nLead", 40)).singleElement().asString().contains("one line");
		assertThat(TruthCheck.roleProblems(" ", 40)).containsExactly("the role is missing");
		assertThat(TruthCheck.roleProblems("x".repeat(61), 100)).singleElement().asString().contains("at most 60");
	}

	@Test
	void noteLimits() {
		assertThat(TruthCheck.noteProblems("word ".repeat(120))).isEmpty();
		assertThat(TruthCheck.noteProblems("word ".repeat(121))).singleElement().asString().contains("121 words");
		assertThat(TruthCheck.noteProblems(null)).containsExactly("the cover note is missing");
	}

	@Test
	void roleIsCheckedForSkillsToo() {
		assertThat(check.check("Rust Engineer", "Hi, I build payments systems in Java.", 20, List.of("rust"), MATERIAL))
			.singleElement()
			.asString()
			.contains("Rust");
	}

}
