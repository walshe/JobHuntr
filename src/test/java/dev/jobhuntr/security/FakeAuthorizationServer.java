package dev.jobhuntr.security;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * A stand-in authorization server for tests: serves RFC 8414 metadata and a JWK set on 127.0.0.1, and
 * signs tokens with its RSA key. Only what the resource server fetches; no login or token endpoint.
 */
final class FakeAuthorizationServer {

	private final HttpServer server;

	private final RSAKey key;

	FakeAuthorizationServer() {
		this.key = newKey("test-key");
		try {
			this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		String issuer = issuer();
		server.createContext("/.well-known/oauth-authorization-server", exchange -> respond(exchange, """
				{"issuer":"%s","jwks_uri":"%s/jwks","authorization_endpoint":"%s/oauth2/authorize",
				"token_endpoint":"%s/oauth2/token","response_types_supported":["code"],
				"code_challenge_methods_supported":["S256"]}""".formatted(issuer, issuer, issuer, issuer)));
		server.createContext("/jwks", exchange -> respond(exchange, new JWKSet(key.toPublicJWK()).toString()));
		server.start();
	}

	String issuer() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	/** A token signed by this server's key. */
	String token(String issuer, String audience, String scope, Instant expires) {
		return token("github:1", issuer, audience, scope, expires);
	}

	/** A token for a given subject, signed by this server's key. */
	String token(String subject, String issuer, String audience, String scope, Instant expires) {
		return sign(key, subject, issuer, audience, scope, expires);
	}

	/** A token bound to a DPoP key (RFC 9449): {@code cnf.jkt} is that key's thumbprint. */
	String dpopToken(String subject, String issuer, String audience, String scope, Instant expires, String jkt) {
		return sign(key, subject, issuer, audience, scope, expires, Map.of("cnf", Map.of("jkt", jkt)));
	}

	/** A token that looks right but is signed by a key the server never published. */
	static String tokenFromUnknownKey(String issuer, String audience) {
		return sign(newKey("other-key"), "github:1", issuer, audience, "jobs:read", Instant.now().plusSeconds(3600));
	}

	void stop() {
		server.stop(0);
	}

	private static String sign(RSAKey signingKey, String subject, String issuer, String audience, String scope, Instant expires) {
		return sign(signingKey, subject, issuer, audience, scope, expires, Map.of());
	}

	private static String sign(RSAKey signingKey, String subject, String issuer, String audience, String scope,
			Instant expires, Map<String, Object> extraClaims) {
		JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder();
		extraClaims.forEach(builder::claim);
		JWTClaimsSet claims = builder.issuer(issuer)
			.subject(subject)
			.audience(List.of(audience))
			.claim("scope", scope)
			.issueTime(Date.from(Instant.now().minusSeconds(60)))
			.expirationTime(Date.from(expires))
			.build();
		SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.getKeyID()).build(),
				claims);
		try {
			jwt.sign(new RSASSASigner(signingKey));
		}
		catch (JOSEException ex) {
			throw new IllegalStateException(ex);
		}
		return jwt.serialize();
	}

	private static RSAKey newKey(String id) {
		try {
			return new RSAKeyGenerator(2048).keyID(id).generate();
		}
		catch (JOSEException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static void respond(HttpExchange exchange, String json) throws IOException {
		byte[] body = json.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		exchange.sendResponseHeaders(200, body.length);
		exchange.getResponseBody().write(body);
		exchange.close();
	}

}
