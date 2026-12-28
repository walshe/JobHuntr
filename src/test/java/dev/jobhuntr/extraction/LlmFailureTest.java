package dev.jobhuntr.extraction;

import java.util.Optional;

import com.openai.core.http.Headers;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.UnauthorizedException;
import com.openai.errors.UnexpectedStatusCodeException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LlmFailureTest {

	static RuntimeException status(int code) {
		return UnexpectedStatusCodeException.builder()
			.statusCode(code)
			.headers(Headers.builder().build())
			.error(Optional.empty())
			.build();
	}

	@Test
	void expiredKeyIsASettingsErrorWithTheFix() {
		RuntimeException e = UnauthorizedException.builder().headers(Headers.builder().build()).error(Optional.empty()).build();

		LlmFailure f = LlmFailure.of(e);

		assertThat(f.settings()).isTrue();
		assertThat(f.status()).isEqualTo(401);
		assertThat(f.message()).startsWith("OpenRouter rejected the API key")
			.contains("OPENROUTER_API_KEY", "restart")
			.doesNotContainIgnoringCase("temporary");
	}

	@Test
	void noCreditsIsASettingsErrorWithItsFix() {
		LlmFailure f = LlmFailure.of(status(402));
		assertThat(f.settings()).isTrue();
		assertThat(f.message()).contains("no credits", "openrouter.ai");
	}

	@Test
	void rateLimitsServerAndNetworkErrorsAreTemporary() {
		// 403 and 404 come back for one request (moderation, no provider for it), so one document must
		// not stop every run.
		for (int code : new int[] { 400, 403, 404, 408, 422, 429, 500, 502, 503 }) {
			LlmFailure f = LlmFailure.of(status(code));
			assertThat(f.settings()).as("%d", code).isFalse();
			assertThat(f.message()).startsWith("LLM call failed: ");
		}
		LlmFailure io = LlmFailure.of(new OpenAIIoException("connection reset", null));
		assertThat(io.settings()).isFalse();
		assertThat(io.status()).isZero();
		assertThat(LlmFailure.of(new IllegalStateException("boom")).settings()).isFalse();
	}

	@Test
	void aWrappedStatusIsStillFound() {
		LlmFailure f = LlmFailure.of(new IllegalStateException("call failed", status(401)));
		assertThat(f.settings()).isTrue();
		assertThat(f.status()).isEqualTo(401);
	}

}
