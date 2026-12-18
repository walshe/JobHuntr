package dev.jobhuntr.authserver;

import java.util.Collections;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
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
 * <li>The subject must still be on the allowlist. Login checks it once; this checks it again on every
 * code exchange and refresh, so taking an ID off {@code JOBHUNTR_ALLOWED_GITHUB_IDS} (and restarting)
 * cuts that account off at its next refresh, within an hour, instead of never.</li>
 * <li>One INFO line per token issued: subject, client and grant, never the token.</li>
 * </ul>
 */
final class McpTokenCustomizer implements OAuth2TokenCustomizer<JwtEncodingContext> {

	private static final Logger log = LoggerFactory.getLogger(McpTokenCustomizer.class);

	private final String resource;

	private final Set<String> allowedSubjects;

	McpTokenCustomizer(String resource, Set<Long> allowedGitHubIds) {
		this.resource = resource;
		this.allowedSubjects = allowedGitHubIds.stream()
			.map(AllowlistedGitHubUserService::subject)
			.collect(Collectors.toUnmodifiableSet());
	}

	@Override
	public void customize(JwtEncodingContext context) {
		if (!OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
			return;
		}
		Authentication principal = context.getPrincipal();
		if (!allowedSubjects.contains(principal.getName())) {
			log.info("Refused a token for {} to client {} ({}): not in JOBHUNTR_ALLOWED_GITHUB_IDS", principal.getName(),
					context.getRegisteredClient().getClientId(), context.getAuthorizationGrantType().getValue());
			throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT,
					"This account is no longer allowed to use JobHuntr.", null));
		}
		// singletonList, as Spring's own default: the claims are stored as JSON with each authorization, and
		// Spring Security's Jackson allowlist won't read List.of(...) back on refresh.
		context.getClaims().audience(Collections.singletonList(resource));
		if (principal instanceof OAuth2AuthenticationToken login
				&& login.getPrincipal().getAttribute("login") instanceof String username) {
			context.getClaims().claim("login", username);
		}
		log.info("Issued access token for {} to client {} ({}, scopes {})", principal.getName(),
				context.getRegisteredClient().getClientId(), context.getAuthorizationGrantType().getValue(),
				context.getAuthorizedScopes());
	}

}
