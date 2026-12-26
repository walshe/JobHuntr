package dev.jobhuntr.profile;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The profile's application-pack settings ({@code name}, {@code cv_snapshot}, {@code cv_variants}),
 * with paths resolved and problems listed (candidate-profile spec; application-pack change).
 *
 * <p>
 * Problems here are warnings, not profile errors: a typo in the CV settings must not switch off the
 * search defaults. Files are checked when asked, not when the profile is parsed, so a CV that appears
 * later is picked up without editing the profile.
 */
public final class PackSettings {

	private PackSettings() {
	}

	/**
	 * A path from the profile: a leading {@code ~} is the home folder; a relative path is relative to the
	 * profile file's folder; an absolute path is used as is.
	 */
	public static Path resolve(String raw, Path profileFile) {
		String home = System.getProperty("user.home");
		Path p;
		if (raw.equals("~")) {
			p = Path.of(home);
		}
		else if (raw.startsWith("~/")) {
			p = Path.of(home, raw.substring(2));
		}
		else {
			p = Path.of(raw);
			if (!p.isAbsolute()) {
				Path dir = profileFile.toAbsolutePath().getParent();
				p = dir == null ? p.toAbsolutePath() : dir.resolve(p);
			}
		}
		return p.normalize();
	}

	/**
	 * {@link #resolve} for display and checks: empty when the value can't be a path on this system (e.g. it
	 * contains a NUL character), so a bad value becomes a problem line rather than an exception.
	 */
	public static Optional<Path> tryResolve(String raw, Path profileFile) {
		try {
			return Optional.of(resolve(raw, profileFile));
		}
		catch (InvalidPathException e) {
			return Optional.empty();
		}
	}

	/** All problems with a loaded profile's pack settings, including values ignored for their shape. */
	public static List<String> problems(ProfileState state) {
		List<String> problems = new ArrayList<>(state.packIssues());
		problems.addAll(problems(state.profile(), state.path()));
		return problems;
	}

	/** Problems with the pack settings, as sentences for {@code profile://me}; empty when all is well. */
	public static List<String> problems(CandidateProfile profile, Path profileFile) {
		List<String> problems = new ArrayList<>();
		if (profile.cvSnapshot() != null) {
			Path snapshot = tryResolve(profile.cvSnapshot(), profileFile).orElse(null);
			if (snapshot == null) {
				problems.add("cv_snapshot is not a usable path. Packs will be drafted from this profile alone.");
			}
			else if (!Files.isRegularFile(snapshot)) {
				problems.add("cv_snapshot file not found: " + snapshot
						+ ". Packs will be drafted from this profile alone.");
			}
		}
		else if (profile.packsEnabled()) {
			problems.add("cv_snapshot is not set, so cover notes and headlines can only use facts from this "
					+ "profile.");
		}
		problems.addAll(profile.cvVariants().issues());
		Set<String> seen = new HashSet<>();
		List<CvVariant> variants = profile.cvVariants().entries();
		for (int i = 0; i < variants.size(); i++) {
			CvVariant v = variants.get(i);
			String label = v.name() != null ? "cv_variants '" + v.name() + "'" : "cv_variants entry " + (i + 1);
			if (v.name() == null) {
				problems.add(label + " has no name.");
			}
			else if (!seen.add(v.name().toLowerCase(Locale.ROOT))) {
				problems.add(label + " is listed more than once; names must be unique.");
			}
			if (v.headline() == null) {
				problems.add(label + " has no headline: give the headline exactly as it appears in the .docx.");
			}
			if (v.docx() == null) {
				problems.add(label + " has no docx path.");
			}
			else {
				Path docx = tryResolve(v.docx(), profileFile).orElse(null);
				if (docx == null) {
					problems.add(label + " docx is not a usable path.");
				}
				else if (docx.getFileName() == null
						|| !docx.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".docx")) {
					problems.add(label + " docx must be a .docx file: " + docx);
				}
				else if (!Files.isRegularFile(docx)) {
					problems.add(label + " docx file not found: " + docx);
				}
			}
			if (v.description() == null) {
				problems.add(label + " has no description, so it can't be matched to jobs by what it suits; "
						+ "its headline is used instead.");
			}
		}
		return problems;
	}

}
