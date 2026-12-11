package dev.jobhuntr.extraction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Makes a missing OpenRouter key obvious at startup. The app still starts, since search and triage over
 * stored postings need no key, but extraction would otherwise fail later with a 401 for every document.
 */
@Component
public class ExtractionConfigCheck {

	private static final Logger log = LoggerFactory.getLogger(ExtractionConfigCheck.class);

	private final String apiKey;

	public ExtractionConfigCheck(@Value("${spring.ai.openai.api-key:}") String apiKey) {
		this.apiKey = apiKey;
	}

	public boolean apiKeyConfigured() {
		return apiKey != null && !apiKey.isBlank();
	}

	@EventListener(ApplicationReadyEvent.class)
	void warnIfMissing() {
		if (!apiKeyConfigured()) {
			log.warn("OPENROUTER_API_KEY is not set: extraction of new postings is disabled until it is. "
					+ "Set it in .env (see .env.example).");
		}
	}

}
