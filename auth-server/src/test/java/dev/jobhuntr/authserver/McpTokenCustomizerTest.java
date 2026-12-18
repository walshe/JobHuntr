package dev.jobhuntr.authserver;

import java.time.Instant;
import java.util.Set;

import org.junit.jupiter.api.Test;

import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Access token shaping, and the allowlist check on refresh (design D5, D7). */
class McpTokenCustomizerTest {

	static final String RESOURCE = "http://127.0.0.1:8080/mcp";

	final RegisteredClient client = RegisteredClient.withId("1")
		.clientId("claude-code")
		.clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
		.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
		.redirectUri("http://localhost/callback")
		.build();

	JwtEncodingContext refresh(String subject, JwtClaimsSet.Builder claims) {
		return JwtEncodingContext.with(JwsHeader.with(SignatureAlgorithm.RS256), claims)
			.registeredClient(client)
			.principal(new TestingAuthenticationToken(subject, null))
			.tokenType(OAuth2TokenType.ACCESS_TOKEN)
			.authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
			.authorizedScopes(Set.of("jobs:read"))
			.build();
	}

	@Test
	void allowedSubjectGetsTheMcpAudience() {
		JwtClaimsSet.Builder claims = JwtClaimsSet.builder().subject("github:1").issuedAt(Instant.now());

		new McpTokenCustomizer(RESOURCE, Set.of(1L)).customize(refresh("github:1", claims));

		assertThat(claims.build().getAudience()).containsExactly(RESOURCE);
	}

	@Test
	void refreshForAnAccountTakenOffTheAllowlistIsRefused() {
		var customizer = new McpTokenCustomizer(RESOURCE, Set.of(1L));

		assertThatThrownBy(() -> customizer.customize(refresh("github:2", JwtClaimsSet.builder())))
			.isInstanceOf(OAuth2AuthenticationException.class)
			.extracting(ex -> ((OAuth2AuthenticationException) ex).getError().getErrorCode())
			.isEqualTo("invalid_grant");
	}

}
