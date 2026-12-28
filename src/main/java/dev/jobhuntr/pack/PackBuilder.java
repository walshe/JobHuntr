package dev.jobhuntr.pack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

import dev.jobhuntr.embedding.LocalEmbedder;
import dev.jobhuntr.profile.CandidateProfile;
import dev.jobhuntr.profile.CvVariant;
import dev.jobhuntr.profile.PackSettings;
import dev.jobhuntr.profile.ProfileService;
import dev.jobhuntr.profile.ProfileState;
import dev.jobhuntr.store.JobDetails;
import dev.jobhuntr.store.JobIds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Builds one application pack (application-pack spec): chooses the CV variant, drafts the role and note,
 * edits and renders the CV, checks the layout, and writes the pack folder.
 *
 * <p>
 * <b>The user's CVs are never modified.</b> Each build first copies the chosen original into a private
 * staging folder and works only on that copy; LibreOffice also converts a private copy
 * ({@link PdfRenderer}). Files are written only as plain names inside the pack folder, and never onto a
 * configured CV, whatever pack.json says (it may have been edited by hand).
 */
@Service
public class PackBuilder {

	private static final Logger log = LoggerFactory.getLogger(PackBuilder.class);

	public static final String NOTE_FILE = "cover-note.md";

	public static final String JOB_FILE = "job.md";

	/**
	 * @param folder the pack folder, absolute
	 * @param files the files this build wrote
	 * @param headline the CV's headline as written
	 * @param coverNote the note written, or null
	 */
	public record Result(Path folder, List<String> files, String cvVariant, String headline, String coverNote,
			List<String> warnings) {

		public Result {
			files = List.copyOf(files);
			warnings = List.copyOf(warnings);
		}

	}

	/** A build that cannot go ahead, with a message for the user. */
	public static class PackException extends RuntimeException {

		public PackException(String message) {
			super(message);
		}

	}

	private final ProfileService profiles;

	private final JobDetails details;

	private final JdbcClient jdbc;

	private final PackDrafter drafter;

	private final Function<List<String>, List<float[]>> embed;

	private final PdfRenderer renderer;

	private final Path root;

	@Autowired
	public PackBuilder(ProfileService profiles, JobDetails details, JdbcClient jdbc, PackDrafter drafter,
			LocalEmbedder embedder, PdfRenderer renderer, PackConfig.ApplicationsDir root) {
		this(profiles, details, jdbc, drafter, embedder::embed, renderer, root.path());
	}

	PackBuilder(ProfileService profiles, JobDetails details, JdbcClient jdbc, PackDrafter drafter,
			Function<List<String>, List<float[]>> embed, PdfRenderer renderer, Path root) {
		this.profiles = profiles;
		this.details = details;
		this.jdbc = jdbc;
		this.drafter = drafter;
		this.embed = embed;
		this.renderer = renderer;
		this.root = root.toAbsolutePath().normalize();
	}

	public Path root() {
		return root;
	}

	/** Whether packs are on: the profile is valid and has a variant with both a docx and a headline. */
	public boolean enabled() {
		ProfileState state = profiles.current();
		return state.ok() && state.profile().packsEnabled();
	}

	/** The job's pack folder, if it has one. */
	public Optional<Path> existing(String jobId) {
		return PackFolder.find(root, jobId);
	}

	/**
	 * A build queued by shortlisting: skipped when the job already has a folder. A failure is logged and,
	 * so the user can see it, recorded in a folder holding job.md and pack.json.
	 */
	public void buildQueued(String jobId) {
		if (!enabled() || existing(jobId).isPresent()) {
			return;
		}
		try {
			Result r = build(jobId, null, null);
			log.info("Built the application pack for {} in {} ({} warnings)", jobId, r.folder(), r.warnings().size());
		}
		catch (RuntimeException e) {
			log.warn("Could not build the application pack for {}: {}", jobId, e.getMessage());
			recordFailure(jobId, e.getMessage());
		}
	}

	/**
	 * Builds (or rebuilds) the job's pack now, replacing the files its pack.json lists and leaving other
	 * files in the folder.
	 * @param requestedVariant a variant name, or null to choose by similarity
	 * @param suppliedNote a note to write as given, or null to draft one
	 * @throws IllegalArgumentException for an unknown job id or variant name
	 * @throws PackException when packs are off or the CV cannot be prepared
	 */
	public synchronized Result build(String jobId, String requestedVariant, String suppliedNote) {
		ProfileState state = profiles.current();
		if (!state.ok()) {
			throw new PackException("Application packs need a valid profile.yaml: " + state.error());
		}
		CandidateProfile profile = state.profile();
		List<CvVariant> usable = profile.cvVariants()
			.entries()
			.stream()
			.filter(v -> v.name() != null && v.docx() != null && v.headline() != null)
			.toList();
		if (usable.isEmpty()) {
			throw new PackException("Application packs are off: add cv_variants to profile.yaml, each with a name, "
					+ "a docx path and the CV's headline exactly as it appears in the .docx.");
		}
		JobDetails.Detail job = (jobId != null && JobIds.isValid(jobId) ? details.find(jobId) : Optional.<JobDetails.Detail>empty())
			.orElseThrow(() -> new IllegalArgumentException(
					"Unknown job id: " + jobId + ". Use an id from search_jobs (jp_ plus six characters)."));

		List<String> warnings = new ArrayList<>();
		VariantChooser.Choice choice = new VariantChooser(embed).choose(usable, postingEmbedding(job.id()),
				requestedVariant);
		if (choice.warning() != null) {
			warnings.add(choice.warning());
		}
		CvVariant variant = choice.variant();
		Path original = PackSettings.tryResolve(variant.docx(), state.path())
			.orElseThrow(() -> new PackException("CV variant '" + variant.name() + "': docx is not a usable path."));
		Originals originals = Originals.of(profile, state.path());

		Path staging = null;
		try {
			Files.createDirectories(root);
			staging = Files.createTempDirectory(root, ".build-");
			Path source = stage(original, staging, variant.name());

			ProfileSnapshot snapshot = ProfileSnapshot.read(profile, state.path());
			warnings.addAll(snapshot.warnings());
			PackDrafter.Input in = new PackDrafter.Input(PackDrafter.Job.of(job), variant.headline(), snapshot.text(),
					profile);
			PackDrafter.Draft draft;
			String note;
			if (suppliedNote != null) {
				draft = drafter.draft(in, false);
				note = suppliedNote;
				warnings.addAll(drafter.checkSupplied(in, suppliedNote));
			}
			else {
				draft = drafter.draft(in);
				note = draft.coverNote();
			}

			// The CV: edited copy, PDF, and the layout check against the unedited copy's render (design D6b).
			Path cvDocx = staging.resolve("cv.docx");
			String headline = writeCv(source, cvDocx, variant, draft.role());
			List<String> renderWarnings = new ArrayList<>();
			Path cvPdf = pdf(cvDocx, staging.resolve("cv.pdf"), renderWarnings);
			if (cvPdf != null && draft.hasRole()) {
				Path unedited = pdf(source, staging.resolve("unedited.pdf"), renderWarnings);
				if (unedited != null) {
					List<String> problems = LayoutCheck.check(cvPdf, unedited, headline).problems();
					if (!problems.isEmpty()) {
						draft = drafter.redraftRole(in, draft, String.join("; ", problems));
						headline = writeCv(source, cvDocx, variant, draft.role());
						cvPdf = pdf(cvDocx, staging.resolve("cv.pdf"), renderWarnings);
						if (cvPdf != null && draft.hasRole()) {
							List<String> again = LayoutCheck.check(cvPdf, unedited, headline).problems();
							if (!again.isEmpty()) {
								warnings.add("The redrafted role \"" + draft.role() + "\" did not fit either ("
										+ String.join("; ", again) + "), so the CV keeps its original headline.");
								headline = writeCv(source, cvDocx, variant, null);
								cvPdf = pdf(cvDocx, staging.resolve("cv.pdf"), renderWarnings);
								draft = withoutRole(draft);
							}
						}
					}
				}
			}
			warnings.addAll(draft.warnings());
			warnings.addAll(renderWarnings);

			// Write the pack.
			String cvBase = PackFolder.cvBaseName(profile.name(), job.title());
			Path folder = existing(job.id())
				.orElse(root.resolve(PackFolder.folderName(job.company(), job.title(), job.id())));
			Files.createDirectories(folder);
			Optional<PackManifest> previous = PackManifest.read(folder);
			if (previous.isPresent()) {
				removeGenerated(folder, previous.get().files(), originals, warnings);
			}
			Map<String, Path> outputs = new LinkedHashMap<>();
			outputs.put(cvBase + ".docx", cvDocx);
			if (cvPdf != null) {
				outputs.put(cvBase + ".pdf", cvPdf);
			}
			if (note != null) {
				outputs.put(NOTE_FILE, Files.writeString(staging.resolve("note.md"), note, StandardCharsets.UTF_8));
			}
			outputs.put(JOB_FILE, Files.writeString(staging.resolve("job.md"), PackFolder.jobMarkdown(job),
					StandardCharsets.UTF_8));
			for (var e : outputs.entrySet()) {
				Files.move(e.getValue(), target(folder, e.getKey(), originals), StandardCopyOption.REPLACE_EXISTING);
			}
			List<String> files = PackFolder.generatedFiles(cvBase, cvPdf != null, note != null);
			target(folder, PackManifest.FILE, originals);
			new PackManifest(job.id(), variant.name(), choice.requested(), choice.scores(), headline,
					draft.promptVersion(), draft.model(), Instant.now(), files, warnings)
				.write(folder);
			return new Result(folder.toAbsolutePath(), files, variant.name(), headline, note, warnings);
		}
		catch (IOException e) {
			throw new PackException("Could not build the pack for " + job.id() + ": " + e.getMessage());
		}
		finally {
			deleteQuietly(staging);
		}
	}

	/** A copy of the original, read once; nothing later opens the original. */
	private static Path stage(Path original, Path staging, String variant) throws IOException {
		Path copy = staging.resolve("original.docx");
		try {
			Files.copy(original, copy);
		}
		catch (NoSuchFileException e) {
			throw new PackException("CV variant '" + variant + "': docx file not found: " + original);
		}
		return copy;
	}

	/** Writes the CV copy with the role (or the original headline, role null); returns the headline. */
	private static String writeCv(Path source, Path target, CvVariant variant, String role) throws IOException {
		if (role == null) {
			Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
			return variant.headline();
		}
		try {
			return HeadlineEditor.edit(source, target, variant.name(), variant.headline(), role);
		}
		catch (HeadlineEditor.HeadlineNotFoundException e) {
			throw new PackException(e.getMessage());
		}
	}

	private Path pdf(Path docx, Path pdf, List<String> warnings) {
		PdfRenderer.Result r = renderer.render(docx, pdf);
		if (!r.ok()) {
			if (!warnings.contains(r.warning())) {
				warnings.add(r.warning());
			}
			return null;
		}
		return r.pdf();
	}

	private static PackDrafter.Draft withoutRole(PackDrafter.Draft d) {
		return new PackDrafter.Draft(null, d.coverNote(), d.attempts(), d.warnings(), d.promptVersion(), d.model());
	}

	/** Deletes the files a previous build generated, except anything that is not a plain file of this pack. */
	private static void removeGenerated(Path folder, List<String> files, Originals originals, List<String> warnings) {
		for (String name : files) {
			Path file;
			try {
				file = target(folder, name, originals);
			}
			catch (PackException e) {
				warnings.add("pack.json lists \"" + name + "\", which is not a file of this pack; it was left alone.");
				continue;
			}
			try {
				Files.deleteIfExists(file);
			}
			catch (IOException e) {
				warnings.add("Could not remove the old " + name + ": " + e.getMessage());
			}
		}
	}

	/** A generated file's path: a plain name directly inside the folder, and never a configured CV. */
	static Path target(Path folder, String name, Originals originals) {
		if (name == null || name.isBlank() || name.contains("/") || name.contains("\\") || name.equals(".")
				|| name.equals("..") || name.indexOf('\0') >= 0) {
			throw new PackException("Refusing to write \"" + name + "\": not a plain file name.");
		}
		Path dir = folder.toAbsolutePath().normalize();
		Path target = dir.resolve(name).normalize();
		if (!dir.equals(target.getParent())) {
			throw new PackException("Refusing to write \"" + name + "\": outside the pack folder.");
		}
		if (Files.isSymbolicLink(target) || originals.includes(target)) {
			throw new PackException("Refusing to write " + target + ": it is (or points to) one of your CVs.");
		}
		return target;
	}

	private float[] postingEmbedding(String jobId) {
		String text = jdbc.sql("select embedding::text from job_posting where id = :id")
			.param("id", jobId)
			.query(String.class)
			.optional()
			.orElse(null);
		if (text == null || text.length() < 2) {
			return null;
		}
		String[] parts = text.substring(1, text.length() - 1).split(",");
		float[] v = new float[parts.length];
		for (int i = 0; i < parts.length; i++) {
			v[i] = Float.parseFloat(parts[i].strip());
		}
		return v;
	}

	private void recordFailure(String jobId, String message) {
		try {
			JobDetails.Detail job = details.find(jobId).orElse(null);
			if (job == null || existing(jobId).isPresent()) {
				return;
			}
			Path folder = root.resolve(PackFolder.folderName(job.company(), job.title(), job.id()));
			Files.createDirectories(folder);
			Files.writeString(folder.resolve(JOB_FILE), PackFolder.jobMarkdown(job));
			new PackManifest(jobId, null, false, Map.of(), null, null, null, Instant.now(),
					List.of(JOB_FILE, PackManifest.FILE), List.of("The pack could not be built: " + message
							+ " Fix this, then call prepare_application to build it."))
				.write(folder);
		}
		catch (IOException | RuntimeException e) {
			log.warn("Could not record the failed pack build for {}: {}", jobId, e.getMessage());
		}
	}

	private static void deleteQuietly(Path dir) {
		if (dir == null) {
			return;
		}
		try (Stream<Path> files = Files.walk(dir)) {
			files.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
				try {
					Files.deleteIfExists(p);
				}
				catch (IOException e) {
					// left for the OS to clean up
				}
			});
		}
		catch (IOException e) {
			// nothing to clean
		}
	}

	/** The configured CVs, as paths and (when they exist) real paths, so a write can be refused. */
	record Originals(List<Path> paths) {

		static Originals of(CandidateProfile profile, Path profileFile) {
			List<Path> paths = new ArrayList<>();
			for (CvVariant v : profile.cvVariants().entries()) {
				if (v.docx() == null) {
					continue;
				}
				PackSettings.tryResolve(v.docx(), profileFile).ifPresent(p -> {
					paths.add(p.toAbsolutePath().normalize());
					try {
						paths.add(p.toRealPath());
					}
					catch (IOException e) {
						// does not exist (yet): the plain path is enough
					}
				});
			}
			return new Originals(List.copyOf(paths));
		}

		boolean includes(Path target) {
			Path t = target.toAbsolutePath().normalize();
			for (Path o : paths) {
				if (o.equals(t)) {
					return true;
				}
				try {
					if (Files.exists(t) && Files.exists(o) && Files.isSameFile(t, o)) {
						return true;
					}
				}
				catch (IOException e) {
					return true; // cannot tell: refuse
				}
			}
			return false;
		}

	}

}
