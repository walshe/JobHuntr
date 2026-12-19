package dev.jobhuntr.authserver;

import java.util.Set;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.springaicommunity.mcp.security.authorizationserver.config.McpAuthorizationServerConfigurer;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientRegistrationAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.client.JdbcRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2PushedAuthorizationRequestAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.authorization.token.DelegatingOAuth2TokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.JwtGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.security.oauth2.server.authorization.web.authentication.OAuth2AuthorizationCodeRequestAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;

/**
 * The authorization server (mcp-authorization spec; design D1, D6, D7, D8). Two filter chains:
 * <ol>
 * <li>The OAuth endpoints: metadata, registration, authorize (with the consent page), token, JWK set.
 * A browser that isn't logged in is sent to GitHub.</li>
 * <li>Everything else, mainly the GitHub login callback.</li>
 * </ol>
 */
@Configuration(proxyBeanMethods = false)
class AuthorizationServerConfig {

	static final String GITHUB_LOGIN = "/oauth2/authorization/github";

	private final AuthServerProperties properties;

	AuthorizationServerConfig(AuthServerProperties properties) {
		properties.validate();
		this.properties = properties;
	}

	@Bean
	@Order(1)
	SecurityFilterChain authorizationServerChain(HttpSecurity http, RegisteredClientRepository clients) throws Exception {
		return http.authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
			.with(McpAuthorizationServerConfigurer.mcpAuthorizationServer(), mcp -> mcp
				.dynamicClientRegistrationValidator(ClientRegistrationRules.validator())
				.authorizationServer(server -> {
					// This chain covers the OAuth endpoints only. The OIDC discovery path is here too so it
					// answers 404 rather than redirecting to a login page: JobHuntr tries it before the
					// OAuth metadata when it looks the issuer up.
					http.securityMatcher(new OrRequestMatcher(server.getEndpointsMatcher(),
							PathPatternRequestMatcher.withDefaults().matcher("/.well-known/openid-configuration")));
					server.addObjectPostProcessor(new ObjectPostProcessor<OAuth2ClientRegistrationAuthenticationProvider>() {
						@Override
						public <O extends OAuth2ClientRegistrationAuthenticationProvider> O postProcess(O provider) {
							provider.setRegisteredClientConverter(ClientRegistrationRules.registeredClientConverter());
							return provider;
						}
					});
					server.authorizationEndpoint(authorize -> authorize
						// Set here, not through the library's authorizationCodeRequestValidator(...): on Spring
						// Security 7.2 the endpoint's own validator setting overrides the library's
						// post-processor, so that one is silently ignored.
						.authorizationCodeRequestAuthenticationValidator(
								AuthorizationRequestRules.validator(properties.getResource()))
						.authorizationRequestConverters(converters -> converters
							.replaceAll(converter -> converter instanceof OAuth2AuthorizationCodeRequestAuthenticationConverter
									? AuthorizationRequestRules.jobScopesOnly(converter, clients) : converter)));
					// Pushed authorization requests (on by default, though not advertised) get the same rules as
					// the authorize endpoint, or a confidential client could push any resource or scope.
					server.pushedAuthorizationRequestEndpoint(par -> par
						.authenticationProviders(providers -> providers.forEach(provider -> {
							if (provider instanceof OAuth2PushedAuthorizationRequestAuthenticationProvider pushed) {
								pushed.setAuthenticationValidator(AuthorizationRequestRules.validator(properties.getResource()));
							}
						}))
						.pushedAuthorizationRequestConverters(converters -> converters
							.replaceAll(converter -> converter instanceof OAuth2AuthorizationCodeRequestAuthenticationConverter
									? AuthorizationRequestRules.jobScopesOnly(converter, clients) : converter)));
					// Public clients (Claude Code) refresh with the refresh token alone; see PublicClientRefresh.
					server.clientAuthentication(clientAuth -> clientAuth
						.authenticationConverters(converters -> converters.add(0,
								PublicClientRefresh.converter(authorizationServerSettings().getTokenEndpoint())))
						.authenticationProviders(providers -> providers.add(0, PublicClientRefresh.provider(clients))));
					server.authorizationServerMetadataEndpoint(endpoint -> endpoint
						.authorizationServerMetadataCustomizer(metadata -> metadata.grantTypes(grants -> {
							grants.clear();
							grants.add("authorization_code");
							grants.add("refresh_token");
						}).scopes(scopes -> {
							scopes.clear();
							scopes.addAll(JobScopes.ALL);
						})
						// Only the client auth methods registration accepts (no JWT or mTLS methods).
						.tokenEndpointAuthenticationMethods(methods -> {
							methods.clear();
							methods.addAll(ClientRegistrationRules.AUTH_METHODS);
						})
						.tokenRevocationEndpointAuthenticationMethods(methods -> {
							methods.clear();
							methods.addAll(ClientRegistrationRules.SECRET_AUTH_METHODS);
						})
						.tokenIntrospectionEndpointAuthenticationMethods(methods -> {
							methods.clear();
							methods.addAll(ClientRegistrationRules.SECRET_AUTH_METHODS);
						})));
				}))
			.exceptionHandling(exceptions -> exceptions
				.defaultAuthenticationEntryPointFor(new LoginUrlAuthenticationEntryPoint(GITHUB_LOGIN), htmlRequests()))
			.build();
	}

	@Bean
	@Order(2)
	SecurityFilterChain loginChain(HttpSecurity http) throws Exception {
		return http.authorizeHttpRequests(requests -> requests.requestMatchers("/error").permitAll().anyRequest().authenticated())
			.oauth2Login(login -> login
				.userInfoEndpoint(userInfo -> userInfo.userService(new AllowlistedGitHubUserService(properties.allowedIds()))))
			.build();
	}

	/**
	 * The GitHub OAuth app. Spelled out rather than taken from Spring's GitHub preset, which always asks for
	 * {@code read:user}: with no scope at all GitHub grants read-only access to public profile data, and the
	 * numeric ID and login are all this server reads (design D7).
	 */
	@Bean
	ClientRegistrationRepository githubClientRegistration() {
		return new InMemoryClientRegistrationRepository(ClientRegistration.withRegistrationId("github")
			.clientId(properties.getGithub().getClientId())
			.clientSecret(properties.getGithub().getClientSecret())
			.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
			.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
			.redirectUri("{baseUrl}/{action}/oauth2/code/{registrationId}")
			.authorizationUri("https://github.com/login/oauth/authorize")
			.tokenUri("https://github.com/login/oauth/access_token")
			.userInfoUri("https://api.github.com/user")
			.userNameAttributeName("id")
			.clientName("GitHub")
			.build());
	}

	@Bean
	RegisteredClientRepository registeredClients(JdbcTemplate jdbc) {
		return new JdbcRegisteredClientRepository(jdbc);
	}

	@Bean
	OAuth2AuthorizationService authorizations(JdbcTemplate jdbc, RegisteredClientRepository clients) {
		return new JdbcOAuth2AuthorizationService(jdbc, clients);
	}

	@Bean
	OAuth2AuthorizationConsentService consents(JdbcTemplate jdbc, RegisteredClientRepository clients) {
		return new JdbcOAuth2AuthorizationConsentService(jdbc, clients);
	}

	@Bean
	JWKSource<SecurityContext> signingKey() {
		return new ImmutableJWKSet<>(new JWKSet(JwkFile.loadOrCreate(properties.getKeyFile())));
	}

	/** A fixed issuer, so it matches what JobHuntr trusts whatever Host a request arrives with. */
	@Bean
	AuthorizationServerSettings authorizationServerSettings() {
		return AuthorizationServerSettings.builder().issuer(properties.getIssuer()).build();
	}

	/**
	 * Access tokens are JWTs shaped by {@link McpTokenCustomizer}; refresh tokens come from
	 * {@link PublicClientRefresh}, so public clients get them too. Built here rather than by the library,
	 * whose extra customisers only add DPoP and mTLS confirmation claims, which this server doesn't use.
	 */
	@Bean
	OAuth2TokenGenerator<OAuth2Token> tokenGenerator(JWKSource<SecurityContext> signingKey) {
		JwtGenerator jwt = new JwtGenerator(new NimbusJwtEncoder(signingKey));
		jwt.setJwtCustomizer(new McpTokenCustomizer(properties.getResource(), properties.allowedIds()));
		return new DelegatingOAuth2TokenGenerator(jwt, PublicClientRefresh.refreshTokenGenerator());
	}

	private static MediaTypeRequestMatcher htmlRequests() {
		MediaTypeRequestMatcher matcher = new MediaTypeRequestMatcher(MediaType.TEXT_HTML);
		matcher.setIgnoredMediaTypes(Set.of(MediaType.ALL));
		return matcher;
	}

}
