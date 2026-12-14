package dev.jobhuntr.mcp;

import java.util.function.Supplier;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The shared result and error contract for tools (design D10, mcp-surface spec "Tool error contract").
 * Results are compact JSON text with snake_case keys. A {@link ToolInputException} (or an
 * IllegalArgumentException from lower layers, which carry caller-facing messages) becomes a tool result
 * with isError=true and just that message, so the agent can correct its call. Anything else is also an
 * isError result, marked as a server problem, rather than a protocol error.
 */
public final class ToolResults {

	private static final Logger log = LoggerFactory.getLogger(ToolResults.class);

	public static final JsonMapper JSON = JsonMapper.builder()
		.propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
		.disable(SerializationFeature.INDENT_OUTPUT)
		.build();

	private ToolResults() {
	}

	/** Runs a tool body, mapping its value to JSON text and its failures to isError results. */
	public static CallToolResult run(String tool, Supplier<?> body) {
		try {
			return ok(body.get());
		}
		catch (ToolInputException | IllegalArgumentException e) {
			return error(e.getMessage());
		}
		catch (RuntimeException e) {
			log.error("Tool {} failed", tool, e);
			return error("JobHuntr server error in " + tool + ": " + e.getMessage()
					+ ". This is not caused by the arguments; retrying may help, otherwise check the server log.");
		}
	}

	public static CallToolResult ok(Object value) {
		String text = value instanceof String s ? s : JSON.writeValueAsString(value);
		return CallToolResult.builder().addTextContent(text).build();
	}

	public static CallToolResult error(String message) {
		return CallToolResult.builder().isError(true).addTextContent(message).build();
	}

}
