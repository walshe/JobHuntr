package dev.jobhuntr.spike;

import java.util.List;

import io.modelcontextprotocol.spec.McpSchema.GetPromptResult;
import io.modelcontextprotocol.spec.McpSchema.PromptMessage;
import io.modelcontextprotocol.spec.McpSchema.Role;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import org.springframework.ai.mcp.annotation.McpArg;
import org.springframework.ai.mcp.annotation.McpPrompt;
import org.springframework.ai.mcp.annotation.McpResource;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;
import org.springframework.stereotype.Component;

/**
 * Throwaway MCP surface for spike 1 (tasks 1.2–1.5): checks that tools (with hints),
 * a resource template, a prompt and progress notifications reach Claude Code and
 * Claude Desktop. Removed in task 8.1.
 */
@Component
public class SpikeMcp {

	@McpTool(name = "spike_echo", description = "Spike: echoes the given text back. Read-only.",
			annotations = @McpTool.McpAnnotations(readOnlyHint = true, idempotentHint = true,
					destructiveHint = false, openWorldHint = false))
	public String echo(@McpToolParam(description = "Text to echo", required = true) String text) {
		return "echo: " + text;
	}

	@McpTool(name = "spike_slow",
			description = "Spike: simulates a long-running job for the given number of steps (1 second each), sending progress notifications.",
			annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
					idempotentHint = false, openWorldHint = false))
	public String slow(McpSyncRequestContext ctx,
			@McpToolParam(description = "Number of steps, 1-10", required = false) Integer steps)
			throws InterruptedException {
		int n = (steps == null) ? 5 : Math.max(1, Math.min(10, steps));
		for (int i = 1; i <= n; i++) {
			Thread.sleep(1000);
			final int done = i;
			ctx.progress(p -> p.progress(done).total(n).message("step " + done + " of " + n));
		}
		return "done after " + n + " steps";
	}

	@McpResource(uri = "spike://item/{id}", name = "spike_item",
			description = "Spike: a resource template returning markdown for an id.", mimeType = "text/markdown")
	public String item(String id) {
		return "# Spike item " + id + "\n\nThis came from the `spike://item/{id}` resource template.";
	}

	@McpResource(uri = "spike://item/static", name = "spike_static",
			description = "Spike: a fixed (non-template) resource, to test @-mention attachment.", mimeType = "text/markdown")
	public String staticItem() {
		return "# Spike static item\n\nThis came from the fixed `spike://item/static` resource.";
	}

	@McpPrompt(name = "spike_prompt", description = "Spike: a prompt that returns one user message using its argument.")
	public GetPromptResult prompt(@McpArg(name = "topic", description = "Anything", required = false) String topic) {
		String t = (topic == null || topic.isBlank()) ? "nothing in particular" : topic;
		return new GetPromptResult("Spike prompt",
				List.of(new PromptMessage(Role.USER, new TextContent(
						"Spike prompt received topic '" + t + "'. Call the spike_echo tool with that topic, then say done."))));
	}

}
