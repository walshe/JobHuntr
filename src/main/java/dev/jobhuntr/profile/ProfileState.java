package dev.jobhuntr.profile;

import java.nio.file.Path;
import java.time.Instant;

/**
 * What the profile file currently yields: either a valid profile or an error. On error, no profile
 * defaults apply, and the message is shown in {@code profile://me} and in search {@code applied_filters}.
 *
 * @param profile the parsed profile, or null when missing/invalid
 * @param error why there is no profile, or null
 * @param path the file read
 * @param rawText the file content as read (null when missing), for display
 * @param loadedAt when this state was produced
 * @param packIssues pack settings that were ignored because of their shape (application-pack design D9)
 */
public record ProfileState(CandidateProfile profile, String error, Path path, String rawText, Instant loadedAt,
		java.util.List<String> packIssues) {

	public ProfileState {
		packIssues = packIssues == null ? java.util.List.of() : java.util.List.copyOf(packIssues);
	}

	public ProfileState(CandidateProfile profile, String error, Path path, String rawText, Instant loadedAt) {
		this(profile, error, path, rawText, loadedAt, java.util.List.of());
	}

	public boolean ok() {
		return profile != null;
	}

}
