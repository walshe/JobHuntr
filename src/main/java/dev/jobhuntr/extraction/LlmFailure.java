package dev.jobhuntr.extraction;

import com.openai.errors.OpenAIServiceException;

/**
 * Why an LLM call failed, and what to tell the user (llm-key-errors change, design D1, D4).
 *
 * <p>
 * A <b>settings</b> error cannot succeed until the user changes something: a rejected or expired key
 * (401), no credits (402), a key not allowed to do this (403) or an unknown model (404). Anything else
 * (rate limits, server errors, timeouts, network trouble) is <b>temporary</b> and worth trying again in a
 * later run. The status comes from the nearest {@link OpenAIServiceException} in the cause chain, so a
 * wrapper does not hide it.
 *
 * @param settings whether this is a settings error
 * @param status the HTTP status, or 0 when there was none (network, timeout)
 * @param message one line for the user: the problem and, for a settings error, the fix
 */
public record LlmFailure(boolean settings, int status, String message) {

	static final int MAX_DETAIL = 200;

	public static LlmFailure of(Throwable e) {
		OpenAIServiceException service = serviceException(e);
		int status = service == null ? 0 : service.statusCode();
		String detail = detail(service != null ? service : e);
		String problem = switch (status) {
			case 401 -> "OpenRouter rejected the API key";
			case 402 -> "the OpenRouter account has no credits left";
			case 403 -> "OpenRouter refused the request for this API key";
			case 404 -> "OpenRouter does not know the model";
			default -> null;
		};
		if (problem == null) {
			return new LlmFailure(false, status, "LLM call failed: " + detail);
		}
		String fix = switch (status) {
			case 402 -> "Add credits at openrouter.ai";
			case 404 -> "Fix JOBHUNTR_EXTRACTION_MODEL in .env and restart JobHuntr";
			default -> "Fix OPENROUTER_API_KEY in .env and restart JobHuntr";
		};
		return new LlmFailure(true, status, problem + " (" + detail + "). " + fix + ".");
	}

	private static OpenAIServiceException serviceException(Throwable e) {
		for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
			if (t instanceof OpenAIServiceException s) {
				return s;
			}
		}
		return null;
	}

	private static String detail(Throwable e) {
		String m = String.valueOf(e.getMessage()).strip();
		String d = e.getClass().getSimpleName() + ": " + m;
		return d.length() <= MAX_DETAIL ? d : d.substring(0, MAX_DETAIL) + "...";
	}

}
