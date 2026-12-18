package dev.jobhuntr.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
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

	private final McpAuthProperties properties;

	McpSecurityConfig(McpAuthProperties properties) {
		this.properties = properties;
	}

	/**
	 * The one filter chain. The mode comes from the bound {@link McpAuthProperties#isEnabled()}, the same
	 * value the startup line reports, rather than a {@code @ConditionalOnProperty} string match: Spring
	 * binds {@code 0}, {@code no} and {@code off} to false, which a {@code havingValue="false"} condition
	 * would not, leaving Boot's default lock-everything chain in place.
	 */
	@Bean
	SecurityFilterChain mcpSecurity(HttpSecurity http) throws Exception {
		if (properties.isEnabled()) {
			// Task group 3 replaces this with the OAuth resource-server chain. Until then, refuse to start
			// rather than fall back to Boot's default chain, which would lock every request.
			throw new IllegalStateException("JOBHUNTR_MCP_AUTH=true, but OAuth mode is not implemented yet "
					+ "(mcp-oauth task group 3). Unset it to run with MCP authentication off.");
		}
		return offMode(http);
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
