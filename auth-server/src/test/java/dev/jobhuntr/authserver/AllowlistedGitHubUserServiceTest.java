package dev.jobhuntr.authserver;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.oauth2.core.user.OAuth2User;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** GitHub login with the ID allowlist (spec, "Login with GitHub"). GitHub itself is stubbed. */
class AllowlistedGitHubUserServiceTest {

	static OAuth2User gitHubUser(long id, String login) {
		return new DefaultOAuth2User(List.of(new SimpleGrantedAuthority("OAUTH2_USER")),
				Map.of("id", id, "login", login, "email", "someone@example.com", "name", "Someone"), "id");
	}

	@Test
	void allowlistedAccountBecomesGithubSubject() {
		var service = new AllowlistedGitHubUserService(request -> gitHubUser(1, "octo"), Set.of(1L));

		OAuth2User user = service.loadUser(null);

		assertThat(user.getName()).isEqualTo("github:1");
		// Only what tokens and logs need is kept; the rest of the GitHub profile is not stored.
		assertThat(user.getAttributes()).containsOnlyKeys("sub", "id", "login")
			.containsEntry("id", "1")
			.containsEntry("login", "octo");
	}

	@Test
	void otherAccountIsRefused() {
		var service = new AllowlistedGitHubUserService(request -> gitHubUser(2, "stranger"), Set.of(1L));

		assertThatThrownBy(() -> service.loadUser(null)).isInstanceOf(OAuth2AuthenticationException.class)
			.hasMessageContaining("not allowed")
			.extracting(ex -> ((OAuth2AuthenticationException) ex).getError().getErrorCode())
			.isEqualTo("access_denied");
	}

}
