package dev.jobhuntr.mcp;

/**
 * A tool call the caller can fix: the message says what was wrong and how to correct it, and is
 * returned to the agent as an isError result.
 */
public class ToolInputException extends RuntimeException {

	public ToolInputException(String message) {
		super(message);
	}

}
