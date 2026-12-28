package dev.jobhuntr.pack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * pack.json (application-pack design D8): what was built and how, so the user can see why, and a rebuild
 * knows which files it generated and may replace.
 *
 * @param jobId the job
 * @param cvVariant the CV variant used
 * @param variantRequested whether it was asked for rather than chosen
 * @param variantScores similarity of each variant to the posting
 * @param headline the CV's headline as written
 * @param promptVersion the drafting prompt's version, or null when nothing was drafted
 * @param model the drafting model, or null
 * @param builtAt when the pack was built
 * @param files the files this build generated
 * @param warnings anything the user should know
 * @param noteSupplied whether cover-note.md is the user's own (given to prepare_application), which a
 * rebuild without a new note keeps
 */
public record PackManifest(String jobId, String cvVariant, boolean variantRequested,
		Map<String, Double> variantScores, String headline, String promptVersion, String model, Instant builtAt,
		List<String> files, List<String> warnings, boolean noteSupplied) {

	public static final String FILE = "pack.json";

	private static final JsonMapper JSON = JsonMapper.builder()
		.propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
		.enable(SerializationFeature.INDENT_OUTPUT)
		.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
		.build();

	public PackManifest {
		variantScores = variantScores == null ? Map.of()
				: java.util.Collections.unmodifiableMap(new LinkedHashMap<>(variantScores));
		files = files == null ? List.of() : List.copyOf(files);
		warnings = warnings == null ? List.of() : List.copyOf(warnings);
	}

	public void write(Path folder) throws IOException {
		Files.createDirectories(folder);
		try {
			Files.writeString(folder.resolve(FILE), JSON.writeValueAsString(this) + "\n");
		}
		catch (JacksonException e) {
			throw new IOException("Could not write " + FILE + ": " + e.getOriginalMessage(), e);
		}
	}

	/** The folder's pack.json, or empty when it is missing or unreadable. */
	public static Optional<PackManifest> read(Path folder) {
		Path file = folder.resolve(FILE);
		if (!Files.isRegularFile(file)) {
			return Optional.empty();
		}
		try {
			return Optional.ofNullable(JSON.readValue(Files.readString(file), PackManifest.class));
		}
		catch (IOException | JacksonException e) {
			return Optional.empty();
		}
	}

}
