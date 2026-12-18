package dev.jobhuntr.authserver;

import java.util.Collections;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;

/**
 * Shapes access tokens for JobHuntr (design D5, D7). The only customiser on the token generator.
 * <ul>
 * <li>{@code aud} is always the MCP URL. A token request's {@code resource} parameter isn't copied:
 * a refresh request may leave it out, and Spring would then fall back to the client ID. The authorize
 * step already refuses any other resource.</li>
 * <li>{@code sub} is the principal name, {@code github:<id>}, set by Spring. A {@code login} claim adds
 * the GitHub username, for logs only.</li>
 * <li>One INFO line per token issued: subject, client and grant, never the token.</li>
 * </ul>
 */
final class McpTokenCustomizer implements OAuth2TokenCustomizer<JwtEncodingContext> {

	private static final Logger log = LoggerFactory.getLogger(McpTokenCustomizer.class);

	private final String resource;

	McpTokenCustomizer(String resource) {
		this.resource = resource;
	}

	@Override
	public void customize(JwtEncodingContext context) {
		if (!OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
			return;
		}
		// singletonList, as Spring's own default: the claims are stored as JSON with each authorization, and
		// Spring Security's Jackson allowlist won't read List.of(...) back on refresh.
		context.getClaims().audience(Collections.singletonList(resource));
		Authentication principal = context.getPrincipal();
		if (principal instanceof OAuth2AuthenticationToken login
				&& login.getPrincipal().getAttribute("login") instanceof String username) {
			context.getClaims().claim("login", username);
		}
		log.info("Issued access token for {} to client {} ({}, scopes {})", principal.getName(),
				context.getRegisteredClient().getClientId(), context.getAuthorizationGrantType().getValue(),
				context.getAuthorizedScopes());
	}

}
