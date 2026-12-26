package dev.jobhuntr.profile;

import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ValueDeserializer;

/**
 * Reads an optional pack field ({@code name}, {@code cv_snapshot}) as text, or null when it isn't text
 * (application-pack design D9): a list or mapping there must not make the profile invalid.
 * {@link ProfileService} reports the ignored value as a pack warning.
 */
final class LenientText extends ValueDeserializer<String> {

	@Override
	public String deserialize(JsonParser parser, DeserializationContext context) {
		JsonNode node = context.readTree(parser);
		return node != null && node.isValueNode() ? node.asString() : null;
	}

}
