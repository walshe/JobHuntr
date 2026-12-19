package dev.jobhuntr.authserver;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The authorization server end to end through MockMvc, against Postgres (mcp-authorization spec:
 * "Authorization server metadata and registration", "Authorization code flow with PKCE", "Login with
 * GitHub"). GitHub is never called: a logged-in, allowlisted GitHub user is simulated with
 * {@code oauth2Login()}, built by {@link AllowlistedGitHubUserService} from a stubbed GitHub profile.
 */
@SpringBootTest(properties = { "jobhuntr.auth.github.client-id=test-client-id",
		"jobhuntr.auth.github.client-secret=test-client-secret", "jobhuntr.auth.allowed-github-ids=1" })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AuthorizationFlowTest {

	static final String ISSUER = "http://127.0.0.1:9000";

	static final String RESOURCE = "http://127.0.0.1:8080/mcp";

	@DynamicPropertySource
	static void keyFile(DynamicPropertyRegistry registry) {
		try {
			Path dir = Files.createTempDirectory("jobhuntr-auth-test");
			registry.add("jobhuntr.auth.key-file", () -> dir.resolve("jwk.json").toString());
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	@Autowired
	MockMvc mvc;

	final JsonMapper json = JsonMapper.builder().build();

	// --- metadata ----------------------------------------------------------------------------------

	@Test
	void metadataAdvertisesPkceRegistrationScopesAndOnlyOurGrants() throws Exception {
		JsonNode metadata = getJson("/.well-known/oauth-authorization-server");

		assertThat(metadata.path("issuer").asString()).isEqualTo(ISSUER);
		assertThat(metadata.path("registration_endpoint").asString()).isEqualTo(ISSUER + "/oauth2/register");
		assertThat(strings(metadata.path("code_challenge_methods_supported"))).containsExactly("S256");
		assertThat(strings(metadata.path("grant_types_supported"))).containsExactly("authorization_code", "refresh_token");
		assertThat(strings(metadata.path("scopes_supported"))).containsExactly("jobs:read", "jobs:write", "jobs:trigger");
		assertThat(strings(metadata.path("token_endpoint_auth_methods_supported")))
			.containsExactly("none", "client_secret_basic", "client_secret_post");
		assertThat(strings(metadata.path("revocation_endpoint_auth_methods_supported")))
			.containsExactly("client_secret_basic", "client_secret_post");
	}

	@Test
	void oidcDiscoveryIs404NotALoginRedirect() throws Exception {
		assertThat(mvc.perform(get("/.well-known/openid-configuration")).andReturn().getResponse().getStatus())
			.isEqualTo(404);
	}

	// --- registration ------------------------------------------------------------------------------

	@Test
	void publicClientRegistersWithoutSecretAndGetsAllScopes() throws Exception {
		JsonNode client = register("http://localhost:53123/callback", "none", null, 201);

		assertThat(client.path("client_id").asString()).isNotBlank();
		assertThat(client.has("client_secret")).isFalse();
		assertThat(client.path("scope").asString()).isEqualTo("jobs:read jobs:write jobs:trigger");
	}

	@Test
	void mcpRemoteStyleRegistrationGetsSecretAndJobScopes() throws Exception {
		JsonNode client = register("http://localhost:30976/oauth/callback", "client_secret_post", "openid email profile",
				201);

		assertThat(client.path("client_secret").asString()).isNotBlank();
		assertThat(client.path("scope").asString()).isEqualTo("jobs:read jobs:write jobs:trigger");
	}

	@Test
	void requestedJobScopesAreKept() throws Exception {
		assertThat(register("http://127.0.0.1:4000/cb", "none", "jobs:read openid", 201).path("scope").asString())
			.isEqualTo("jobs:read");
	}

	@Test
	void nonLoopbackRedirectIsRefused() throws Exception {
		assertThat(register("https://example.com/callback", "none", null, 400).path("error").asString())
			.isEqualTo("invalid_redirect_uri");
		assertThat(register("http://evil.example/callback", "none", null, 400).path("error").asString())
			.isEqualTo("invalid_redirect_uri");
	}

	// --- authorize ---------------------------------------------------------------------------------

	@Test
	void browserWithoutSessionIsSentToGitHub() throws Exception {
		String clientId = register("http://localhost:53123/callback", "none", null, 201).path("client_id").asString();

		MvcResult authorize = mvc.perform(authorizeRequest(clientId, "http://localhost:53123/callback", challenge(verifier()),
				RESOURCE, null).accept(MediaType.TEXT_HTML)).andReturn();
		assertThat(authorize.getResponse().getRedirectedUrl()).endsWith(AuthorizationServerConfig.GITHUB_LOGIN);

		String github = mvc.perform(get(AuthorizationServerConfig.GITHUB_LOGIN)).andReturn().getResponse().getRedirectedUrl();
		assertThat(github).startsWith("https://github.com/login/oauth/authorize")
			.contains("client_id=test-client-id")
			.contains("redirect_uri=" + "http://localhost/login/oauth2/code/github")
			.doesNotContain("scope="); // public profile only: no GitHub scopes
	}

	@Test
	void authorizeWithoutPkceIsRefused() throws Exception {
		String clientId = register("http://localhost:53123/callback", "none", null, 201).path("client_id").asString();

		String location = mvc.perform(authorizeRequest(clientId, "http://localhost:53123/callback", null, RESOURCE, null)
			.with(gitHubUser())).andReturn().getResponse().getRedirectedUrl();

		assertThat(location).startsWith("http://localhost:53123/callback").contains("error=invalid_request");
	}

	@Test
	void authorizeForAnotherResourceIsRefused() throws Exception {
		String clientId = register("http://localhost:53123/callback", "none", null, 201).path("client_id").asString();

		MvcResult result = mvc.perform(authorizeRequest(clientId, "http://localhost:53123/callback", challenge(verifier()),
				"http://127.0.0.1:9999/other", null).with(gitHubUser())).andReturn();
		String location = result.getResponse().getRedirectedUrl();
		assertThat(location).isNotNull();

		assertThat(location).startsWith("http://localhost:53123/callback").contains("error=invalid_target");
	}

	/**
	 * The whole flow, as Claude Code does it: register, authorize on a fresh port, approve on the consent
	 * page, exchange the code with the PKCE verifier, then refresh without sending {@code resource}.
	 */
	@Test
	void fullFlowIssuesBoundTokensAndRefreshes() throws Exception {
		String clientId = register("http://localhost:53123/callback", "none", null, 201).path("client_id").asString();
		String redirect = "http://localhost:61000/callback"; // another port than registered, as clients do
		String verifier = verifier();

		// 1. Authorize, asking for two job scopes plus an OIDC one, which is dropped.
		MvcResult consentPage = mvc.perform(authorizeRequest(clientId, redirect, challenge(verifier), RESOURCE,
				"jobs:read jobs:write openid").with(gitHubUser())).andReturn();
		assertThat(consentPage.getResponse().getStatus()).isEqualTo(200);
		String page = consentPage.getResponse().getContentAsString();
		assertThat(page).contains("jobs:read").contains("jobs:write").doesNotContain("value=\"openid\"");

		// 2. Approve both on the consent page.
		String location = mvc.perform(post("/oauth2/authorize").param("client_id", clientId)
			.param("state", consentState(page))
			.param("scope", "jobs:read")
			.param("scope", "jobs:write")
			.with(gitHubUser())).andReturn().getResponse().getRedirectedUrl();
		assertThat(location).startsWith(redirect).contains("state=client-state");
		String code = queryParam(location, "code");

		// 3. Exchange the code: public client, so the PKCE verifier is the proof.
		JsonNode tokens = postJson(post("/oauth2/token").param("grant_type", "authorization_code")
			.param("code", code)
			.param("redirect_uri", redirect)
			.param("client_id", clientId)
			.param("code_verifier", verifier));
		JWTClaimsSet access = verify(tokens.path("access_token").asString());
		assertThat(access.getIssuer()).isEqualTo(ISSUER);
		assertThat(access.getAudience()).containsExactly(RESOURCE);
		assertThat(access.getSubject()).isEqualTo("github:1");
		assertThat(access.getStringClaim("login")).isEqualTo("octo");
		assertThat(scopes(access)).containsExactlyInAnyOrder("jobs:read", "jobs:write");
		assertThat(tokens.path("expires_in").asLong()).isBetween(3500L, 3600L);
		String refresh = tokens.path("refresh_token").asString();
		assertThat(refresh).isNotBlank();

		// 4. Refresh without a resource parameter: still bound to the MCP URL; the refresh token rotates.
		JsonNode refreshed = postJson(post("/oauth2/token").param("grant_type", "refresh_token")
			.param("refresh_token", refresh)
			.param("client_id", clientId));
		JWTClaimsSet renewed = verify(refreshed.path("access_token").asString());
		assertThat(renewed.getAudience()).containsExactly(RESOURCE);
		assertThat(renewed.getSubject()).isEqualTo("github:1");
		assertThat(refreshed.path("refresh_token").asString()).isNotBlank().isNotEqualTo(refresh);

		// 5. The old refresh token is spent.
		MvcResult reused = mvc.perform(post("/oauth2/token").param("grant_type", "refresh_token")
			.param("refresh_token", refresh)
			.param("client_id", clientId)).andReturn();
		assertThat(reused.getResponse().getStatus()).isEqualTo(400);
		assertThat(reused.getResponse().getContentAsString()).contains("invalid_grant");
	}

	@Test
	void codeExchangeStillNeedsThePkceVerifier() throws Exception {
		String clientId = register("http://localhost:53123/callback", "none", null, 201).path("client_id").asString();
		String code = approve(clientId, "http://localhost:53123/callback", challenge(verifier()));

		MvcResult exchange = mvc.perform(post("/oauth2/token").param("grant_type", "authorization_code")
			.param("code", code)
			.param("redirect_uri", "http://localhost:53123/callback")
			.param("client_id", clientId)).andReturn();

		assertThat(exchange.getResponse().getStatus()).isIn(400, 401);
		assertThat(exchange.getResponse().getContentAsString()).doesNotContain("access_token");
	}

	@Test
	void refreshWithoutSecretIsOnlyForPublicClients() throws Exception {
		String confidential = register("http://localhost:30976/oauth/callback", "client_secret_post", null, 201)
			.path("client_id").asString();

		for (String clientId : List.of(confidential, "no-such-client")) {
			MvcResult refresh = mvc.perform(post("/oauth2/token").param("grant_type", "refresh_token")
				.param("refresh_token", "anything")
				.param("client_id", clientId)).andReturn();
			assertThat(refresh.getResponse().getStatus()).as(clientId).isEqualTo(401);
			assertThat(refresh.getResponse().getContentAsString()).as(clientId).contains("invalid_client");
		}
	}

	@Test
	void noScopeRequestedMeansAllThreeOnTheConsentPage() throws Exception {
		String clientId = register("http://localhost:53123/callback", "none", null, 201).path("client_id").asString();

		String page = mvc.perform(authorizeRequest(clientId, "http://localhost:53123/callback", challenge(verifier()),
				RESOURCE, null).with(gitHubUser())).andReturn().getResponse().getContentAsString();

		assertThat(page).contains("jobs:read").contains("jobs:write").contains("jobs:trigger");
	}

	@Test
	void noScopeRequestedMeansTheClientsOwnScopes() throws Exception {
		String clientId = register("http://localhost:53123/callback", "none", "jobs:read openid", 201)
			.path("client_id").asString();

		MvcResult result = mvc.perform(authorizeRequest(clientId, "http://localhost:53123/callback",
				challenge(verifier()), RESOURCE, null).with(gitHubUser())).andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(200); // the consent page, not invalid_scope
		assertThat(result.getResponse().getContentAsString()).contains("jobs:read")
			.doesNotContain("jobs:write")
			.doesNotContain("jobs:trigger");
	}

	@Test
	void accountTakenOffTheAllowlistGetsNoToken() throws Exception {
		// Logged in while allowed (as github:2), but the server's allowlist is now only github:1.
		RequestPostProcessor removed = gitHubUser(2);
		String verifier = verifier();
		String clientId = register("http://localhost:53123/callback", "none", null, 201).path("client_id").asString();
		String code = approve(clientId, "http://localhost:53123/callback", challenge(verifier), removed);

		MvcResult exchange = mvc.perform(post("/oauth2/token").param("grant_type", "authorization_code")
			.param("code", code)
			.param("redirect_uri", "http://localhost:53123/callback")
			.param("client_id", clientId)
			.param("code_verifier", verifier)).andReturn();

		assertThat(exchange.getResponse().getStatus()).isEqualTo(400);
		assertThat(exchange.getResponse().getContentAsString()).contains("invalid_grant")
			.doesNotContain("access_token");
	}

	@Test
	void dpopClientGetsKeyBoundTokensAndCanRefresh() throws Exception {
		ECKey dpopKey = new ECKeyGenerator(Curve.P_256).generate();
		String verifier = verifier();
		String clientId = register("http://localhost:53123/callback", "none", null, 201).path("client_id").asString();
		String code = approve(clientId, "http://localhost:53123/callback", challenge(verifier));

		JsonNode tokens = postJson(post("/oauth2/token").header("DPoP", dpopProof(dpopKey))
			.param("grant_type", "authorization_code")
			.param("code", code)
			.param("redirect_uri", "http://localhost:53123/callback")
			.param("client_id", clientId)
			.param("code_verifier", verifier));
		assertThat(tokens.path("token_type").asString()).isEqualTo("DPoP");
		JWTClaimsSet access = verify(tokens.path("access_token").asString());
		assertThat(access.getJSONObjectClaim("cnf")).containsEntry("jkt", dpopKey.computeThumbprint().toString());

		// The refresh, with a fresh proof from the same key, is checked against that cnf claim.
		JsonNode refreshed = postJson(post("/oauth2/token").header("DPoP", dpopProof(dpopKey))
			.param("grant_type", "refresh_token")
			.param("refresh_token", tokens.path("refresh_token").asString())
			.param("client_id", clientId));
		assertThat(refreshed.path("token_type").asString()).isEqualTo("DPoP");
		assertThat(verify(refreshed.path("access_token").asString()).getJSONObjectClaim("cnf"))
			.containsEntry("jkt", dpopKey.computeThumbprint().toString());
	}

	/** A DPoP proof (RFC 9449) for a POST to the token endpoint as MockMvc addresses it. */
	static String dpopProof(ECKey key) throws Exception {
		SignedJWT proof = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).type(new JOSEObjectType("dpop+jwt"))
			.jwk(key.toPublicJWK())
			.build(),
				new JWTClaimsSet.Builder().jwtID(java.util.UUID.randomUUID().toString())
					.claim("htm", "POST")
					.claim("htu", "http://localhost/oauth2/token")
					.issueTime(new java.util.Date())
					.build());
		proof.sign(new ECDSASigner(key));
		return proof.serialize();
	}

	@ParameterizedTest
	@ValueSource(strings = { "private_key_jwt", "client_secret_jwt", "tls_client_auth" })
	void registrationRefusesAuthMethodsClientsCouldNeverUse(String method) throws Exception {
		MvcResult result = mvc.perform(post("/oauth2/register").contentType(MediaType.APPLICATION_JSON)
			.content("{\"redirect_uris\":[\"http://localhost:53123/callback\"],\"token_endpoint_auth_method\":\""
					+ method + "\",\"jwks_uri\":\"https://example.com/jwks\"}"))
			.andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(400);
		assertThat(result.getResponse().getContentAsString()).contains("invalid_client_metadata");
	}

	@Test
	void bareClientIdIsOnlyEnoughForRefreshAtTheTokenEndpoint() throws Exception {
		String clientId = register("http://localhost:53123/callback", "none", null, 201).path("client_id").asString();

		for (String endpoint : List.of("/oauth2/revoke", "/oauth2/introspect")) {
			MvcResult result = mvc.perform(post(endpoint).param("token", "anything")
				.param("client_id", clientId)
				.param("grant_type", "refresh_token")).andReturn();
			assertThat(result.getResponse().getStatus()).as(endpoint).isEqualTo(401);
		}
	}

	@Test
	void pushedAuthorizationRequestsFollowTheAuthorizeRules() throws Exception {
		JsonNode client = register("http://localhost:30976/oauth/callback", "client_secret_post", null, 201);
		String clientId = client.path("client_id").asString();
		String secret = client.path("client_secret").asString();

		MvcResult otherResource = mvc.perform(par(clientId, secret, "http://other.example/mcp", "jobs:read")).andReturn();
		assertThat(otherResource.getResponse().getStatus()).isEqualTo(400);
		assertThat(otherResource.getResponse().getContentAsString()).contains("invalid_target");

		MvcResult oidcScopes = mvc.perform(par(clientId, secret, RESOURCE, "openid jobs:read")).andReturn();
		assertThat(oidcScopes.getResponse().getStatus()).as(oidcScopes.getResponse().getContentAsString()).isEqualTo(201); // filtered to jobs:read, not invalid_scope
	}

	static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder par(String clientId,
			String secret, String resource, String scope) throws Exception {
		return post("/oauth2/par").param("client_id", clientId)
			.param("client_secret", secret)
			.param("response_type", "code")
			.param("redirect_uri", "http://localhost:30976/oauth/callback")
			.param("code_challenge", challenge(verifier()))
			.param("code_challenge_method", "S256")
			.param("resource", resource)
			.param("scope", scope);
	}

	// --- helpers -----------------------------------------------------------------------------------

	/** Authorizes as the logged-in GitHub user, approves all scopes, and returns the code. */
	String approve(String clientId, String redirect, String codeChallenge) throws Exception {
		return approve(clientId, redirect, codeChallenge, gitHubUser());
	}

	String approve(String clientId, String redirect, String codeChallenge, RequestPostProcessor user) throws Exception {
		String page = mvc.perform(authorizeRequest(clientId, redirect, codeChallenge, RESOURCE, null).with(user))
			.andReturn()
			.getResponse()
			.getContentAsString();
		String location = mvc.perform(post("/oauth2/authorize").param("client_id", clientId)
			.param("state", consentState(page))
			.param("scope", "jobs:read")
			.param("scope", "jobs:write")
			.param("scope", "jobs:trigger")
			.with(user)).andReturn().getResponse().getRedirectedUrl();
		return queryParam(location, "code");
	}

	/**
	 * The allowlisted GitHub user as {@link AllowlistedGitHubUserService} leaves it, made from a realistic
	 * GitHub profile, so the flow stores and reads back exactly what a real login would.
	 */
	static RequestPostProcessor gitHubUser() {
		return gitHubUser(1);
	}

	static RequestPostProcessor gitHubUser(long id) {
		return oauth2Login().oauth2User(new AllowlistedGitHubUserService(
				request -> AllowlistedGitHubUserServiceTest.gitHubUser(id, "octo"), Set.of(id))
			.loadUser(null));
	}

	JsonNode register(String redirectUri, String authMethod, String scope, int expectedStatus) throws Exception {
		String scopeField = scope == null ? "" : ",\"scope\":\"" + scope + "\"";
		MvcResult result = mvc.perform(post("/oauth2/register").contentType(MediaType.APPLICATION_JSON).content("""
				{"redirect_uris":["%s"],"token_endpoint_auth_method":"%s","grant_types":["authorization_code","refresh_token"],\
				"response_types":["code"],"client_name":"test"%s}""".formatted(redirectUri, authMethod, scopeField)))
			.andReturn();
		assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(expectedStatus);
		return json.readTree(result.getResponse().getContentAsString());
	}

	static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder authorizeRequest(String clientId,
			String redirectUri, String codeChallenge, String resource, String scope) {
		var request = get("/oauth2/authorize").queryParam("response_type", "code")
			.queryParam("client_id", clientId)
			.queryParam("redirect_uri", redirectUri)
			.queryParam("state", "client-state")
			.queryParam("resource", resource);
		if (codeChallenge != null) {
			request.queryParam("code_challenge", codeChallenge).queryParam("code_challenge_method", "S256");
		}
		if (scope != null) {
			request.queryParam("scope", scope);
		}
		return request;
	}

	JsonNode getJson(String path) throws Exception {
		return json.readTree(mvc.perform(get(path)).andReturn().getResponse().getContentAsString());
	}

	JsonNode postJson(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request) throws Exception {
		MvcResult result = mvc.perform(request).andReturn();
		assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
		return json.readTree(result.getResponse().getContentAsString());
	}

	/** Checks the signature against the server's published JWK set, then returns the claims. */
	JWTClaimsSet verify(String token) throws Exception {
		JWKSet keys = JWKSet.parse(mvc.perform(get("/oauth2/jwks")).andReturn().getResponse().getContentAsString());
		SignedJWT jwt = SignedJWT.parse(token);
		RSAKey key = (RSAKey) keys.getKeyByKeyId(jwt.getHeader().getKeyID());
		assertThat(jwt.verify(new RSASSAVerifier(key))).isTrue();
		return jwt.getJWTClaimsSet();
	}

	static List<String> scopes(JWTClaimsSet claims) throws Exception {
		Object scope = claims.getClaim("scope");
		return scope instanceof String s ? List.of(s.split(" ")) : claims.getStringListClaim("scope");
	}

	static String consentState(String page) {
		Matcher matcher = Pattern.compile("name=\"state\"\\s+value=\"([^\"]+)\"").matcher(page);
		assertThat(matcher.find()).as("state on consent page").isTrue();
		return matcher.group(1);
	}

	static String queryParam(String url, String name) {
		return UriComponentsBuilder.fromUri(URI.create(url)).build().getQueryParams().getFirst(name);
	}

	static List<String> strings(JsonNode array) {
		return array.valueStream().map(JsonNode::asString).toList();
	}

	static String verifier() {
		byte[] bytes = new byte[32];
		new SecureRandom().nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	static String challenge(String verifier) throws Exception {
		byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
		return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
	}

}
