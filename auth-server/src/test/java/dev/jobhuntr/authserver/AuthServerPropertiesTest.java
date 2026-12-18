package dev.jobhuntr.authserver;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/** Startup refuses missing or bad settings, naming the variable (spec, "GitHub settings missing"). */
class AuthServerPropertiesTest {

	static AuthServerProperties complete() {
		AuthServerProperties properties = new AuthServerProperties();
		properties.getGithub().setClientId("id");
		properties.getGithub().setClientSecret("secret");
		properties.setAllowedGithubIds("1, 2");
		properties.setKeyFile(Path.of("jwk.json"));
		return properties;
	}

	@Test
	void completeSettingsPass() {
		AuthServerProperties properties = complete();
		properties.validate();
		assertThat(properties.allowedIds()).containsExactlyInAnyOrder(1L, 2L);
	}

	@Test
	void eachMissingSettingIsNamed() {
		AuthServerProperties noId = complete();
		noId.getGithub().setClientId("");
		assertThatIllegalStateException().isThrownBy(noId::validate).withMessageContaining("JOBHUNTR_GITHUB_CLIENT_ID");

		AuthServerProperties noSecret = complete();
		noSecret.getGithub().setClientSecret(" ");
		assertThatIllegalStateException().isThrownBy(noSecret::validate)
			.withMessageContaining("JOBHUNTR_GITHUB_CLIENT_SECRET");

		AuthServerProperties noAllowlist = complete();
		noAllowlist.setAllowedGithubIds("");
		assertThatIllegalStateException().isThrownBy(noAllowlist::validate)
			.withMessageContaining("JOBHUNTR_ALLOWED_GITHUB_IDS");
	}

	@Test
	void usernamesInTheAllowlistAreRefused() {
		AuthServerProperties properties = complete();
		properties.setAllowedGithubIds("octocat");
		assertThatIllegalStateException().isThrownBy(properties::validate).withMessageContaining("numeric");
	}

}
