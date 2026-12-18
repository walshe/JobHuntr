package dev.jobhuntr.security;

import java.lang.reflect.Method;

import dev.jobhuntr.mcp.ToolGroup;
import dev.jobhuntr.mcp.ToolResults;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Checks every MCP tool, resource and prompt call against the token's scopes (mcp-authorization spec,
 * "Scope enforcement"; design D4). A tool needs the scope of its {@link ToolGroup}; resources and prompts
 * count as read. With MCP authentication off, every call goes straight through.
 * <p>
 * A refused call never reaches the method, so it has no side effects. Tools get an isError result through
 * the usual tool-error contract; resources and prompts have no such result, so they get an MCP error.
 * Either way the message names the missing scope. HTTP {@code 403 insufficient_scope} with step-up would
 * be the spec's preference, but the tool is only known once the JSON-RPC body is parsed (deferred, D4).
 */
@Aspect
final class McpScopeAspect {

	private static final Logger log = LoggerFactory.getLogger(McpScopeAspect.class);

	/** JSON-RPC server-defined error code for a refused resource or prompt read. */
	static final int INSUFFICIENT_SCOPE = -32001;

	private final McpAuthProperties properties;

	McpScopeAspect(McpAuthProperties properties) {
		this.properties = properties;
	}

	@Around("@annotation(org.springframework.ai.mcp.annotation.McpTool)"
			+ " || @annotation(org.springframework.ai.mcp.annotation.McpResource)"
			+ " || @annotation(org.springframework.ai.mcp.annotation.McpPrompt)")
	Object requireScope(ProceedingJoinPoint call) throws Throwable {
		if (!properties.isEnabled()) {
			return call.proceed();
		}
		Method method = ((MethodSignature) call.getSignature()).getMethod();
		String scope = requiredScope(method);
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (hasScope(authentication, scope)) {
			return call.proceed();
		}
		log.info("Refused {} for {}: token lacks scope {}", method.getName(),
				authentication == null ? "no authentication" : authentication.getName(), scope);
		String message = "This token lacks the " + scope + " scope. Reconnect to JobHuntr and approve " + scope
				+ " on the consent page.";
		if (CallToolResult.class.isAssignableFrom(method.getReturnType())) {
			return ToolResults.error(message);
		}
		throw McpError.builder(INSUFFICIENT_SCOPE).message(message).build();
	}

	/** The scope a handler needs: its tool group's, or read for resources and prompts. */
	static String requiredScope(Method method) {
		if (method.isAnnotationPresent(McpTool.class)) {
			ToolGroup group = method.getAnnotation(ToolGroup.class);
			if (group == null) {
				// ToolGroupTest keeps this from happening; refuse rather than guess if it ever does.
				throw new IllegalStateException("MCP tool " + method.getName() + " has no @ToolGroup");
			}
			return group.value().scope();
		}
		return ToolGroup.Group.READ.scope();
	}

	/** Spring's JWT converter turns the token's {@code scope} claim into {@code SCOPE_<scope>} authorities. */
	private static boolean hasScope(Authentication authentication, String scope) {
		return authentication != null && authentication.isAuthenticated() && authentication.getAuthorities()
			.stream()
			.map(GrantedAuthority::getAuthority)
			.anyMatch(("SCOPE_" + scope)::equals);
	}

}
