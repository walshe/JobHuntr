package dev.jobhuntr.pack;

import java.util.List;

import dev.jobhuntr.embedding.LocalEmbedder;
import dev.jobhuntr.profile.CvVariant;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** application-pack spec, "CV variants and choice", with the real local embedder. */
class VariantChooserTest {

	static final LocalEmbedder embedder = new LocalEmbedder(System.getProperty("user.home") + "/.cache/jobhuntr");

	static final VariantChooser chooser = new VariantChooser(embedder::embed);

	static final CvVariant AI = new CvVariant("ai", "ai.docx", "AI Engineer  |  Machine Learning, Python",
			"AI and ML engineering roles");

	static final CvVariant AGENTIC = new CvVariant("agentic", "agentic.docx",
			"Agentic Engineer  |  LLM Agents, Java", "building LLM agents and agentic systems");

	static final CvVariant BACKEND = new CvVariant("backend", "backend.docx",
			"Software Engineer  |  Payments Systems, Go, Postgres", "Backend and platform engineering roles");

	@Test
	void agenticRolePicksTheAgenticCv() {
		float[] posting = embedder.embed("Agentic Systems Engineer: build multi-agent workflows with MCP");

		VariantChooser.Choice c = chooser.choose(List.of(AI, AGENTIC), posting, null);

		assertThat(c.variant().name()).isEqualTo("agentic");
		assertThat(c.requested()).isFalse();
		assertThat(c.scores()).containsOnlyKeys("ai", "agentic");
		assertThat(c.scores().get("agentic")).isGreaterThan(c.scores().get("ai"));
	}

	@Test
	void backendRolePicksTheBackendCv() {
		float[] posting = embedder.embed("Senior Backend Engineer: Go microservices and Postgres for a payments platform");

		assertThat(chooser.choose(List.of(AI, AGENTIC, BACKEND), posting, null).variant().name()).isEqualTo("backend");
	}

	@Test
	void requestedVariantWinsRegardlessOfScores() {
		float[] posting = embedder.embed("Agentic Systems Engineer: build multi-agent workflows with MCP");

		VariantChooser.Choice c = chooser.choose(List.of(AI, AGENTIC), posting, " AI ");

		assertThat(c.variant()).isEqualTo(AI);
		assertThat(c.requested()).isTrue();
		assertThat(c.scores()).containsOnlyKeys("ai", "agentic");
	}

	@Test
	void unknownRequestedVariantListsTheUsableOnes() {
		assertThatThrownBy(() -> chooser.choose(List.of(AI, AGENTIC), null, "data"))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("'data'")
			.hasMessageContaining("ai, agentic");
	}

	@Test
	void oneVariantIsAlwaysChosen() {
		float[] posting = embedder.embed("Agentic Systems Engineer: build multi-agent workflows with MCP");

		assertThat(chooser.choose(List.of(BACKEND), posting, null).variant()).isEqualTo(BACKEND);
	}

	@Test
	void postingWithoutEmbeddingTakesTheFirstWithoutScores() {
		VariantChooser.Choice c = chooser.choose(List.of(AI, AGENTIC), null, null);

		assertThat(c.variant()).isEqualTo(AI);
		assertThat(c.scores()).isEmpty();
		assertThat(c.warning()).contains("no embedding");
	}

	@Test
	void failingEmbedderStillHonoursARequestAndOtherwiseTakesTheFirst() {
		VariantChooser broken = new VariantChooser(texts -> {
			throw new IllegalStateException("model missing");
		});
		float[] posting = new float[] { 1f, 0f };

		VariantChooser.Choice requested = broken.choose(List.of(AI, AGENTIC), posting, "agentic");
		assertThat(requested.variant()).isEqualTo(AGENTIC);
		assertThat(requested.scores()).isEmpty();

		VariantChooser.Choice chosen = broken.choose(List.of(AI, AGENTIC), posting, null);
		assertThat(chosen.variant()).isEqualTo(AI);
		assertThat(chosen.warning()).contains("could not be compared").contains("first one was used");
	}

	@Test
	void repeatedNameKeepsTheFirst() {
		CvVariant again = new CvVariant("AI", "other.docx", "Other", "other");
		float[] posting = embedder.embed("Machine learning engineer");

		VariantChooser.Choice c = chooser.choose(List.of(AI, again), posting, null);

		assertThat(c.variant()).isEqualTo(AI);
		assertThat(c.scores()).containsOnlyKeys("ai");
	}

}
