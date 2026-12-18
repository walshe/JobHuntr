package dev.jobhuntr.authserver;

import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The pure rules: job scope filtering (design D8) and loopback redirect URIs. */
class RulesTest {

	@Test
	void jobScopesAreKeptAndOthersDropped() {
		assertThat(JobScopes.filter(List.of("jobs:read", "openid"))).containsExactly("jobs:read");
		assertThat(JobScopes.filter(List.of("jobs:trigger", "jobs:read"))).containsExactly("jobs:read", "jobs:trigger");
	}

	@Test
	void nothingUsableMeansAllThree() {
		assertThat(JobScopes.filter(List.of())).containsExactly("jobs:read", "jobs:write", "jobs:trigger");
		assertThat(JobScopes.filter(List.of("openid", "email", "profile"))).containsExactly("jobs:read", "jobs:write",
				"jobs:trigger");
	}

	@Test
	void nothingUsableMeansTheClientsRegisteredJobScopes() {
		assertThat(JobScopes.filter(List.of(), List.of("jobs:read"))).containsExactly("jobs:read");
		assertThat(JobScopes.filter(List.of("openid"), List.of("jobs:trigger", "openid"))).containsExactly("jobs:trigger");
		assertThat(JobScopes.filter(List.of(), List.of())).containsExactly("jobs:read", "jobs:write", "jobs:trigger");
		assertThat(JobScopes.filter(List.of("jobs:write"), List.of("jobs:read"))).containsExactly("jobs:write"); // validator refuses it
	}

	@ParameterizedTest
	@ValueSource(strings = { "http://localhost:53123/callback", "http://127.0.0.1:30976/oauth/callback",
			"http://localhost/callback", "http://LOCALHOST:1/x" })
	void loopbackRedirectsAccepted(String uri) {
		assertThat(ClientRegistrationRules.isLoopback(uri)).isTrue();
	}

	@ParameterizedTest
	@ValueSource(strings = { "https://example.com/callback", "http://evil.example/callback", "https://localhost/callback",
			"http://localhost.evil.example/callback", "http://user@localhost/callback", "http://localhost/cb#frag",
			"myapp://callback", "not a uri" })
	void otherRedirectsRefused(String uri) {
		assertThat(ClientRegistrationRules.isLoopback(uri)).isFalse();
	}

}
