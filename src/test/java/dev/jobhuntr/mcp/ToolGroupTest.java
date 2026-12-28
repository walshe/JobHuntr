package dev.jobhuntr.mcp;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.annotation.McpTool;

import static org.assertj.core.api.Assertions.assertThat;

/** Every tool has exactly one group, and its MCP hints match the group (mcp-surface spec, design D10). */
class ToolGroupTest {

	static final List<Class<?>> TOOL_CLASSES = List.of(JobTools.class, RunTools.class, PackTools.class);

	@Test
	void everyToolHasAGroupMatchingItsHints() {
		List<Method> tools = TOOL_CLASSES.stream()
			.flatMap(c -> Arrays.stream(c.getDeclaredMethods()))
			.filter(m -> m.isAnnotationPresent(McpTool.class))
			.toList();
		assertThat(tools).hasSize(6);
		for (Method m : tools) {
			McpTool tool = m.getAnnotation(McpTool.class);
			ToolGroup group = m.getAnnotation(ToolGroup.class);
			assertThat(group).as(tool.name() + " has a @ToolGroup").isNotNull();
			McpTool.McpAnnotations hints = tool.annotations();
			switch (group.value()) {
				case READ -> assertThat(hints.readOnlyHint()).as(tool.name()).isTrue();
				case WRITE -> assertThat(hints.readOnlyHint()).as(tool.name()).isFalse();
				case TRIGGER -> {
					assertThat(hints.readOnlyHint()).as(tool.name()).isFalse();
					assertThat(hints.destructiveHint()).as(tool.name()).isFalse();
				}
			}
		}
		// Per-tool write hints (mcp-surface spec "Tool groups and annotations", design D10).
		McpTool.McpAnnotations status = hints(tools, "set_job_status");
		assertThat(status.idempotentHint()).isTrue();
		assertThat(status.destructiveHint()).isFalse();
		McpTool.McpAnnotations prepare = hints(tools, "prepare_application");
		assertThat(prepare.destructiveHint()).isTrue();
		assertThat(prepare.idempotentHint()).isFalse();
		assertThat(prepare.openWorldHint()).isTrue();
		assertThat(tools.stream()
			.filter(m -> m.getAnnotation(ToolGroup.class).value() == ToolGroup.Group.WRITE)
			.map(m -> m.getAnnotation(McpTool.class).name())).containsExactlyInAnyOrder("set_job_status",
					"prepare_application");
		assertThat(tools.stream()
			.filter(m -> m.getAnnotation(ToolGroup.class).value() == ToolGroup.Group.READ)
			.map(m -> m.getAnnotation(McpTool.class).name())).containsExactlyInAnyOrder("search_jobs", "get_job",
					"get_run");
	}

	private static McpTool.McpAnnotations hints(List<Method> tools, String name) {
		return tools.stream()
			.map(m -> m.getAnnotation(McpTool.class))
			.filter(t -> t.name().equals(name))
			.findFirst()
			.orElseThrow()
			.annotations();
	}

}
