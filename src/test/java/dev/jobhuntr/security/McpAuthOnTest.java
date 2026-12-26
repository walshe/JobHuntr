package dev.jobhuntr.security;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import dev.jobhuntr.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * OAuth mode against a fake authorization server with a real key (mcp-authorization spec: "Protected
 * resource metadata", "Bearer token challenge", "Token validation"). Real signed tokens, so the issuer,
 * expiry, signature and audience checks all run; {@code jwt()} mock tokens would skip them.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = { "jobhuntr.ingestion.cron=-", "jobhuntr.mcp.auth.enabled=true" })
@Import(TestcontainersConfiguration.class)
class McpAuthOnTest {

	static final FakeAuthorizationServer AS = new FakeAuthorizationServer();

	/** The configured resource: tokens must name it, whatever port the test server runs on. */
	static final String RESOURCE = "http://127.0.0.1:8080/mcp";

	static final String INITIALIZE = """
			{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18",\
			"capabilities":{},"clientInfo":{"name":"auth-on-test","version":"1"}}}""";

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

	final HttpClient http = HttpClient.newHttpClient();

	final JsonMapper json = JsonMapper.builder().build();

	@Test
	void noTokenGetsChallengePointingAtMetadata() throws Exception {
		HttpResponse<String> response = initialize(null);

		assertThat(response.statusCode()).isEqualTo(401);
		assertThat(response.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(header -> assertThat(header)
			.startsWith("Bearer")
			.contains("resource_metadata=http://127.0.0.1:" + port + "/.well-known/oauth-protected-resource/mcp"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "/.well-known/oauth-protected-resource", "/.well-known/oauth-protected-resource/mcp" })
	void metadataNamesResourceIssuerAndScopes(String path) throws Exception {
		HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri(path)).GET().build(),
				HttpResponse.BodyHandlers.ofString());

		assertThat(response.statusCode()).isEqualTo(200);
		JsonNode metadata = json.readTree(response.body());
		assertThat(metadata.path("resource").asString()).isEqualTo(RESOURCE);
		assertThat(metadata.path("authorization_servers").values()).extracting(JsonNode::asString)
			.containsExactly(AS.issuer());
		assertThat(metadata.path("scopes_supported").values()).extracting(JsonNode::asString)
			.containsExactly("jobs:read", "jobs:write", "jobs:trigger");
		assertThat(metadata.path("tls_client_certificate_bound_access_tokens").asBoolean(false)).isFalse();
		// /mcp accepts DPoP-bound tokens, so the metadata says which proof algorithms it verifies (RFC 9728).
		assertThat(metadata.path("dpop_signing_alg_values_supported").values()).extracting(JsonNode::asString)
			.contains("ES256", "RS256");
	}

	@Test
	void validTokenIsAccepted() throws Exception {
		HttpResponse<String> response = initialize(AS.token(AS.issuer(), RESOURCE, "jobs:read", inAnHour()));

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("\"serverInfo\"");
	}

	@Test
	void tokenForAnotherResourceIsRejected() throws Exception {
		assertInvalidToken(initialize(AS.token(AS.issuer(), "http://127.0.0.1:9999/other", "jobs:read", inAnHour())));
	}

	@Test
	void tokenForTheSamePathOnAnotherHostIsRejected() throws Exception {
		// The library would accept this one if the request's Host said localhost; the configured resource doesn't.
		assertInvalidToken(initialize(AS.token(AS.issuer(), "http://localhost:" + port + "/mcp", "jobs:read", inAnHour())));
	}

	@Test
	void expiredTokenIsRejected() throws Exception {
		assertInvalidToken(initialize(AS.token(AS.issuer(), RESOURCE, "jobs:read", Instant.now().minusSeconds(600))));
	}

	@Test
	void tokenFromAnotherIssuerIsRejected() throws Exception {
		assertInvalidToken(initialize(AS.token("http://127.0.0.1:1/elsewhere", RESOURCE, "jobs:read", inAnHour())));
	}

	@Test
	void tokenSignedByUnknownKeyIsRejected() throws Exception {
		assertInvalidToken(initialize(FakeAuthorizationServer.tokenFromUnknownKey(AS.issuer(), RESOURCE)));
	}

	@Test
	void malformedTokenIsRejected() throws Exception {
		assertInvalidToken(initialize("not-a-jwt"));
	}

	@Test
	void sessionIsBoundToTheSubjectThatStartedIt() throws Exception {
		String owner = AS.token("github:1", AS.issuer(), RESOURCE, "jobs:read", inAnHour());
		HttpResponse<String> init = initialize(owner);
		assertThat(init.statusCode()).isEqualTo(200);
		String session = init.headers().firstValue("Mcp-Session-Id").orElseThrow();

		// The owner can carry on: the initialized notification, then two calls on the same session.
		assertThat(send(owner, session, INITIALIZED).statusCode()).isEqualTo(202);
		assertThat(send(owner, session, TOOLS_LIST).statusCode()).isEqualTo(200);
		assertThat(send(owner, session, TOOLS_LIST).statusCode()).isEqualTo(200);

		// Another subject's valid token can't use the owner's session.
		String other = AS.token("github:2", AS.issuer(), RESOURCE, "jobs:read", inAnHour());
		assertThat(send(other, session, TOOLS_LIST).statusCode()).isEqualTo(403);
	}

	static final String INITIALIZED = """
			{"jsonrpc":"2.0","method":"notifications/initialized"}""";

	static final String TOOLS_LIST = """
			{"jsonrpc":"2.0","id":2,"method":"tools/list"}""";

	private HttpResponse<String> send(String token, String session, String body) throws Exception {
		return http.send(HttpRequest.newBuilder(uri("/mcp"))
			.header("Content-Type", "application/json")
			.header("Accept", "application/json, text/event-stream")
			.header("Authorization", "Bearer " + token)
			.header("Mcp-Session-Id", session)
			.POST(HttpRequest.BodyPublishers.ofString(body))
			.build(), HttpResponse.BodyHandlers.ofString());
	}

	private void assertInvalidToken(HttpResponse<String> response) {
		assertThat(response.statusCode()).isEqualTo(401);
		assertThat(response.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(
				header -> assertThat(header).contains("error=\"invalid_token\"").contains("resource_metadata="));
	}

	/**
	 * The auth server binds a token to a client's DPoP key when the client sends a DPoP proof (design D8).
	 * No client we tested does, but if one did, /mcp must accept the token with a matching proof.
	 */
	@Test
	void dpopBoundTokenWithMatchingProofIsAccepted() throws Exception {
		ECKey dpopKey = newDpopKey();
		String token = dpopToken("github:1", RESOURCE, "jobs:read", inAnHour(), dpopKey);

		HttpResponse<String> response = dpopPost(dpopKey, token, null, INITIALIZE);

		assertThat(response.statusCode()).as(response.headers().map() + " " + response.body()).isEqualTo(200);
	}

	/** Binding is the point of DPoP: without the key, a stolen DPoP token is useless. */
	@Test
	void dpopBoundTokenWithoutItsKeyIsRejected() throws Exception {
		ECKey dpopKey = newDpopKey();
		String token = dpopToken("github:1", RESOURCE, "jobs:read", inAnHour(), dpopKey);

		assertThat(initialize(token).statusCode()).as("as a plain bearer token").isEqualTo(401);
		assertThat(dpopPost(newDpopKey(), token, null, INITIALIZE).statusCode()).as("with a proof from another key")
			.isEqualTo(401);
	}

	/** The DPoP path must apply the same token checks as the Bearer path, audience included. */
	@Test
	void dpopTokenForAnotherResourceIsRejected() throws Exception {
		ECKey dpopKey = newDpopKey();
		String token = dpopToken("github:1", "http://127.0.0.1:9999/mcp", "jobs:read", inAnHour(), dpopKey);

		assertThat(dpopPost(dpopKey, token, null, INITIALIZE).statusCode()).isEqualTo(401);
	}

	/**
	 * A failed DPoP request still gets a challenge that points at the protected resource metadata, so a
	 * client following the MCP authorization spec can find the authorization server and log in again.
	 */
	@Test
	void failedDpopRequestGetsChallengePointingAtMetadata() throws Exception {
		ECKey dpopKey = newDpopKey();
		String expired = dpopToken("github:1", RESOURCE, "jobs:read", Instant.now().minusSeconds(60), dpopKey);

		HttpResponse<String> response = dpopPost(dpopKey, expired, null, INITIALIZE);

		assertThat(response.statusCode()).isEqualTo(401);
		assertThat(response.headers().allValues("WWW-Authenticate")).as(response.headers().map().toString())
			.anySatisfy(header -> assertThat(header).startsWith("DPoP")
				.contains("error=\"invalid_token\"")
				.contains("resource_metadata=\"http://127.0.0.1:" + port
						+ "/.well-known/oauth-protected-resource/mcp\""));
	}

	/** Scope checks and session binding read the authentication; DPoP must produce the same kind. */
	@Test
	void dpopReadTokenCannotWriteAndItsSessionIsBound() throws Exception {
		ECKey dpopKey = newDpopKey();
		String owner = dpopToken("github:1", RESOURCE, "jobs:read", inAnHour(), dpopKey);
		HttpResponse<String> init = dpopPost(dpopKey, owner, null, INITIALIZE);
		assertThat(init.statusCode()).isEqualTo(200);
		String session = init.headers().firstValue("Mcp-Session-Id").orElseThrow();
		assertThat(dpopPost(dpopKey, owner, session, INITIALIZED).statusCode()).isEqualTo(202);

		HttpResponse<String> read = dpopPost(dpopKey, owner, session, TOOLS_LIST);
		assertThat(read.statusCode()).isEqualTo(200);
		assertThat(read.body()).contains("set_job_status");

		HttpResponse<String> write = dpopPost(dpopKey, owner, session, SET_JOB_STATUS);
		assertThat(write.statusCode()).isEqualTo(200);
		assertThat(write.body()).contains("lacks the jobs:write scope");

		ECKey otherKey = newDpopKey();
		String other = dpopToken("github:2", RESOURCE, "jobs:read", inAnHour(), otherKey);
		assertThat(dpopPost(otherKey, other, session, TOOLS_LIST).statusCode()).as("another subject on this session")
			.isEqualTo(403);
	}

	static final String SET_JOB_STATUS = """
			{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"set_job_status",\
			"arguments":{"ids":["jp_000001"],"status":"DISMISSED"}}}""";

	private static ECKey newDpopKey() throws Exception {
		return new ECKeyGenerator(Curve.P_256).generate();
	}

	private static String dpopToken(String subject, String audience, String scope, Instant expires, ECKey key)
			throws Exception {
		return AS.dpopToken(subject, AS.issuer(), audience, scope, expires, key.computeThumbprint().toString());
	}

	/** A request with {@code Authorization: DPoP} and a fresh proof signed by {@code proofKey}. */
	private HttpResponse<String> dpopPost(ECKey proofKey, String token, String session, String body)
			throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(uri("/mcp"))
			.header("Content-Type", "application/json")
			.header("Accept", "application/json, text/event-stream")
			.header("Authorization", "DPoP " + token)
			.header("DPoP", dpopProof(proofKey, uri("/mcp").toString(), token))
			.POST(HttpRequest.BodyPublishers.ofString(body));
		if (session != null) {
			request.header("Mcp-Session-Id", session);
		}
		return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	private static String dpopProof(ECKey key, String url, String accessToken) throws Exception {
		byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
			.digest(accessToken.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
		SignedJWT proof = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).type(new JOSEObjectType("dpop+jwt"))
			.jwk(key.toPublicJWK())
			.build(),
				new JWTClaimsSet.Builder().jwtID(java.util.UUID.randomUUID().toString())
					.claim("htm", "POST")
					.claim("htu", url)
					.claim("ath", java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(hash))
					.issueTime(new java.util.Date())
					.build());
		proof.sign(new ECDSASigner(key));
		return proof.serialize();
	}

	private HttpResponse<String> initialize(String token) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(uri("/mcp"))
			.header("Content-Type", "application/json")
			.header("Accept", "application/json, text/event-stream")
			.POST(HttpRequest.BodyPublishers.ofString(INITIALIZE));
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	private static Instant inAnHour() {
		return Instant.now().plusSeconds(3600);
	}

	private URI uri(String path) {
		return URI.create("http://127.0.0.1:" + port + path);
	}

}
