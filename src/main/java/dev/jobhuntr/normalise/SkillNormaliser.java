package dev.jobhuntr.normalise;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Canonical skill names (posting-extraction spec): lowercase, trimmed, aliases mapped through a
 * configurable YAML table ({@code canonical: [alias, ...]}), de-duplicated, at most 12.
 */
@Component
public class SkillNormaliser {

	static final int MAX_SKILLS = 12;

	private final Map<String, String> aliasToCanonical = new HashMap<>();

	public SkillNormaliser(NormalisationProperties props) throws IOException {
		try (InputStream in = new DefaultResourceLoader().getResource(props.getSkillAliases()).getInputStream()) {
			Map<String, List<String>> table = new YAMLMapper().readValue(in, new TypeReference<>() {
			});
			table.forEach((canonical, aliases) -> {
				String c = key(canonical);
				aliasToCanonical.put(c, c);
				if (aliases != null) {
					aliases.forEach(a -> aliasToCanonical.put(key(a), c));
				}
			});
		}
	}

	public List<String> normalise(List<String> skills) {
		if (skills == null) {
			return List.of();
		}
		Set<String> out = new LinkedHashSet<>();
		for (String s : skills) {
			if (s == null || s.isBlank()) {
				continue;
			}
			String k = key(s);
			out.add(aliasToCanonical.getOrDefault(k, k));
			if (out.size() == MAX_SKILLS) {
				break;
			}
		}
		return List.copyOf(out);
	}

	/** Each canonical skill of the alias table with its forms (itself and its aliases), lowercase. */
	public Map<String, Set<String>> vocabulary() {
		Map<String, Set<String>> out = new java.util.TreeMap<>();
		aliasToCanonical.forEach((form, canonical) -> out.computeIfAbsent(canonical, c -> new java.util.TreeSet<>()).add(form));
		return out;
	}

	/** The canonical name of one skill: lowercase, trimmed, alias mapped. */
	public String canonical(String skill) {
		String k = key(skill);
		return aliasToCanonical.getOrDefault(k, k);
	}

	private static String key(String s) {
		return s.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
	}

}
