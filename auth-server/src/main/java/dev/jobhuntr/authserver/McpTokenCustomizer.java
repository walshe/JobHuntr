package dev.jobhuntr.authserver;

import java.text.ParseException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWK;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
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
 * <li>A client that sends a DPoP proof gets a token bound to its key ({@code cnf.jkt}, RFC 9449), as
 * Spring's default token generator would do. Our generator replaces that one (for public-client refresh
 * tokens), so the claim is added here; without it, the client's DPoP refresh fails.</li>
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

	@SuppressWarnings("unchecked")
	private static String thumbprint(Jwt proof) {
		try {
			Object jwk = proof.getHeaders().get("jwk");
			return JWK.parse(new HashMap<>((Map<String, Object>) jwk)).computeThumbprint().toString();
		}
		catch (ParseException | JOSEException | ClassCastException | NullPointerException ex) {
			throw new OAuth2AuthenticationException(new OAuth2Error("invalid_dpop_proof",
					"The DPoP proof's jwk header is missing or invalid.", null));
		}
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
		if (context.get(OAuth2TokenContext.DPOP_PROOF_KEY) instanceof Jwt proof) {
			// A mutable map: the claims are stored as JSON and read back on refresh (see below).
			Map<String, Object> confirmation = new HashMap<>();
			confirmation.put("jkt", thumbprint(proof));
			context.getClaims().claim("cnf", confirmation);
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
