package dev.jobhuntr.security;

import java.io.IOException;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.web.DPoPAuthenticationEntryPoint;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.util.UrlUtils;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Answers a failed DPoP request (an expired or invalid DPoP-bound token, or a bad proof) with Spring's
 * DPoP challenge plus {@code resource_metadata} (RFC 9728), as the Bearer challenge already has. Spring's
 * own DPoP entry point leaves it out, and without it a client following the MCP authorization spec can't
 * find the authorization server to log in again (mcp-authorization spec, "Bearer token challenge").
 */
final class DPoPResourceMetadataFailureHandler implements AuthenticationFailureHandler {

	private final DPoPAuthenticationEntryPoint delegate = new DPoPAuthenticationEntryPoint();

	private final String resourcePath;

	/** @param resourcePath the protected resource's path, e.g. {@code /mcp} */
	DPoPResourceMetadataFailureHandler(String resourcePath) {
		this.resourcePath = resourcePath;
	}

	@Override
	public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
			AuthenticationException exception) throws IOException, ServletException {
		this.delegate.commence(request, response, exception);
		String challenge = response.getHeader(HttpHeaders.WWW_AUTHENTICATE);
		String metadata = "resource_metadata=\"" + metadataUrl(request) + "\"";
		response.setHeader(HttpHeaders.WWW_AUTHENTICATE,
				challenge == null || challenge.isBlank() ? "DPoP " + metadata
						: challenge.equalsIgnoreCase("DPoP") ? challenge + " " + metadata : challenge + ", " + metadata);
	}

	/** Same URL as the Bearer challenge: this request's scheme, host and port, plus the metadata path. */
	private String metadataUrl(HttpServletRequest request) {
		return UriComponentsBuilder.fromUriString(UrlUtils.buildFullRequestUrl(request))
			.replacePath(request.getContextPath() + "/.well-known/oauth-protected-resource" + this.resourcePath)
			.replaceQuery(null)
			.fragment(null)
			.toUriString();
	}

}
