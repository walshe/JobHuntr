package dev.jobhuntr.pack;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

import dev.jobhuntr.profile.CvVariant;

/**
 * Picks the CV variant for a job (application-pack design D5): the one whose description and headline,
 * embedded with the local embedder, are most similar to the posting's stored embedding. A requested
 * variant wins; with one variant, it is always chosen.
 */
public final class VariantChooser {

	private final Function<List<String>, List<float[]>> embed;

	/** @param embed embeds texts, e.g. {@code LocalEmbedder::embed} */
	public VariantChooser(Function<List<String>, List<float[]>> embed) {
		this.embed = embed;
	}

	/**
	 * @param variant the variant to use
	 * @param scores cosine similarity per variant name, in profile order (empty when not computed)
	 * @param requested whether the variant was asked for rather than chosen
	 * @param warning why there are no scores, or null
	 */
	public record Choice(CvVariant variant, Map<String, Double> scores, boolean requested, String warning) {

		public Choice {
			scores = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(scores));
		}

	}

	/**
	 * @param configured the usable variants (with a docx and a headline), in profile order; not empty. A
	 *     repeated name keeps its first variant
	 * @param posting the posting's embedding, or null when it has none
	 * @param requested a variant name asked for, or null
	 * @throws IllegalArgumentException when the requested name is not one of {@code variants}
	 */
	public Choice choose(List<CvVariant> configured, float[] posting, String requested) {
		List<CvVariant> variants = firstOfEachName(configured);
		if (variants.isEmpty()) {
			throw new IllegalArgumentException("No usable CV variant is configured.");
		}
		Map<String, Double> scores = Map.of();
		String warning = null;
		if (posting != null) {
			try {
				scores = scores(variants, posting);
			}
			catch (RuntimeException e) {
				// Scores only inform the choice; a failing embedder must not stop the build.
				warning = "The CV variants could not be compared with the job (" + e.getClass().getSimpleName()
						+ "), so the first one was used.";
			}
		}
		else if (variants.size() > 1) {
			warning = "The job has no embedding, so the first CV variant was used.";
		}
		Map<String, Double> finalScores = scores;
		if (requested != null && !requested.isBlank()) {
			String wanted = requested.strip().toLowerCase(Locale.ROOT);
			return variants.stream()
				.filter(v -> v.name() != null && v.name().toLowerCase(Locale.ROOT).equals(wanted))
				.findFirst()
				.map(v -> new Choice(v, finalScores, true, null))
				.orElseThrow(() -> new IllegalArgumentException("Unknown CV variant '" + requested.strip()
						+ "'; usable variants: "
						+ String.join(", ", variants.stream().map(v -> String.valueOf(v.name())).toList()) + "."));
		}
		CvVariant best = variants.get(0);
		if (variants.size() > 1 && !scores.isEmpty()) {
			double top = Double.NEGATIVE_INFINITY;
			for (CvVariant v : variants) {
				double s = scores.get(key(v));
				if (s > top) {
					top = s;
					best = v;
				}
			}
		}
		return new Choice(best, scores, false, warning);
	}

	private Map<String, Double> scores(List<CvVariant> variants, float[] posting) {
		List<float[]> vectors = embed.apply(variants.stream().map(VariantChooser::text).toList());
		Map<String, Double> scores = new LinkedHashMap<>();
		for (int i = 0; i < variants.size(); i++) {
			scores.put(key(variants.get(i)), Math.round(cosine(vectors.get(i), posting) * 10_000) / 10_000.0);
		}
		return scores;
	}

	/** A repeated name (warned about in profile://me) keeps its first variant only, so scores stay one per name. */
	private static List<CvVariant> firstOfEachName(List<CvVariant> variants) {
		java.util.Set<String> seen = new java.util.HashSet<>();
		return variants.stream().filter(v -> seen.add(key(v).toLowerCase(Locale.ROOT))).toList();
	}

	/** What a variant is matched on: its description, then its headline. */
	static String text(CvVariant v) {
		return (v.description() == null ? "" : v.description() + ". ") + v.headline();
	}

	private static String key(CvVariant v) {
		return v.name() == null ? "(no name)" : v.name();
	}

	static double cosine(float[] a, float[] b) {
		double dot = 0, na = 0, nb = 0;
		for (int i = 0; i < Math.min(a.length, b.length); i++) {
			dot += a[i] * b[i];
			na += a[i] * a[i];
			nb += b[i] * b[i];
		}
		return na == 0 || nb == 0 ? 0 : dot / Math.sqrt(na * nb);
	}

}
