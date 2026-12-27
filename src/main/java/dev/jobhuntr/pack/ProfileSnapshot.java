package dev.jobhuntr.pack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import dev.jobhuntr.profile.CandidateProfile;
import dev.jobhuntr.profile.PackSettings;

/**
 * The candidate facts used for drafting: the Markdown file named by {@code cv_snapshot} (application-pack
 * design D7). It is read on every build, so edits apply at once, and it is never fetched or written.
 * When it is unset or unreadable, drafting uses profile.yaml alone and a warning says so.
 *
 * @param text the snapshot, or null when there is none
 * @param warnings why there is no snapshot, or that it was cut short
 */
public record ProfileSnapshot(String text, List<String> warnings) {

	/** Far more than a CV needs; a bigger file is probably the wrong one. */
	static final int MAX_CHARS = 200_000;

	public ProfileSnapshot {
		warnings = List.copyOf(warnings);
	}

	public static ProfileSnapshot read(CandidateProfile profile, Path profileFile) {
		if (profile.cvSnapshot() == null) {
			return none("cv_snapshot is not set in the profile, so the headline and note were drafted from "
					+ "profile.yaml alone.");
		}
		Optional<Path> path = PackSettings.tryResolve(profile.cvSnapshot(), profileFile);
		if (path.isEmpty()) {
			return none("cv_snapshot is not a usable path, so the headline and note were drafted from profile.yaml "
					+ "alone.");
		}
		try {
			String text = Files.readString(path.get());
			if (text.length() > MAX_CHARS) {
				return new ProfileSnapshot(text.substring(0, MAX_CHARS), List.of("The profile snapshot "
						+ path.get() + " is longer than " + MAX_CHARS + " characters; only the start was used."));
			}
			return new ProfileSnapshot(text, List.of());
		}
		catch (IOException e) {
			return none("The profile snapshot could not be read at " + path.get() + " (" + reason(e)
					+ "), so the headline and note were drafted from profile.yaml alone.");
		}
	}

	private static ProfileSnapshot none(String warning) {
		return new ProfileSnapshot(null, List.of(warning));
	}

	private static String reason(IOException e) {
		return switch (e) {
			case java.nio.file.NoSuchFileException x -> "no such file";
			case java.nio.file.AccessDeniedException x -> "permission denied";
			case java.nio.charset.CharacterCodingException x -> "not UTF-8 text";
			default -> e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
		};
	}

}
