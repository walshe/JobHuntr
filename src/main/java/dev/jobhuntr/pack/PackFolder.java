package dev.jobhuntr.pack;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

import dev.jobhuntr.store.JobDetails;

/**
 * Where a pack goes and what its files are called (application-pack design D8).
 *
 * <p>
 * Root: {@code JOBHUNTR_APPLICATIONS_DIR}, default {@code ~/JobHuntr/applications}, with a leading
 * {@code ~} expanded. Folder: {@code <company>-<title>-<job id>} in lowercase ASCII, under 100
 * characters, found again by its job id suffix so a changed title doesn't make a second folder.
 */
public final class PackFolder {

	/** Folder names stay shorter than this. */
	static final int MAX_FOLDER = 100;

	/** The company part is cut to this first, so the title keeps most of the room. */
	static final int MAX_COMPANY = 30;

	/** File names (without extension) are cut to this many characters. */
	static final int MAX_FILE = 150;

	/**
	 * ...and to this many UTF-8 bytes, so that with {@code .docx} they stay well within the 255 bytes most
	 * file systems allow per name, whatever the script.
	 */
	static final int MAX_FILE_BYTES = 200;

	private PackFolder() {
	}

	/** The packs' root folder: the configured one with {@code ~} expanded, or {@code ~/JobHuntr/applications}. */
	public static Path root(String configured) {
		String home = System.getProperty("user.home");
		if (configured == null || configured.isBlank()) {
			return Path.of(home, "JobHuntr", "applications");
		}
		String raw = configured.strip();
		if (raw.equals("~")) {
			return Path.of(home);
		}
		if (raw.startsWith("~/")) {
			return Path.of(home, raw.substring(2)).normalize();
		}
		return Path.of(raw).toAbsolutePath().normalize();
	}

	/** {@code <company>-<title>-<job id>}, lowercase ASCII, separators collapsed, under 100 characters. */
	public static String folderName(String company, String title, String jobId) {
		String id = jobId.toLowerCase(Locale.ROOT);
		String c = cut(slug(company), MAX_COMPANY);
		int room = MAX_FOLDER - 1 - id.length() - 1 - (c.isEmpty() ? 0 : c.length() + 1);
		String t = cut(slug(title), room);
		return String.join("-", Stream.of(c, t, id).filter(s -> !s.isEmpty()).toList());
	}

	/** The pack folder for a job, if one exists under {@code root}: the one whose name ends with its id. */
	public static Optional<Path> find(Path root, String jobId) {
		if (!Files.isDirectory(root)) {
			return Optional.empty();
		}
		String id = jobId.toLowerCase(Locale.ROOT);
		try (Stream<Path> dirs = Files.list(root)) {
			return dirs.filter(Files::isDirectory).filter(d -> {
				String name = d.getFileName().toString();
				return name.equals(id) || name.endsWith("-" + id);
			}).sorted().findFirst();
		}
		catch (IOException e) {
			return Optional.empty();
		}
	}

	/**
	 * The CV's file name without extension: {@code <Name> CV - <Job title>}, or {@code CV - <Job title>}
	 * without a name, with characters not allowed in file names removed.
	 */
	public static String cvBaseName(String profileName, String jobTitle) {
		String name = clean(profileName);
		String title = clean(jobTitle);
		// A leading dot would hide the file; only the start of the whole name matters.
		String base = ((name.isEmpty() ? "CV" : name + " CV") + (title.isEmpty() ? "" : " - " + title))
			.replaceFirst("^[.\\s]+", "");
		String cut = base.length() <= MAX_FILE ? base : base.substring(0, base.offsetByCodePoints(0,
				base.codePointCount(0, MAX_FILE))).strip();
		return cutBytes(cut, MAX_FILE_BYTES).strip();
	}

	/** At most {@code max} UTF-8 bytes, cut only between code points. */
	static String cutBytes(String s, int max) {
		int bytes = 0;
		int i = 0;
		while (i < s.length()) {
			int cp = s.codePointAt(i);
			int n = cp < 0x80 ? 1 : cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4;
			if (bytes + n > max) {
				return s.substring(0, i);
			}
			bytes += n;
			i += Character.charCount(cp);
		}
		return s;
	}

	/** job.md: the posting as it was when the pack was built. */
	public static String jobMarkdown(JobDetails.Detail d) {
		StringBuilder md = new StringBuilder();
		md.append("# ").append(orNotStated(d.title())).append("\n\n");
		md.append("- **Company:** ").append(orNotStated(d.company())).append('\n');
		md.append("- **Link:** ").append(orNotStated(d.url())).append('\n');
		md.append("- **Engagement:** ").append(orNotStated(d.engagement())).append('\n');
		md.append("- **Rate:** ").append(rate(d)).append('\n');
		md.append("- **Remote scope:** ").append(orNotStated(d.remoteScope())).append('\n');
		md.append("- **Allowed regions:** ")
			.append(d.allowedRegions() == null || d.allowedRegions().isEmpty() ? "not stated"
					: String.join(", ", d.allowedRegions()))
			.append('\n');
		md.append("- **Job id:** ").append(d.id()).append('\n');
		md.append("\n## Description\n\n").append(d.description() == null ? "(none)" : d.description().strip());
		return md.append('\n').toString();
	}

	private static String rate(JobDetails.Detail d) {
		String text = d.rateText() == null || d.rateText().isBlank() ? null : d.rateText().strip();
		BigDecimal usd = d.usdDayEst();
		if (text == null && usd == null) {
			return "not stated";
		}
		String est = usd == null ? "" : "about $" + usd.setScale(0, java.math.RoundingMode.HALF_UP).toPlainString() + "/day";
		return text == null ? est : usd == null ? text : text + " (" + est + ")";
	}

	private static String orNotStated(String s) {
		return s == null || s.isBlank() ? "not stated" : s.strip();
	}

	static String slug(String s) {
		if (s == null) {
			return "";
		}
		String ascii = Normalizer.normalize(s, Normalizer.Form.NFKD).replaceAll("\\p{M}+", "");
		return ascii.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
	}

	/** At most {@code max} characters, preferring to end at a word, never ending with '-'. */
	private static String cut(String slug, int max) {
		if (max <= 0) {
			return "";
		}
		if (slug.length() <= max) {
			return slug;
		}
		String head = slug.substring(0, max);
		int dash = head.lastIndexOf('-');
		if (dash > max / 2) {
			head = head.substring(0, dash);
		}
		return head.replaceAll("-+$", "");
	}

	/** Without characters that are not allowed in file names on macOS, Windows or Linux. */
	private static String clean(String s) {
		if (s == null) {
			return "";
		}
		return s.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").replaceAll("\\s+", " ").strip();
	}

	/** The generated files of a pack, given the CV's base name. */
	public static List<String> generatedFiles(String cvBase, boolean pdf, boolean note) {
		return Stream.of(cvBase + ".docx", pdf ? cvBase + ".pdf" : null, note ? "cover-note.md" : null, "job.md",
				PackManifest.FILE).filter(java.util.Objects::nonNull).toList();
	}

}
