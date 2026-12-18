package dev.jobhuntr.authserver;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.oauth2.core.user.OAuth2UserAuthority;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** GitHub login with the ID allowlist (spec, "Login with GitHub"). GitHub itself is stubbed. */
class AllowlistedGitHubUserServiceTest {

	/**
	 * What Spring's {@code DefaultOAuth2UserService} returns for a GitHub login: the whole public profile,
	 * with numbers, booleans and nulls, both as attributes and inside an {@link OAuth2UserAuthority}.
	 */
	static OAuth2User gitHubUser(long id, String login) {
		Map<String, Object> profile = new HashMap<>();
		profile.put("id", id);
		profile.put("login", login);
		profile.put("name", "Someone");
		profile.put("email", "someone@example.com");
		profile.put("bio", null);
		profile.put("site_admin", false);
		profile.put("public_repos", 42);
		profile.put("followers", 7);
		profile.put("created_at", "2011-01-25T18:44:36Z");
		return new DefaultOAuth2User(Set.of(new OAuth2UserAuthority(profile, "id")), profile, "id");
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
		// ...including in the authorities, which are stored with the principal too.
		assertThat(user.getAuthorities()).singleElement().isInstanceOfSatisfying(OAuth2UserAuthority.class,
				authority -> assertThat(authority.getAttributes()).isEqualTo(user.getAttributes()));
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
