package dev.jobhuntr.security;

import java.net.http.HttpRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import dev.jobhuntr.TestcontainersConfiguration;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.GetPromptRequest;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceRequest;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Scope enforcement end to end (mcp-authorization spec, "Scope enforcement"): a real MCP client sends
 * real tokens with chosen scopes, and each tool, resource and prompt call is allowed or refused by its
 * group's scope. Refused calls must not reach the handler, so they have no side effects.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = { "jobhuntr.ingestion.cron=-", "jobhuntr.mcp.auth.enabled=true",
				"jobhuntr.profile.path=profile.example.yaml" })
@Import(TestcontainersConfiguration.class)
class McpScopeTest {

	static final FakeAuthorizationServer AS = new FakeAuthorizationServer();

	@DynamicPropertySource
	static void issuer(DynamicPropertyRegistry registry) {
		registry.add("jobhuntr.mcp.auth.issuer", AS::issuer);
	}

	@AfterAll
	static void stopAuthorizationServer() {
		AS.stop();
	}

	@LocalServerPort
	int port;

	@Autowired
	JdbcClient jdbc;

	McpSyncClient client;

	@AfterEach
	void close() {
		if (client != null) {
			client.closeGracefully();
		}
	}

	@Test
	void readTokenReads() {
		connect("jobs:read");

		CallToolResult result = call("search_jobs", Map.of());
		assertThat(result.isError()).as(text(result)).isNotEqualTo(Boolean.TRUE);
		assertThat(client.readResource(new ReadResourceRequest("profile://me")).contents()).isNotEmpty();
		assertThat(client.getPrompt(new GetPromptRequest("triage_new", Map.of())).messages()).isNotEmpty();
	}

	@Test
	void readTokenCannotWrite() {
		connect("jobs:read");

		CallToolResult result = call("set_job_status", Map.of("ids", List.of("jp_000001"), "status", "DISMISSED"));

		assertRefused(result, "jobs:write");
		assertThat(jdbc.sql("select count(*) from job_status_event").query(Long.class).single()).isZero();
	}

	@Test
	void readTokenCannotPrepareAnApplication() {
		// mcp-surface spec scenario "prepare_application needs write".
		connect("jobs:read");

		assertRefused(call("prepare_application", Map.of("id", "jp_000001")), "jobs:write");
	}

	@Test
	void triggerNeedsItsOwnScope() {
		connect("jobs:read jobs:write");
		long runsBefore = runs();

		CallToolResult result = call("refresh_sources", Map.of("sources", List.of("monster")));

		assertRefused(result, "jobs:trigger");
		assertThat(runs()).isEqualTo(runsBefore);
	}

	@Test
	void writeAndTriggerScopesReachTheirTools() {
		connect("jobs:write jobs:trigger");

		// Past the scope check, each tool answers about its arguments instead: no such job, no such source.
		assertThat(text(call("set_job_status", Map.of("ids", List.of("jp_000001"), "status", "DISMISSED"))))
			.doesNotContain("scope");
		assertThat(text(call("prepare_application", Map.of("id", "jp_000001")))).doesNotContain("scope");
		assertThat(text(call("refresh_sources", Map.of("sources", List.of("monster"))))).doesNotContain("scope")
			.contains("monster");
	}

	@Test
	void resourcesAndPromptsNeedReadScope() {
		connect("jobs:write");

		assertThatThrownBy(() -> client.readResource(new ReadResourceRequest("profile://me")))
			.isInstanceOf(McpError.class)
			.hasMessageContaining("jobs:read");
		assertThatThrownBy(() -> client.getPrompt(new GetPromptRequest("triage_new", Map.of())))
			.isInstanceOf(McpError.class)
			.hasMessageContaining("jobs:read");
		assertRefused(call("search_jobs", Map.of()), "jobs:read");
	}

	private void connect(String scopes) {
		String token = AS.token(AS.issuer(), "http://127.0.0.1:8080/mcp", scopes, Instant.now().plusSeconds(3600));
		client = McpClient
			.sync(HttpClientStreamableHttpTransport.builder("http://127.0.0.1:" + port)
				.endpoint("/mcp")
				.requestBuilder(HttpRequest.newBuilder().header("Authorization", "Bearer " + token))
				.build())
			.requestTimeout(Duration.ofSeconds(30))
			.build();
		client.initialize();
	}

	private CallToolResult call(String tool, Map<String, Object> args) {
		return client.callTool(new CallToolRequest(tool, args));
	}

	private static void assertRefused(CallToolResult result, String scope) {
		assertThat(result.isError()).isTrue();
		assertThat(text(result)).contains("lacks the " + scope + " scope");
	}

	private static String text(CallToolResult result) {
		return ((TextContent) result.content().get(0)).text();
	}

	private long runs() {
		return jdbc.sql("select count(*) from ingestion_run").query(Long.class).single();
	}

}
