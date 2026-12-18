package dev.jobhuntr.authserver;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.oauth2.core.user.OAuth2User;

/**
 * GitHub login with an allowlist of numeric user IDs (mcp-authorization spec, "Login with GitHub";
 * design D7). GitHub's own access token is used by the delegate to read the profile once and is not kept.
 * <p>
 * An admitted user becomes a principal named {@code github:<id>}, which is the {@code sub} of every token.
 * Only {@code id}, {@code login} and that name are kept, because the principal is stored with each
 * authorization in the database.
 */
final class AllowlistedGitHubUserService implements OAuth2UserService<OAuth2UserRequest, OAuth2User> {

	private static final Logger log = LoggerFactory.getLogger(AllowlistedGitHubUserService.class);

	static final String NAME_ATTRIBUTE = "sub";

	private final OAuth2UserService<OAuth2UserRequest, OAuth2User> github;

	private final Set<Long> allowed;

	AllowlistedGitHubUserService(Set<Long> allowed) {
		this(new DefaultOAuth2UserService(), allowed);
	}

	AllowlistedGitHubUserService(OAuth2UserService<OAuth2UserRequest, OAuth2User> github, Set<Long> allowed) {
		this.github = github;
		this.allowed = allowed;
	}

	@Override
	public OAuth2User loadUser(OAuth2UserRequest request) throws OAuth2AuthenticationException {
		OAuth2User user = github.loadUser(request);
		Object rawId = user.getAttribute("id");
		Object login = user.getAttribute("login");
		if (!(rawId instanceof Number id) || !allowed.contains(id.longValue())) {
			log.info("Refused GitHub login: id {} ({}) is not in JOBHUNTR_ALLOWED_GITHUB_IDS", rawId, login);
			throw new OAuth2AuthenticationException(new OAuth2Error("access_denied"),
					"This GitHub account (" + login + ", id " + rawId + ") is not allowed to use JobHuntr.");
		}
		Map<String, Object> attributes = new LinkedHashMap<>();
		attributes.put(NAME_ATTRIBUTE, "github:" + id.longValue());
		// Strings only: the principal is stored with each authorization as JSON, and Spring Security's
		// Jackson allowlist won't read a Long back.
		attributes.put("id", Long.toString(id.longValue()));
		attributes.put("login", String.valueOf(login));
		log.info("GitHub login: github:{} ({})", id.longValue(), login);
		return new DefaultOAuth2User(user.getAuthorities(), attributes, NAME_ATTRIBUTE);
	}

}
