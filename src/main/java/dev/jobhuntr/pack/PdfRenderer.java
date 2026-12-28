package dev.jobhuntr.pack;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Renders a {@code .docx} to PDF with LibreOffice headless (application-pack design D4).
 *
 * <p>
 * {@code soffice} is {@code JOBHUNTR_SOFFICE} when set, otherwise the first found on the PATH, then the
 * macOS app bundle. It runs with a LibreOffice profile of its own, so a LibreOffice window the user has
 * open is neither used nor changed, and one conversion runs at a time. A missing converter or a failed
 * conversion is a {@linkplain Result#warning() warning}, never an exception: the pack is then written
 * without a PDF.
 */
public final class PdfRenderer {

	private static final Logger log = LoggerFactory.getLogger(PdfRenderer.class);

	/** The macOS app bundle, where LibreOffice lives when it isn't on the PATH. */
	static final Path MAC_BUNDLE = Path.of("/Applications/LibreOffice.app/Contents/MacOS/soffice");

	static final String HOW_TO = "Install LibreOffice (https://www.libreoffice.org), or set JOBHUNTR_SOFFICE to "
			+ "its soffice program (on macOS " + MAC_BUNDLE + ").";

	/** One conversion at a time, across every renderer in the JVM. */
	private static final Object LOCK = new Object();

	private final Lookup lookup;

	private final Path profileDir;

	private final Duration timeout;

	/**
	 * @param configured {@code JOBHUNTR_SOFFICE}, or null/blank to search
	 * @param profileDir the LibreOffice profile folder to use (created when needed)
	 */
	public PdfRenderer(String configured, Path profileDir, Duration timeout) {
		this(locate(configured, System.getenv("PATH"), List.of(MAC_BUNDLE)), profileDir, timeout);
	}

	PdfRenderer(Lookup lookup, Path profileDir, Duration timeout) {
		this.lookup = lookup;
		this.profileDir = profileDir;
		this.timeout = timeout;
	}

	/** The outcome: a PDF, or a warning saying why there is none. */
	public record Result(Path pdf, String warning) {

		public boolean ok() {
			return pdf != null;
		}

	}

	/** Where soffice is, or what's wrong. */
	record Lookup(Path soffice, String problem) {
	}

	/** Whether a converter was found; {@link #render} explains when it wasn't. */
	public boolean available() {
		return lookup.soffice() != null;
	}

	static Lookup locate(String configured, String pathEnv, List<Path> bundles) {
		if (configured != null && !configured.isBlank()) {
			Path p = Path.of(configured.strip().replaceFirst("^~(?=/|$)", System.getProperty("user.home")));
			return Files.isRegularFile(p) && Files.isExecutable(p) ? new Lookup(p, null)
					: new Lookup(null, "No PDF was made: JOBHUNTR_SOFFICE is set to " + p
							+ ", which is not an executable file. " + HOW_TO);
		}
		if (pathEnv != null) {
			for (String dir : pathEnv.split(File.pathSeparator)) {
				for (String name : List.of("soffice", "libreoffice")) {
					if (dir.isBlank()) {
						continue;
					}
					Path p = Path.of(dir, name);
					if (Files.isRegularFile(p) && Files.isExecutable(p)) {
						return new Lookup(p, null);
					}
				}
			}
		}
		for (Path p : bundles) {
			if (Files.isRegularFile(p) && Files.isExecutable(p)) {
				return new Lookup(p, null);
			}
		}
		return new Lookup(null, "No PDF was made: LibreOffice was not found. " + HOW_TO);
	}

	/** Renders {@code docx} to {@code pdf}, replacing it. Never throws for a conversion problem. */
	public Result render(Path docx, Path pdf) {
		if (lookup.soffice() == null) {
			return new Result(null, lookup.problem());
		}
		synchronized (LOCK) {
			Path work = null;
			Process process = null;
			try {
				Files.createDirectories(profileDir);
				work = Files.createTempDirectory(profileDir.toAbsolutePath().getParent(), ".pdf-");
				Path log = work.resolve("soffice.log");
				// LibreOffice opens a private copy, never the file where it lives: it may leave a lock or
				// backup file next to what it opens, and the input may be the user's original CV.
				Path in = Files.createDirectory(work.resolve("in")).resolve(docx.getFileName());
				Files.copy(docx, in);
				List<String> command = new ArrayList<>(List.of(lookup.soffice().toString(),
						"-env:UserInstallation=" + profileDir.toAbsolutePath().toUri(), "--headless", "--norestore",
						"--nologo", "--nodefault", "--nolockcheck", "--convert-to", "pdf", "--outdir",
						work.toString(), in.toString()));
				process = new ProcessBuilder(command).redirectErrorStream(true)
					.redirectOutput(log.toFile())
					.start();
				if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
					return new Result(null, "No PDF was made: LibreOffice took longer than " + timeout.toSeconds()
							+ " seconds converting " + docx.getFileName() + ".");
				}
				String base = docx.getFileName().toString().replaceFirst("(?i)\\.docx$", "");
				Path out = work.resolve(base + ".pdf");
				if (process.exitValue() != 0 || !Files.isRegularFile(out)) {
					return new Result(null, "No PDF was made: LibreOffice could not convert " + docx.getFileName()
							+ " (exit " + process.exitValue() + "): " + tail(log));
				}
				Files.createDirectories(pdf.toAbsolutePath().getParent());
				Files.move(out, pdf, StandardCopyOption.REPLACE_EXISTING);
				return new Result(pdf, null);
			}
			catch (IOException e) {
				return new Result(null, "No PDF was made: " + e.getMessage());
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return new Result(null, "No PDF was made: interrupted.");
			}
			finally {
				// After a timeout or an interrupt, LibreOffice may still run (on Linux the real work is a child
				// soffice.bin) and would hold the profile, blocking every later conversion.
				if (process != null && process.isAlive()) {
					kill(process);
				}
				deleteQuietly(work);
			}
		}
	}

	/** Kills the process and everything it started; the children first, before they are reparented. */
	static void kill(Process process) {
		process.descendants().forEach(ProcessHandle::destroyForcibly);
		process.destroyForcibly();
		try {
			process.waitFor(5, TimeUnit.SECONDS);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private static String tail(Path log) {
		try {
			List<String> lines = Files.readAllLines(log);
			return String.join(" ", lines.subList(Math.max(0, lines.size() - 3), lines.size())).strip();
		}
		catch (IOException e) {
			return "no output";
		}
	}

	private static void deleteQuietly(Path dir) {
		if (dir == null) {
			return;
		}
		try (Stream<Path> files = Files.walk(dir)) {
			files.sorted((a, b) -> b.getNameCount() - a.getNameCount()).forEach(p -> {
				try {
					Files.deleteIfExists(p);
				}
				catch (IOException e) {
					log.debug("Could not delete {}", p, e);
				}
			});
		}
		catch (IOException e) {
			log.debug("Could not clean up {}", dir, e);
		}
	}

}
