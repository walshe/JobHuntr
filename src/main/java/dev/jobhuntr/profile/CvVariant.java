package dev.jobhuntr.profile;

/**
 * One of the candidate's CVs, for application packs (candidate-profile spec, application-pack design
 * D3, D5). Read from {@code cv_variants} in the profile.
 *
 * @param name short name used to pick it, e.g. {@code backend}
 * @param docx path to the {@code .docx}; a leading {@code ~} is the home folder, and a relative path is
 * relative to the profile file's folder
 * @param headline the headline exactly as it appears in that {@code .docx}, so it can be found
 * @param description one line saying which roles it suits, used to pick the variant for a job
 */
public record CvVariant(String name, String docx, String headline, String description) {

	public CvVariant {
		name = trimToNull(name);
		docx = trimToNull(docx);
		headline = trimToNull(headline);
		description = trimToNull(description);
	}

	/** Whether a pack can be built from it: it has a name to pick it by, a docx and a headline. */
	public boolean usable() {
		return name != null && docx != null && headline != null;
	}

	private static String trimToNull(String s) {
		return s == null || s.isBlank() ? null : s.strip();
	}

}
