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
		Set<String> kept = new LinkedHashSet<>();
		for (String scope : ALL) {
			if (requested.contains(scope)) {
				kept.add(scope);
			}
		}
		return kept.isEmpty() ? new LinkedHashSet<>(ALL) : kept;
	}

}
