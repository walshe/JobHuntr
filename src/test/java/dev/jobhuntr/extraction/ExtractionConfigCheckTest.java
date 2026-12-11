package dev.jobhuntr.extraction;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ExtractionConfigCheckTest {

	@Test
	void blankKeyIsNotConfigured() {
		assertThat(new ExtractionConfigCheck("").apiKeyConfigured()).isFalse();
		assertThat(new ExtractionConfigCheck("  ").apiKeyConfigured()).isFalse();
		assertThat(new ExtractionConfigCheck(null).apiKeyConfigured()).isFalse();
	}

	@Test
	void realKeyIsConfigured() {
		assertThat(new ExtractionConfigCheck("sk-or-v1-abc").apiKeyConfigured()).isTrue();
	}

}
