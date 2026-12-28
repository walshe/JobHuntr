package dev.jobhuntr.extraction;

import com.openai.errors.OpenAIServiceException;

/**
 * Why an LLM call failed, and what to tell the user (llm-key-errors change, design D1, D4).
 *
 * <p>
 * A <b>settings</b> error cannot succeed until the user changes something: a rejected or expired key
 * (401) or no credits (402). Anything else is <b>temporary</b> and worth trying again in a later run:
 * rate limits, server errors, timeouts and network trouble, but also 403 and 404, which OpenRouter
 * returns for one request (flagged by moderation, no provider able to take it) as well as for a
 * setting, so they must not stop a run (design D1). The status comes from the nearest
 * {@link OpenAIServiceException} in the cause chain, so a wrapper does not hide it.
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
			default -> null;
		};
		if (problem == null) {
			return new LlmFailure(false, status, "LLM call failed: " + detail);
		}
		String fix = status == 402 ? "Add credits at openrouter.ai"
				: "Fix OPENROUTER_API_KEY in .env and restart JobHuntr";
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
