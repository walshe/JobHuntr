package dev.jobhuntr.authserver;

import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.springaicommunity.mcp.security.authorizationserver.config.LocalhostWildcardPortValidator;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationContext;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationValidator;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2PushedAuthorizationRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.web.authentication.AuthenticationConverter;

/** Rules for {@code /oauth2/authorize} requests (mcp-authorization spec, "Authorization code flow with PKCE"). */
final class AuthorizationRequestRules {

	private AuthorizationRequestRules() {
	}

	/**
	 * Spring's checks (grant type, scope, PKCE code challenge, prompt) with two changes: a
	 * {@code localhost} redirect may use any port (clients pick a fresh one per login), and a
	 * {@code resource} other than JobHuntr's MCP URL is refused with {@code invalid_target} (RFC 8707).
	 */
	static Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> validator(String resource) {
		return OAuth2AuthorizationCodeRequestAuthenticationValidator.DEFAULT_AUTHORIZATION_GRANT_TYPE_VALIDATOR
			.andThen(new LocalhostWildcardPortValidator())
			.andThen(OAuth2AuthorizationCodeRequestAuthenticationValidator.DEFAULT_SCOPE_VALIDATOR)
			.andThen(OAuth2AuthorizationCodeRequestAuthenticationValidator.DEFAULT_CODE_CHALLENGE_VALIDATOR)
			.andThen(OAuth2AuthorizationCodeRequestAuthenticationValidator.DEFAULT_PROMPT_VALIDATOR)
			.andThen(context -> requireResource(context, resource));
	}

	private static void requireResource(OAuth2AuthorizationCodeRequestAuthenticationContext context, String resource) {
		OAuth2AuthorizationCodeRequestAuthenticationToken request = context.getAuthentication();
		Object requested = request.getAdditionalParameters().get("resource");
		if (requested instanceof String[] values && values.length == 1) {
			requested = values[0];
		}
		if (requested != null && !resource.equals(requested)) {
			throw new OAuth2AuthorizationCodeRequestAuthenticationException(new OAuth2Error("invalid_target",
					"This server only issues tokens for " + resource, null), request);
		}
	}

	/**
	 * Wraps Spring's authorization request converter so the request carries job scopes only: unknown
	 * scopes are dropped, and none means all the job scopes the client registered for (all three for a
	 * client that registered with none, see {@link JobScopes#filter}). The scope validator then checks the
	 * result against the client's registered scopes.
	 */
	static AuthenticationConverter jobScopesOnly(AuthenticationConverter delegate, RegisteredClientRepository clients) {
		return httpRequest -> {
			Authentication converted = delegate.convert(httpRequest);
			if (converted instanceof OAuth2AuthorizationCodeRequestAuthenticationToken request) {
				return new OAuth2AuthorizationCodeRequestAuthenticationToken(request.getAuthorizationUri(),
						request.getClientId(), (Authentication) request.getPrincipal(), request.getRedirectUri(),
						request.getState(), jobScopes(request.getScopes(), clients, request.getClientId()),
						additionalParameters(request.getAdditionalParameters()));
			}
			// The same converter returns this type at the pushed authorization request endpoint.
			if (converted instanceof OAuth2PushedAuthorizationRequestAuthenticationToken request) {
				return new OAuth2PushedAuthorizationRequestAuthenticationToken(request.getAuthorizationUri(),
						request.getClientId(), (Authentication) request.getPrincipal(), request.getRedirectUri(),
						request.getState(), jobScopes(request.getScopes(), clients, request.getClientId()),
						additionalParameters(request.getAdditionalParameters()));
			}
			return converted;
		};
	}

	private static Set<String> jobScopes(Set<String> requested, RegisteredClientRepository clients, String clientId) {
		return JobScopes.filter(requested, registeredScopes(clients, clientId));
	}

	private static Set<String> registeredScopes(RegisteredClientRepository clients, String clientId) {
		RegisteredClient client = clientId == null ? null : clients.findByClientId(clientId);
		return client == null ? Set.copyOf(JobScopes.ALL) : client.getScopes(); // unknown client: refused later
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> additionalParameters(Map<?, ?> parameters) {
		return (Map<String, Object>) parameters;
	}

}
