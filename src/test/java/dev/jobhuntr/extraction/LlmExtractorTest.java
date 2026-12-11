package dev.jobhuntr.extraction;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import dev.jobhuntr.ingestion.RawDocument;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;

/** "Validation and retry" scenarios, with a scripted chat model. */
class LlmExtractorTest {

	static final String VALID = """
			{"isJobPosting":true,"title":"Senior Java contractor","company":"Acme","engagement":"CONTRACT",
			 "workMode":"REMOTE","rateText":"€600/day","rateMin":600,"rateMax":600,"currency":"EUR","ratePeriod":"DAY",
			 "rateConfidence":"STATED","remoteScope":"REGION_RESTRICTED","allowedRegions":["EU"],"tzOverlap":null,
			 "skills":["java"],"summary":"Java contract","warnings":[]}""";

	final List<String> userMessages = new ArrayList<>();

	LlmExtractor extractor(String... replies) throws Exception {
		Deque<String> queue = new ArrayDeque<>(List.of(replies));
		ChatModel model = new ChatModel() {
			@Override
			public ChatResponse call(Prompt prompt) {
				userMessages.add(prompt.getUserMessage().getText());
				return new ChatResponse(List.of(new Generation(new AssistantMessage(queue.pop()))));
			}
		};
		return new LlmExtractor(ChatClient.builder(model), new ClassPathResource("prompts/extract-v2.st"), "test/model");
	}

	final RawDocument doc = RawDocument.of("hn", "1", "https://example.test", Instant.now(), "text/html",
			"<p>Senior Java contractor, 6 months, €600/day, remote within EU</p>");

	@Test
	void retrySucceedsAfterInvalidJson() throws Exception {
		LlmExtractor.Outcome o = extractor("this is not json", VALID).extract(doc);
		assertThat(o.ok()).isTrue();
		assertThat(o.attempts()).isEqualTo(2);
		assertThat(o.posting().rateMin()).isEqualTo(600.0);
		assertThat(userMessages.get(1)).contains("Your previous answer was invalid");
	}

	@Test
	void validationErrorIsFedBackAndSecondFailureIsReported() throws Exception {
		String badRange = VALID.replace("\"rateMin\":600", "\"rateMin\":900");
		LlmExtractor.Outcome o = extractor(badRange, badRange).extract(doc);
		assertThat(o.ok()).isFalse();
		assertThat(o.error()).contains("rateMin > rateMax");
		assertThat(userMessages.get(1)).contains("rateMin > rateMax");
	}

	@Test
	void failedCallIsRetryable() throws Exception {
		ChatModel down = new ChatModel() {
			@Override
			public ChatResponse call(Prompt prompt) {
				throw new IllegalStateException("429 Too Many Requests");
			}
		};
		LlmExtractor.Outcome o = new LlmExtractor(ChatClient.builder(down), new ClassPathResource("prompts/extract-v2.st"),
				"test/model")
			.extract(doc);
		assertThat(o.ok()).isFalse();
		assertThat(o.retryable()).isTrue();
		assertThat(o.error()).contains("429");
	}

	@Test
	void invalidAnswerTwiceIsNotRetryable() throws Exception {
		assertThat(extractor("nope", "still nope").extract(doc).retryable()).isFalse();
	}

	@Test
	void versionCombinesPromptAndModel() throws Exception {
		assertThat(extractor().version()).isEqualTo("extract-v2/test/model");
	}

}
