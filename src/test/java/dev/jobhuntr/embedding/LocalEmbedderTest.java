package dev.jobhuntr.embedding;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LocalEmbedderTest {

	static final LocalEmbedder embedder = new LocalEmbedder(System.getProperty("user.home") + "/.cache/jobhuntr");

	@AfterAll
	static void close() throws Exception {
		embedder.destroy();
	}

	@Test
	void similarPostingsAreCloserThanUnrelatedOnes() {
		float[] java = embedder.embed("Senior Java contractor, remote EU, Kafka and Spring Boot");
		float[] jvm = embedder.embed("Remote contract backend engineer: Java, Spring, event streaming");
		float[] chef = embedder.embed("Head chef wanted for a busy seafood restaurant in Galway");
		assertThat(java).hasSize(LocalEmbedder.DIMENSIONS);
		assertThat(dot(java, java)).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-4));
		assertThat(dot(java, jvm)).isGreaterThan(dot(java, chef) + 0.2);
	}

	@Test
	void pgVectorFormat() {
		assertThat(LocalEmbedder.toPgVector(new float[] { 0.5f, -1f })).isEqualTo("[0.5,-1.0]");
	}

	static double dot(float[] a, float[] b) {
		double s = 0;
		for (int i = 0; i < a.length; i++) {
			s += a[i] * b[i];
		}
		return s;
	}

}
