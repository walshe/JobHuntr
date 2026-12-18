package dev.jobhuntr.security;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import dev.jobhuntr.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * Off mode, the default (mcp-surface spec, "MCP transport"): Spring Security is on the classpath but
 * changes nothing a client can see. No discovery metadata, no credentials needed, no session.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = "jobhuntr.ingestion.cron=-")
@Import(TestcontainersConfiguration.class)
class McpAuthOffTest {

	static final String INITIALIZE = """
			{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18",\
			"capabilities":{},"clientInfo":{"name":"auth-off-test","version":"1"}}}""";

	@LocalServerPort
	int port;

	final HttpClient http = HttpClient.newHttpClient();

	@Test
	void noDiscoveryMetadataWhenOff() throws Exception {
		assertThat(get("/.well-known/oauth-protected-resource").statusCode()).isEqualTo(404);
		assertThat(get("/.well-known/oauth-protected-resource/mcp").statusCode()).isEqualTo(404);
	}

	@Test
	void mcpAcceptsRequestsWithoutCredentialsOrSession() throws Exception {
		HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri("/mcp"))
			.header("Content-Type", "application/json")
			.header("Accept", "application/json, text/event-stream")
			.POST(HttpRequest.BodyPublishers.ofString(INITIALIZE))
			.build(), HttpResponse.BodyHandlers.ofString());

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("\"serverInfo\"");
		assertThat(response.headers().firstValue("WWW-Authenticate")).isEmpty();
		assertThat(response.headers().firstValue("Set-Cookie")).isEmpty();
	}

	@Test
	void startupLineNamesTheMode() {
		McpAuthProperties properties = new McpAuthProperties();
		assertThat(McpSecurityConfig.describe(properties)).isEqualTo("MCP authentication: off (loopback only)");

		properties.setEnabled(true);
		assertThat(McpSecurityConfig.describe(properties))
			.isEqualTo("MCP authentication: OAuth (issuer http://127.0.0.1:9000)");
	}

	/** Every spelling Spring binds to false means off, for the chain and the log alike. */
	@ParameterizedTest
	@ValueSource(strings = { "false", "0", "no", "off", "FALSE" })
	void offSpellingsBindToOff(String value) {
		McpAuthProperties properties = bind(value);
		assertThat(properties.isEnabled()).isFalse();
		assertThat(McpSecurityConfig.describe(properties)).contains("off");
	}

	/** Until task group 3, switching auth on refuses to start instead of locking every request. */
	@Test
	void onModeRefusesToStartUntilImplemented() {
		McpSecurityConfig config = new McpSecurityConfig(bind("true"));
		assertThatIllegalStateException().isThrownBy(() -> config.mcpSecurity(null))
			.withMessageContaining("not implemented yet");
	}

	private static McpAuthProperties bind(String enabled) {
		return new Binder(new MapConfigurationPropertySource(Map.of("jobhuntr.mcp.auth.enabled", enabled)))
			.bindOrCreate("jobhuntr.mcp.auth", Bindable.of(McpAuthProperties.class));
	}

	private HttpResponse<String> get(String path) throws Exception {
		return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
	}

	private URI uri(String path) {
		return URI.create("http://127.0.0.1:" + port + path);
	}

}
