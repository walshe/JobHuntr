package dev.jobhuntr.authserver;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code jobhuntr.auth.*}. {@link #validate()} fails startup on a missing or bad setting (design D7). */
@ConfigurationProperties("jobhuntr.auth")
public class AuthServerProperties {

	/** This server's issuer URL; JobHuntr must trust exactly this value. Env {@code JOBHUNTR_AUTH_ISSUER}. */
	private String issuer = "http://127.0.0.1:9000";

	/** The MCP endpoint tokens are for: every access token's {@code aud} (design D5). */
	private String resource = "http://127.0.0.1:8080/mcp";

	/** The RSA signing key (JWK JSON), generated on first start. Env {@code JOBHUNTR_AUTH_KEY_FILE}. */
	private Path keyFile;

	/** Comma-separated numeric GitHub user IDs allowed to log in. Env {@code JOBHUNTR_ALLOWED_GITHUB_IDS}. */
	private String allowedGithubIds = "";

	private final GitHub github = new GitHub();

	/** Fails with a message naming the environment variable to set, instead of a Spring binding error. */
	void validate() {
		require(github.clientId, "JOBHUNTR_GITHUB_CLIENT_ID");
		require(github.clientSecret, "JOBHUNTR_GITHUB_CLIENT_SECRET");
		// An empty allowlist would admit nobody: a mistake, not a policy.
		require(allowedGithubIds, "JOBHUNTR_ALLOWED_GITHUB_IDS");
		allowedIds();
		if (keyFile == null) {
			throw new IllegalStateException("jobhuntr.auth.key-file is not set");
		}
	}

	/** The allowlist as numbers. GitHub user IDs never change; usernames can be renamed and re-registered. */
	Set<Long> allowedIds() {
		try {
			return Arrays.stream(allowedGithubIds.split(","))
				.map(String::trim)
				.filter(id -> !id.isEmpty())
				.map(Long::valueOf)
				.collect(Collectors.toUnmodifiableSet());
		}
		catch (NumberFormatException ex) {
			throw new IllegalStateException("JOBHUNTR_ALLOWED_GITHUB_IDS must be numeric GitHub user IDs separated "
					+ "by commas (find yours with: gh api user --jq .id), got: " + allowedGithubIds, ex);
		}
	}

	private static void require(String value, String env) {
		if (value == null || value.isBlank()) {
			throw new IllegalStateException(env + " is not set. The auth server needs it to start: see .env.example.");
		}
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

	public Path getKeyFile() {
		return keyFile;
	}

	public void setKeyFile(Path keyFile) {
		this.keyFile = keyFile;
	}

	public String getAllowedGithubIds() {
		return allowedGithubIds;
	}

	public void setAllowedGithubIds(String allowedGithubIds) {
		this.allowedGithubIds = allowedGithubIds;
	}

	public GitHub getGithub() {
		return github;
	}

	public static class GitHub {

		private String clientId = "";

		private String clientSecret = "";

		public String getClientId() {
			return clientId;
		}

		public void setClientId(String clientId) {
			this.clientId = clientId;
		}

		public String getClientSecret() {
			return clientSecret;
		}

		public void setClientSecret(String clientSecret) {
			this.clientSecret = clientSecret;
		}

	}

}
