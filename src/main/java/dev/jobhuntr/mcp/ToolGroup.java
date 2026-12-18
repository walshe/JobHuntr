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
		READ("jobs:read"),

		/** Changes user data, safely repeatable: readOnlyHint=false, idempotentHint=true, destructiveHint=false. */
		WRITE("jobs:write"),

		/** Starts background work: readOnlyHint=false, destructiveHint=false. */
		TRIGGER("jobs:trigger");

		private final String scope;

		Group(String scope) {
			this.scope = scope;
		}

		/**
		 * The OAuth scope a token needs to call tools in this group, checked only when MCP authentication is
		 * on (mcp-oauth change, design D4). Resources and prompts count as {@link #READ}.
		 */
		public String scope() {
			return scope;
		}

	}

}
