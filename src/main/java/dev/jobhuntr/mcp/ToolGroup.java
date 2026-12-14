package dev.jobhuntr.mcp;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Which group an MCP tool belongs to (design D10, mcp-surface spec "Tool groups and annotations"). The
 * group decides the MCP hints a tool must carry, and later the OAuth scope it needs. Every
 * {@code @McpTool} method carries exactly one; {@code ToolGroupTest} checks they agree with the hints.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ToolGroup {

	Group value();

	enum Group {

		/** Reads only: readOnlyHint=true. */
		READ,

		/** Changes user data, safely repeatable: readOnlyHint=false, idempotentHint=true, destructiveHint=false. */
		WRITE,

		/** Starts background work: readOnlyHint=false, destructiveHint=false. */
		TRIGGER

	}

}
