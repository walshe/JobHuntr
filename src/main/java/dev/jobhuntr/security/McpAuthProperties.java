package dev.jobhuntr.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code jobhuntr.mcp.auth.*}: the optional OAuth switch for {@code /mcp} (mcp-oauth change, design D2).
 * Off by default, which keeps today's unauthenticated loopback-only behaviour.
 */
@ConfigurationProperties("jobhuntr.mcp.auth")
public class McpAuthProperties {

	/** Require OAuth bearer tokens on {@code /mcp}. Env {@code JOBHUNTR_MCP_AUTH}. */
	private boolean enabled = false;

	/** The authorization server whose tokens are trusted. Env {@code JOBHUNTR_AUTH_ISSUER}. */
	private String issuer = "http://127.0.0.1:9000";

	/** This server's resource identifier: tokens must carry it in {@code aud} (design D5). */
	private String resource = "http://127.0.0.1:8080/mcp";

	public boolean isEnabled() {
		return enabled;
	}

	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	public String getIssuer() {
		return issuer;
	}

	public void setIssuer(String issuer) {
		this.issuer = issuer;
	}

	public String getResource() {
		return resource;
	}

	public void setResource(String resource) {
		this.resource = resource;
	}

}
