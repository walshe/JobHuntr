package dev.jobhuntr.authserver;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The scopes JobHuntr's tools are grouped into (design D4). They match {@code ToolGroup.Group} in the
 * main app; this is a separate project, so they are listed again here.
 */
final class JobScopes {

	static final List<String> ALL = List.of("jobs:read", "jobs:write", "jobs:trigger");

	private JobScopes() {
	}

	/**
	 * The requested scopes that are job scopes; anything else (such as {@code openid email profile}, which
	 * mcp-remote asks for) is dropped rather than rejected. Nothing usable left means all three (spec:
	 * "A request with no scope SHALL be treated as requesting all three scopes").
	 */
	static Set<String> filter(Collection<String> requested) {
		Set<String> kept = jobScopesIn(requested);
		return kept.isEmpty() ? new LinkedHashSet<>(ALL) : kept;
	}

	/**
	 * As {@link #filter(Collection)}, but nothing usable left means the job scopes among {@code registered},
	 * the client's registered scopes (all three if it has none), so a client registered for fewer scopes
	 * can still leave the scope out.
	 */
	static Set<String> filter(Collection<String> requested, Collection<String> registered) {
		Set<String> kept = jobScopesIn(requested);
		return kept.isEmpty() ? filter(registered) : kept;
	}

	private static Set<String> jobScopesIn(Collection<String> scopes) {
		Set<String> kept = new LinkedHashSet<>();
		for (String scope : ALL) {
			if (scopes.contains(scope)) {
				kept.add(scope);
			}
		}
		return kept;
	}

}
