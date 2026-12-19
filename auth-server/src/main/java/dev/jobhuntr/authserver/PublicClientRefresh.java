package dev.jobhuntr.authserver;

import java.time.Instant;
import java.util.Base64;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.keygen.Base64StringKeyGenerator;
import org.springframework.security.crypto.keygen.StringKeyGenerator;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.security.web.authentication.AuthenticationConverter;

/**
 * Refresh tokens for public clients such as Claude Code (design D6), which Spring's authorization server
 * doesn't do by default: its refresh token generator skips public clients, and it authenticates a public
 * client only by a PKCE verifier, which a refresh request doesn't carry. Without this, Claude Code would
 * reopen the browser every hour.
 * <p>
 * OAuth 2.1 allows refresh tokens for public clients when they rotate. Ours do: each client is registered
 * with {@code reuseRefreshTokens(false)}, so every refresh returns a new refresh token and the old one
 * stops working.
 */
final class PublicClientRefresh {

	private static final String REFRESH_TOKEN = AuthorizationGrantType.REFRESH_TOKEN.getValue();

	private PublicClientRefresh() {
	}

	/** Issues a refresh token whenever asked; the code grant asks only for clients with the refresh grant. */
	static OAuth2TokenGenerator<OAuth2RefreshToken> refreshTokenGenerator() {
		StringKeyGenerator keys = new Base64StringKeyGenerator(Base64.getUrlEncoder().withoutPadding(), 96);
		return context -> {
			if (!OAuth2TokenType.REFRESH_TOKEN.equals(context.getTokenType())) {
				return null;
			}
			Instant now = Instant.now();
			return new OAuth2RefreshToken(keys.generateKey(), now,
					now.plus(refreshTimeToLive(context)));
		};
	}

	private static java.time.Duration refreshTimeToLive(OAuth2TokenContext context) {
		return context.getRegisteredClient().getTokenSettings().getRefreshTokenTimeToLive();
	}

	/**
	 * Recognises a public client's refresh request: a POST to the token endpoint with
	 * {@code grant_type=refresh_token}, a single {@code client_id} and no other client credential. Anything
	 * else is left to Spring's converters, which is what keeps the PKCE check on code exchanges. The path
	 * matters: client authentication also guards revocation, introspection and pushed authorization
	 * requests, where a {@code grant_type} parameter must not let a bare {@code client_id} through.
	 */
	static AuthenticationConverter converter(String tokenEndpoint) {
		return request -> isTokenEndpoint(request, tokenEndpoint) && isPublicRefresh(request) ? new OAuth2ClientAuthenticationToken(
				request.getParameter(OAuth2ParameterNames.CLIENT_ID), ClientAuthenticationMethod.NONE, null,
				// The request's own grant type, so the provider's check below is independent of this one.
				Map.of(OAuth2ParameterNames.GRANT_TYPE, request.getParameter(OAuth2ParameterNames.GRANT_TYPE))) : null;
	}

	private static boolean isTokenEndpoint(HttpServletRequest request, String tokenEndpoint) {
		return request.getRequestURI().equals(request.getContextPath() + tokenEndpoint);
	}

	private static boolean isPublicRefresh(HttpServletRequest request) {
		String[] clientIds = request.getParameterValues(OAuth2ParameterNames.CLIENT_ID);
		return "POST".equals(request.getMethod())
				&& REFRESH_TOKEN.equals(request.getParameter(OAuth2ParameterNames.GRANT_TYPE))
				&& request.getHeader(HttpHeaders.AUTHORIZATION) == null
				&& request.getParameter(OAuth2ParameterNames.CLIENT_SECRET) == null
				&& request.getParameter("client_assertion") == null
				&& request.getParameter("code_verifier") == null && clientIds != null && clientIds.length == 1
				&& !clientIds[0].isBlank();
	}

	/**
	 * Authenticates what {@link #converter()} produced, and nothing else: the client must be registered as
	 * public ({@code none}) with the refresh grant. Whether the refresh token is valid, unexpired and this
	 * client's is then checked by Spring's refresh token provider as usual.
	 */
	static AuthenticationProvider provider(RegisteredClientRepository clients) {
		return new AuthenticationProvider() {

			@Override
			public Authentication authenticate(Authentication authentication) {
				OAuth2ClientAuthenticationToken request = (OAuth2ClientAuthenticationToken) authentication;
				if (!ClientAuthenticationMethod.NONE.equals(request.getClientAuthenticationMethod())
						|| !REFRESH_TOKEN.equals(request.getAdditionalParameters().get(OAuth2ParameterNames.GRANT_TYPE))
						|| request.getAdditionalParameters().containsKey("code_verifier")) {
					return null; // not ours: a code exchange or a confidential client
				}
				RegisteredClient client = clients.findByClientId((String) request.getPrincipal());
				if (client == null || !client.getClientAuthenticationMethods().contains(ClientAuthenticationMethod.NONE)
						|| !client.getAuthorizationGrantTypes().contains(AuthorizationGrantType.REFRESH_TOKEN)) {
					throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_CLIENT));
				}
				return new OAuth2ClientAuthenticationToken(client, ClientAuthenticationMethod.NONE, null);
			}

			@Override
			public boolean supports(Class<?> authentication) {
				return OAuth2ClientAuthenticationToken.class.isAssignableFrom(authentication);
			}

		};
	}

}
