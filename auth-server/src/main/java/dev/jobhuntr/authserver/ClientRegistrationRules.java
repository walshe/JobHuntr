package dev.jobhuntr.authserver;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.server.authorization.OAuth2ClientRegistration;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientRegistrationAuthenticationContext;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientRegistrationAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.converter.OAuth2ClientRegistrationRegisteredClientConverter;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;

/**
 * What Dynamic Client Registration accepts and what a registered client gets (design D8, from the spike).
 * Spring's open registration rejects any requested scope, which breaks mcp-remote, and accepts any
 * redirect URI. These rules replace both.
 */
final class ClientRegistrationRules {

	private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1");

	/**
	 * How a registered client may authenticate at the token endpoint: no secret (Claude Code) or a secret
	 * this server issues (mcp-remote). Spring also accepts JWT and mTLS methods at registration, but the
	 * client settings below don't carry what those need (a JWK set URL, a signing algorithm, a
	 * certificate), so such a client would register and then never get a token.
	 */
	static final List<String> AUTH_METHODS = List.of(ClientAuthenticationMethod.NONE.getValue(),
			ClientAuthenticationMethod.CLIENT_SECRET_BASIC.getValue(),
			ClientAuthenticationMethod.CLIENT_SECRET_POST.getValue());

	/** {@link #AUTH_METHODS} that carry a secret: the only ones revocation and introspection accept. */
	static final List<String> SECRET_AUTH_METHODS = AUTH_METHODS.subList(1, AUTH_METHODS.size());

	private ClientRegistrationRules() {
	}

	/**
	 * Registration validator: every redirect URI must be {@code http} on {@code localhost} or
	 * {@code 127.0.0.1} (any port, any path, no fragment), and the token endpoint auth method, if given,
	 * one of {@link #AUTH_METHODS} (left out, Spring's default {@code client_secret_basic} applies).
	 * Requested scopes are not checked here; the converter filters them.
	 */
	static Consumer<OAuth2ClientRegistrationAuthenticationContext> validator() {
		return context -> {
			OAuth2ClientRegistrationAuthenticationToken token = context.getAuthentication();
			String authMethod = token.getClientRegistration().getTokenEndpointAuthenticationMethod();
			if (authMethod != null && !AUTH_METHODS.contains(authMethod)) {
				throw new OAuth2AuthenticationException(new OAuth2Error("invalid_client_metadata",
						"token_endpoint_auth_method must be one of " + AUTH_METHODS + ", got " + authMethod, null));
			}
			List<String> redirectUris = token.getClientRegistration().getRedirectUris();
			if (redirectUris == null || redirectUris.isEmpty()) {
				throw invalidRedirect("at least one redirect_uri is required");
			}
			for (String uri : redirectUris) {
				if (!isLoopback(uri)) {
					throw invalidRedirect("redirect_uri must be http://localhost or http://127.0.0.1, got " + uri);
				}
			}
		};
	}

	static boolean isLoopback(String redirectUri) {
		try {
			URI uri = new URI(redirectUri);
			return "http".equals(uri.getScheme()) && uri.getHost() != null
					&& LOOPBACK_HOSTS.contains(uri.getHost().toLowerCase()) && uri.getFragment() == null
					&& uri.getUserInfo() == null;
		}
		catch (URISyntaxException ex) {
			return false;
		}
	}

	/**
	 * Turns a registration into the stored client: Spring's defaults (client ID, a secret when
	 * {@code client_secret_post} or {@code client_secret_basic} is asked for, none for {@code none}), then
	 * our settings on top.
	 */
	static Converter<OAuth2ClientRegistration, RegisteredClient> registeredClientConverter() {
		OAuth2ClientRegistrationRegisteredClientConverter defaults = new OAuth2ClientRegistrationRegisteredClientConverter();
		return registration -> {
			RegisteredClient client = defaults.convert(registration);
			Set<String> scopes = JobScopes.filter(client.getScopes());
			return RegisteredClient.from(client)
				.scopes(s -> {
					s.clear();
					s.addAll(scopes);
				})
				.authorizationGrantTypes(grants -> {
					grants.clear();
					grants.add(AuthorizationGrantType.AUTHORIZATION_CODE);
					grants.add(AuthorizationGrantType.REFRESH_TOKEN);
				})
				// PKCE for every client, secret or not; the user approves scopes on the consent page.
				.clientSettings(ClientSettings.builder().requireProofKey(true).requireAuthorizationConsent(true).build())
				// D6: an hour per access token, 30 days per refresh token, rotated on each use.
				.tokenSettings(TokenSettings.builder()
					.accessTokenTimeToLive(Duration.ofHours(1))
					.refreshTokenTimeToLive(Duration.ofDays(30))
					.reuseRefreshTokens(false)
					.build())
				.build();
		};
	}

	private static OAuth2AuthenticationException invalidRedirect(String description) {
		return new OAuth2AuthenticationException(new OAuth2Error("invalid_redirect_uri", description, null));
	}

}
