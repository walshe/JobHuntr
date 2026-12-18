package dev.jobhuntr.security;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;

import dev.jobhuntr.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * OAuth mode with the authorization server down (mcp-authorization spec, "Authorization server down at
 * startup"; design D3). The context starting at all is the first check: the issuer is resolved lazily.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = { "jobhuntr.ingestion.cron=-", "jobhuntr.mcp.auth.enabled=true" })
@Import(TestcontainersConfiguration.class)
class McpAuthIssuerDownTest {

	/** A key and a token that would be fine, if only the issuer could be reached to check them. */
	static final FakeAuthorizationServer SIGNER = new FakeAuthorizationServer();

	static final String UNREACHABLE_ISSUER = "http://127.0.0.1:" + freePort();

	@DynamicPropertySource
	static void issuer(DynamicPropertyRegistry registry) {
		registry.add("jobhuntr.mcp.auth.issuer", () -> UNREACHABLE_ISSUER);
	}

	@AfterAll
	static void stopSigner() {
		SIGNER.stop();
	}

	@LocalServerPort
	int port;

	@Test
	void startsAndAnswers401WhileIssuerIsDown() throws Exception {
		String token = SIGNER.token(UNREACHABLE_ISSUER, "http://127.0.0.1:8080/mcp", "jobs:read",
				Instant.now().plusSeconds(3600));

		HttpResponse<String> response = HttpClient.newHttpClient()
			.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
				.header("Content-Type", "application/json")
				.header("Accept", "application/json, text/event-stream")
				.header("Authorization", "Bearer " + token)
				.POST(HttpRequest.BodyPublishers.ofString(McpAuthOnTest.INITIALIZE))
				.build(), HttpResponse.BodyHandlers.ofString());

		assertThat(response.statusCode()).isEqualTo(401);
		assertThat(response.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(
				header -> assertThat(header).contains("error=\"invalid_token\""));
	}

	private static int freePort() {
		try (ServerSocket socket = new ServerSocket(0)) {
			return socket.getLocalPort();
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

}
