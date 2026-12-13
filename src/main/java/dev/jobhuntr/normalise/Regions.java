package dev.jobhuntr.normalise;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
 * Region tokens and countries (posting-extraction spec, design D8). Normalises extracted
 * allowed_regions to ISO 3166-1 alpha-2 codes and the region tokens, and maps tokens to countries for
 * eligibility. The table is YAML ({@code TOKEN: [codes or other tokens]}), so a token may include
 * another (AMERICAS includes NORTH_AMERICA and LATAM).
 */
@Component
public class Regions {

	private static final Map<String, String> SYNONYMS = Map.of("UK", "GB", "GREAT_BRITAIN", "GB", "UNITED_KINGDOM",
			"GB", "USA", "US", "UNITED_STATES", "US", "LATIN_AMERICA", "LATAM", "ASIA_PACIFIC", "APAC");

	private static final Set<String> ISO = new HashSet<>(Set.of(Locale.getISOCountries()));

	static {
		ISO.add("XK"); // Kosovo: user-assigned but widely used
	}

	private final Map<String, Set<String>> tokens = new LinkedHashMap<>();

	public record Result(List<String> regions, List<String> warnings) {
	}

	public Regions(NormalisationProperties props) throws IOException {
		Map<String, List<String>> raw;
		try (InputStream in = new DefaultResourceLoader().getResource(props.getRegions()).getInputStream()) {
			raw = new YAMLMapper().readValue(in, new TypeReference<LinkedHashMap<String, List<String>>>() {
			});
		}
		raw.keySet().forEach(t -> tokens.put(t, expand(t, raw, new HashSet<>())));
	}

	private static Set<String> expand(String token, Map<String, List<String>> raw, Set<String> visiting) {
		if (!visiting.add(token)) {
			throw new IllegalStateException("Region table cycle at " + token);
		}
		Set<String> countries = new LinkedHashSet<>();
		for (String m : raw.get(token)) {
			if (raw.containsKey(m)) {
				countries.addAll(expand(m, raw, visiting));
			}
			else if (ISO.contains(m)) {
				countries.add(m);
			}
			else {
				throw new IllegalStateException("Region table: " + token + " lists unknown entry " + m);
			}
		}
		visiting.remove(token);
		return countries;
	}

	public Set<String> tokens() {
		return tokens.keySet();
	}

	/** Countries a token covers; a country code covers itself. */
	public Set<String> countriesOf(String region) {
		Set<String> c = tokens.get(region);
		return c != null ? c : (ISO.contains(region) ? Set.of(region) : Set.of());
	}

	/** Whether a candidate in {@code country} falls inside any of {@code regions}. */
	public boolean covers(List<String> regions, String country) {
		return regions.stream().anyMatch(r -> countriesOf(r).contains(country));
	}

	/**
	 * Every value in allowed_regions that would admit a candidate in {@code country}: the country itself
	 * plus each region token that includes it (IE → IE, EU, EEA, EMEA). Lets eligibility be a single
	 * array-overlap test in SQL.
	 */
	public Set<String> covering(String country) {
		Set<String> out = new LinkedHashSet<>();
		out.add(country);
		tokens.forEach((token, countries) -> {
			if (countries.contains(country)) {
				out.add(token);
			}
		});
		return out;
	}

	public Result normalise(List<String> extracted) {
		if (extracted == null) {
			return new Result(List.of(), List.of());
		}
		Set<String> out = new LinkedHashSet<>();
		List<String> warnings = new ArrayList<>();
		for (String r : extracted) {
			if (r == null || r.isBlank()) {
				continue;
			}
			String k = r.trim().toUpperCase(Locale.ROOT).replaceAll("[\\s-]+", "_");
			k = SYNONYMS.getOrDefault(k, k);
			if (ISO.contains(k) || tokens.containsKey(k)) {
				out.add(k);
			}
			else {
				warnings.add("unrecognised region '" + r + "' dropped");
			}
		}
		return new Result(List.copyOf(out), warnings);
	}

}
