package dev.jobhuntr.security;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoderInitializationException;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.SupplierJwtDecoder;

/**
 * Validates MCP bearer tokens (mcp-authorization spec, "Token validation").
 * <ul>
 * <li><b>Lazy issuer (design D3).</b> The issuer's metadata and keys are fetched on the first token, not
 * at startup, so JobHuntr starts and ingests while the authorization server is down. A failed fetch is
 * retried on the next token. The library's own issuer path resolves at startup (spike finding 2).</li>
 * <li><b>Checks:</b> signature from the issuer's JWK set, {@code iss}, expiry, and {@code aud} containing
 * the configured resource URL (design D5). The audience is the configured URL rather than one derived from
 * the request's Host header, as the library would do, so a forged Host can't change what is accepted.</li>
 * <li><b>Always 401.</b> If the token can't be checked because the issuer is unreachable, the failure is
 * reported as a bad token (401) rather than a server error (500).</li>
 * </ul>
 */
final class McpJwtDecoder implements JwtDecoder {

	private static final Logger log = LoggerFactory.getLogger(McpJwtDecoder.class);

	private final JwtDecoder delegate;

	McpJwtDecoder(String issuer, String resource) {
		this.delegate = new SupplierJwtDecoder(() -> {
			NimbusJwtDecoder decoder = NimbusJwtDecoder.withIssuerLocation(issuer).build();
			decoder.setJwtValidator(
					new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer), audience(resource)));
			return decoder;
		});
	}

	@Override
	public Jwt decode(String token) throws JwtException {
		try {
			return this.delegate.decode(token);
		}
		catch (BadJwtException ex) {
			throw ex; // invalid signature, expired, wrong iss or aud: already a 401
		}
		catch (JwtException | JwtDecoderInitializationException ex) {
			log.warn("Cannot validate MCP bearer token, is the authorization server running? {}", ex.getMessage());
			throw new BadJwtException("The token cannot be validated: the authorization server is unreachable", ex);
		}
	}

	static OAuth2TokenValidator<Jwt> audience(String resource) {
		return new JwtClaimValidator<List<String>>(JwtClaimNames.AUD,
				(aud) -> aud != null && aud.contains(resource));
	}

}
