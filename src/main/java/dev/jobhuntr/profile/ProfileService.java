package dev.jobhuntr.profile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.exc.InvalidFormatException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Loads the candidate profile (candidate-profile spec, design D9). The file is tiny, so it is read on
 * every call and only re-parsed when its content changes. Edits take effect on the next request
 * without a restart. A missing or invalid file never stops the app: it yields a state with no profile
 * and a readable error.
 */
@Service
public class ProfileService {

	private static final Set<String> ISO_COUNTRIES = Set.of(Locale.getISOCountries());

	private static final YAMLMapper YAML = YAMLMapper.builder()
		.propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
		.enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
		.enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
		.build();

	private final Path path;

	private byte[] lastHash;

	private ProfileState current;

	public ProfileService(@Value("${jobhuntr.profile.path:./profile.yaml}") Path path) {
		this.path = path.toAbsolutePath().normalize();
	}

	/** The current profile state, re-parsed if the file changed since the last call. */
	public synchronized ProfileState current() {
		byte[] bytes;
		try {
			bytes = Files.readAllBytes(path);
		}
		catch (NoSuchFileException e) {
			return remember(null, () -> failed("Profile file not found at " + path
					+ ". Copy profile.example.yaml to profile.yaml and edit it.", null));
		}
		catch (IOException e) {
			return remember(null, () -> failed("Profile file could not be read: " + e.getMessage(), null));
		}
		return remember(sha256(bytes), () -> parse(new String(bytes, StandardCharsets.UTF_8)));
	}

	private ProfileState remember(byte[] hash, java.util.function.Supplier<ProfileState> load) {
		if (current != null && Arrays.equals(hash, lastHash)) {
			return current;
		}
		current = load.get();
		lastHash = hash;
		return current;
	}

	private ProfileState parse(String text) {
		if (text.isBlank() || text.lines().allMatch(l -> l.isBlank() || l.strip().startsWith("#"))) {
			return failed("Profile file is empty.", text);
		}
		CandidateProfile p;
		try {
			p = YAML.readValue(text, CandidateProfile.class);
		}
		catch (JacksonException e) {
			return failed("Profile is invalid: " + describe(e), text);
		}
		if (p == null) {
			return failed("Profile file is empty.", text);
		}
		List<String> problems = validate(p);
		if (!problems.isEmpty()) {
			return failed("Profile is invalid: " + String.join("; ", problems), text);
		}
		return new ProfileState(p, null, path, text, Instant.now(), packFieldIssues(text));
	}

	/** {@code name} and {@code cv_snapshot} that weren't text, and so were ignored (design D9). */
	private static List<String> packFieldIssues(String text) {
		List<String> issues = new ArrayList<>();
		try {
			tools.jackson.databind.JsonNode tree = YAML.readTree(text);
			for (String field : List.of("name", "cv_snapshot")) {
				tools.jackson.databind.JsonNode value = tree == null ? null : tree.get(field);
				if (value != null && !value.isValueNode() && !value.isNull()) {
					issues.add(field + " must be text; it was " + CvVariants.describe(value) + ", so it is ignored.");
				}
			}
		}
		catch (JacksonException e) {
			// Already parsed once successfully; nothing more to report.
		}
		return issues;
	}

	static List<String> validate(CandidateProfile p) {
		List<String> problems = new ArrayList<>();
		if (p.homeCountry() != null && !ISO_COUNTRIES.contains(p.homeCountry())) {
			problems.add("home_country '" + p.homeCountry() + "' is not an ISO 3166-1 alpha-2 code (e.g. IE, GB, DE)");
		}
		for (String country : p.alsoEligibleFor()) {
			if (!ISO_COUNTRIES.contains(country)) {
				problems.add("also_eligible_for '" + country
						+ "' is not an ISO 3166-1 alpha-2 code (e.g. IE, DE, or GB for the UK)");
			}
		}
		if (p.timezone() != null) {
			try {
				ZoneId.of(p.timezone());
			}
			catch (DateTimeException e) {
				problems.add("timezone '" + p.timezone() + "' is not an IANA zone (e.g. Europe/Dublin)");
			}
		}
		if (p.minRateUsdDay() != null && p.minRateUsdDay() < 0) {
			problems.add("min_rate_usd_day must be 0 or more");
		}
		if (p.maxPostingAgeDays() != null
				&& (p.maxPostingAgeDays() < 1 || p.maxPostingAgeDays() > CandidateProfile.MAX_POSTING_AGE_DAYS)) {
			problems.add("max_posting_age_days must be 1 to " + CandidateProfile.MAX_POSTING_AGE_DAYS
					+ "; remove it for no limit");
		}
		if (p.engagements() != null && p.engagements().isEmpty()) {
			problems.add("engagements is empty; remove it for no default, or list values");
		}
		return problems;
	}

	private static String describe(JacksonException e) {
		String where = (e.getLocation() != null && e.getLocation().getLineNr() > 0)
				? " (line " + e.getLocation().getLineNr() + ")" : "";
		if (e instanceof UnrecognizedPropertyException u) {
			String known = u.getKnownPropertyIds()
				.stream()
				.map(String::valueOf)
				.sorted()
				.collect(Collectors.joining(", "));
			return "unknown field '" + u.getPropertyName() + "'" + where + "; known fields: " + known;
		}
		if (e instanceof InvalidFormatException f && f.getTargetType() != null && f.getTargetType().isEnum()) {
			return "'" + f.getValue() + "' is not one of " + Arrays.toString(f.getTargetType().getEnumConstants())
					+ where;
		}
		return e.getOriginalMessage() + where;
	}

	private ProfileState failed(String error, String text) {
		return new ProfileState(null, error, path, text, Instant.now());
	}

	private static byte[] sha256(byte[] bytes) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(bytes);
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

}
