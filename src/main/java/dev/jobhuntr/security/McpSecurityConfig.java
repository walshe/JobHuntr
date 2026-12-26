package dev.jobhuntr.security;

import java.util.Arrays;
import java.util.List;

import dev.jobhuntr.mcp.ToolGroup;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springaicommunity.mcp.security.server.config.McpServerOAuth2Configurer;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Security for the MCP endpoint (mcp-oauth change, design D2). Spring Security is on the classpath for
 * the optional OAuth mode, and once it is there Spring Boot secures everything by default. So each mode
 * has an explicit filter chain, chosen by {@code jobhuntr.mcp.auth.enabled}. Only for servlet web
 * applications: contexts without a web server (some tests) have no {@code /mcp} and no
 * {@code HttpSecurity}.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(McpAuthProperties.class)
class McpSecurityConfig {

	private static final Logger log = LoggerFactory.getLogger(McpSecurityConfig.class);

	/** The scopes tools are grouped into (design D4), advertised in the resource metadata. */
	static final List<String> SCOPES = Arrays.stream(ToolGroup.Group.values()).map(ToolGroup.Group::scope).toList();

	/**
	 * The DPoP proof algorithms Spring's verifier accepts (RSA and EC keys; the same list its DPoP
	 * challenge sends as {@code algs}), advertised in the resource metadata.
	 */
	static final List<String> DPOP_ALGORITHMS = List.of("RS256", "RS384", "RS512", "PS256", "PS384", "PS512", "ES256",
			"ES384", "ES512");

	private final McpAuthProperties properties;

	McpSecurityConfig(McpAuthProperties properties) {
		this.properties = properties;
	}

	/**
	 * The one filter chain, for whichever mode is on. The mode comes from the bound {@link McpAuthProperties#isEnabled()}, the same
	 * value the startup line reports, rather than a {@code @ConditionalOnProperty} string match: Spring
	 * binds {@code 0}, {@code no} and {@code off} to false, which a {@code havingValue="false"} condition
	 * would not, leaving Boot's default lock-everything chain in place.
	 */
	@Bean
	SecurityFilterChain mcpSecurity(HttpSecurity http) throws Exception {
		return properties.isEnabled() ? oauthMode(http, properties) : offMode(http);
	}

	/**
	 * OAuth mode: JobHuntr is an OAuth resource server (mcp-authorization spec). Every request needs a
	 * valid bearer token. The library's configurer adds Protected Resource Metadata at both
	 * {@code /.well-known/oauth-protected-resource} and {@code .../mcp}, and the {@code 401} challenge whose
	 * {@code WWW-Authenticate} header points at it. Token checks are ours ({@link McpJwtDecoder}).
	 */
	private static SecurityFilterChain oauthMode(HttpSecurity http, McpAuthProperties properties) throws Exception {
		String issuer = properties.getIssuer();
		String resource = properties.getResource();
		return http.authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
			.with(McpServerOAuth2Configurer.mcpServerOAuth2(), mcp -> mcp.authorizationServer(issuer)
				.resourcePath("/mcp")
				.jwtDecoder(new McpJwtDecoder(issuer, resource))
				// Off because McpJwtDecoder already checks aud, against the configured resource rather than
				// one built from the request's Host header.
				.validateAudienceClaim(false)
				// Bind each MCP session to the token's subject when it starts; a request on that session
				// with another subject's token gets 403 (MCP security best practices, session hijacking).
				.sessionBinding(Customizer.withDefaults())
				// Replaces the library's default metadata, so it names the authorization server itself.
				.protectedResourceMetadataCustomizer(metadata -> metadata.resource(resource)
					.authorizationServers(servers -> {
						servers.clear();
						servers.add(issuer);
					})
					.resourceName("JobHuntr")
					// Clients choose what to ask for from this list. Without it Claude Code asked for no
					// scope at all (spike finding 7).
					.scopes(scopes -> {
						scopes.clear();
						scopes.addAll(SCOPES);
					})
					// Spring's default claims certificate-bound tokens, which this server doesn't use.
					.tlsClientCertificateBoundAccessTokens(false)
					// DPoP-bound tokens are accepted (below); say which proof algorithms (RFC 9728).
					.claim("dpop_signing_alg_values_supported", DPOP_ALGORITHMS)))
			// Accept DPoP-bound tokens (Authorization: DPoP plus a proof), which the auth server issues to
			// clients that send a DPoP proof. Off by default in Spring; without it /mcp answers 401. A failed
			// DPoP request gets Spring's DPoP challenge, to which we add resource_metadata as the Bearer
			// challenge has.
			.oauth2ResourceServer(resourceServer -> resourceServer
				.dPoP(dPoP -> dPoP.authenticationFailureHandler(new DPoPResourceMetadataFailureHandler("/mcp"))))
			.csrf(AbstractHttpConfigurer::disable) // bearer tokens only, no cookies
			.httpBasic(AbstractHttpConfigurer::disable)
			.formLogin(AbstractHttpConfigurer::disable)
			.logout(AbstractHttpConfigurer::disable)
			.requestCache(AbstractHttpConfigurer::disable)
			.sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.build();
	}

	/**
	 * Off mode (the default): behave as if Spring Security were absent. Every request is permitted; no
	 * CSRF token, login form, HTTP Basic challenge, logout endpoint or session. The server stays bound to
	 * 127.0.0.1, which is the only protection in this mode.
	 */
	private static SecurityFilterChain offMode(HttpSecurity http) throws Exception {
		return http.authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
			.csrf(AbstractHttpConfigurer::disable)
			.httpBasic(AbstractHttpConfigurer::disable)
			.formLogin(AbstractHttpConfigurer::disable)
			.logout(AbstractHttpConfigurer::disable)
			.requestCache(AbstractHttpConfigurer::disable)
			.sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.build();
	}

	/** Scope checks on MCP handlers; a no-op unless auth is on, read from the same bound switch. */
	@Bean
	McpScopeAspect mcpScopeAspect() {
		return new McpScopeAspect(properties);
	}

	@EventListener(ApplicationReadyEvent.class)
	void logMode() {
		log.info(describe(properties));
	}

	/** The startup line naming the auth mode (mcp-surface spec, "Mode is logged at startup"). */
	static String describe(McpAuthProperties properties) {
		return properties.isEnabled() ? "MCP authentication: OAuth (issuer " + properties.getIssuer() + ")"
				: "MCP authentication: off (loopback only)";
	}

}
