package dev.jobhuntr.security;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import dev.jobhuntr.mcp.JobTools;
import dev.jobhuntr.mcp.JobhuntrResources;
import dev.jobhuntr.mcp.RunTools;
import dev.jobhuntr.mcp.TriagePrompt;
import org.junit.jupiter.api.Test;

import org.springframework.ai.mcp.annotation.McpPrompt;
import org.springframework.ai.mcp.annotation.McpResource;
import org.springframework.ai.mcp.annotation.McpTool;

import static org.assertj.core.api.Assertions.assertThat;

/** Every MCP handler resolves to the scope of its group (mcp-surface spec, "Group decides the scope"). */
class McpScopeAspectTest {

	@Test
	void everyToolResolvesToItsGroupScope() {
		Map<String, String> scopes = handlers(List.of(JobTools.class, RunTools.class), McpTool.class).stream()
			.collect(Collectors.toMap(m -> m.getAnnotation(McpTool.class).name(), McpScopeAspect::requiredScope));

		assertThat(scopes).containsExactlyInAnyOrderEntriesOf(Map.of("search_jobs", "jobs:read", "get_job",
				"jobs:read", "get_run", "jobs:read", "set_job_status", "jobs:write", "refresh_sources", "jobs:trigger"));
	}

	@Test
	void resourcesAndPromptsNeedRead() {
		List<Method> resources = handlers(List.of(JobhuntrResources.class), McpResource.class);
		List<Method> prompts = handlers(List.of(TriagePrompt.class), McpPrompt.class);
		assertThat(resources).hasSize(3);
		assertThat(prompts).hasSize(1);

		assertThat(resources).extracting(McpScopeAspect::requiredScope).containsOnly("jobs:read");
		assertThat(prompts).extracting(McpScopeAspect::requiredScope).containsOnly("jobs:read");
	}

	@Test
	void advertisedScopesAreTheGroupScopes() {
		assertThat(McpSecurityConfig.SCOPES).containsExactly("jobs:read", "jobs:write", "jobs:trigger");
	}

	private static List<Method> handlers(List<Class<?>> classes, Class<? extends java.lang.annotation.Annotation> type) {
		return classes.stream().flatMap(c -> Arrays.stream(c.getDeclaredMethods())).filter(m -> m.isAnnotationPresent(type)).toList();
	}

}
