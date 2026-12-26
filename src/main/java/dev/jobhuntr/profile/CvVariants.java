package dev.jobhuntr.profile;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * The profile's {@code cv_variants}, read leniently (application-pack design D9): a misspelt key or a
 * wrongly shaped value becomes an {@linkplain #issues() issue} shown as a pack warning, never a profile
 * error, so a typo in CV settings can't switch off the search defaults.
 *
 * @param entries the variants that could be read, possibly with missing fields (checked by
 * {@link PackSettings#problems})
 * @param issues what couldn't be read, as sentences
 */
@JsonDeserialize(using = CvVariants.Reader.class)
public record CvVariants(List<CvVariant> entries, List<String> issues) {

	static final CvVariants NONE = new CvVariants(List.of(), List.of());

	private static final Set<String> FIELDS = new TreeSet<>(Set.of("name", "docx", "headline", "description"));

	public CvVariants {
		entries = entries == null ? List.of() : List.copyOf(entries);
		issues = issues == null ? List.of() : List.copyOf(issues);
	}

	public boolean isEmpty() {
		return entries.isEmpty();
	}

	/** Never throws: anything unexpected is recorded as an issue. */
	static CvVariants read(JsonNode node) {
		if (node == null || node.isNull() || node.isMissingNode()) {
			return NONE;
		}
		if (!node.isArray()) {
			return new CvVariants(List.of(),
					List.of("cv_variants must be a list of variants (each starting with \"- name: ...\"); it was "
							+ describe(node) + ", so packs are off."));
		}
		List<CvVariant> entries = new ArrayList<>();
		List<String> issues = new ArrayList<>();
		int i = 0;
		for (JsonNode item : node.values()) {
			i++;
			if (!item.isObject()) {
				issues.add("cv_variants entry " + i + " must be a mapping with name, docx, headline and description; it was "
						+ describe(item) + ", so it is ignored.");
				continue;
			}
			String name = text(item.get("name"));
			String label = name != null ? "cv_variants '" + name + "'" : "cv_variants entry " + i;
			for (Map.Entry<String, JsonNode> field : item.properties()) {
				if (!FIELDS.contains(field.getKey())) {
					issues.add(label + " has an unknown field '" + field.getKey() + "' (ignored); known fields: "
							+ String.join(", ", FIELDS) + ".");
				}
				else if (!field.getValue().isValueNode() && !field.getValue().isNull()) {
					issues.add(label + " field '" + field.getKey() + "' must be text; it was "
							+ describe(field.getValue()) + ", so it is ignored.");
				}
			}
			CvVariant variant = new CvVariant(name, text(item.get("docx")), text(item.get("headline")),
					text(item.get("description")));
			if (variant.name() == null && variant.docx() == null && variant.headline() == null) {
				issues.add(label + " has none of name, docx or headline, so it is ignored.");
				continue;
			}
			entries.add(variant);
		}
		return new CvVariants(entries, issues);
	}

	private static String text(JsonNode node) {
		return node != null && node.isValueNode() ? node.asString() : null;
	}

	static String describe(JsonNode node) {
		if (node.isArray()) {
			return "a list";
		}
		if (node.isObject()) {
			return "a mapping";
		}
		return "the value '" + node.asString() + "'";
	}

	static final class Reader extends ValueDeserializer<CvVariants> {

		@Override
		public CvVariants deserialize(JsonParser parser, DeserializationContext context) {
			return read(context.readTree(parser));
		}

		@Override
		public CvVariants getNullValue(DeserializationContext context) {
			return NONE;
		}

	}

}
