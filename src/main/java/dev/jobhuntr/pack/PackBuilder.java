package dev.jobhuntr.pack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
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

	/** Whether packs are on: the profile is valid and has a {@linkplain CvVariant#usable() usable} variant. */
	public boolean enabled() {
		ProfileState state = profiles.current();
		return state.ok() && state.profile().packsEnabled();
	}

	/**
	 * The job's pack folder, if it has one; a copy's id finds its job's folder. A pack built before its
	 * posting was linked is named after that posting, so the job's other postings are tried too.
	 */
	public Optional<Path> existing(String jobId) {
		String job = jobOf(jobId);
		Optional<Path> found = PackFolder.find(root, job);
		if (found.isPresent() || job == null || !JobIds.isValid(job)) {
			return found;
		}
		for (String posting : details.postingsOf(job)) {
			found = PackFolder.find(root, posting);
			if (found.isPresent()) {
				return found;
			}
		}
		return Optional.empty();
	}

	/** The job a posting id stands for (a copy's id gives its job; duplicate-postings design D4). */
	public String jobOf(String id) {
		return details.jobOf(id).orElse(id);
	}

	/**
	 * A build queued by shortlisting: skipped when the job already has a folder, checked again when the
	 * files are written, so a pack made meanwhile by prepare_application (perhaps with the user's own
	 * note) is never overwritten. A failure is logged and, so the user can see it, recorded in a folder
	 * holding job.md and pack.json.
	 */
	public void buildQueued(String postingId) {
		String jobId = jobOf(postingId);
		if (!enabled() || existing(jobId).isPresent()) {
			return;
		}
		Staged staged = null;
		try {
			staged = prepare(jobId, null, null);
			Optional<Result> r = commit(staged, true);
			if (r.isPresent()) {
				log.info("Built the application pack for {} in {} ({} warnings)", jobId, r.get().folder(),
						r.get().warnings().size());
			}
			else {
				log.info("Skipped the queued pack for {}: it was built meanwhile", jobId);
			}
		}
		catch (RuntimeException e) {
			if (stopping) {
				log.info("Stopped the application pack for {} at shutdown; it is queued again on the next start", jobId);
				return;
			}
			log.warn("Could not build the application pack for {}: {}", jobId, e.getMessage());
			recordFailure(jobId, e.getMessage());
		}
		finally {
			cleanUp(staged);
		}
	}

	/** Set at shutdown: a queued build then writes nothing, so the next start queues it again. */
	private volatile boolean stopping;

	/** Called by the queue as the application stops. */
	void stop() {
		stopping = true;
	}

	private static void cleanUp(Staged staged) {
		if (staged != null && !staged.keep().get()) {
			deleteQuietly(staged.staging());
		}
	}

	/**
	 * Builds (or rebuilds) the job's pack now, replacing the files its pack.json lists and leaving other
	 * files in the folder. The slow part (drafting, rendering) holds no lock, so this never waits for a
	 * queued build's LLM calls or PDFs; only the final write is serialised (design D9a).
	 * @param requestedVariant a variant name, or null to choose by similarity
	 * @param suppliedNote a note to write as given, or null to draft one
	 * @throws IllegalArgumentException for an unknown job id or variant name
	 * @throws PackException when packs are off or the CV cannot be prepared
	 */
	public Result build(String postingId, String requestedVariant, String suppliedNote) {
		Staged staged = prepare(postingId == null ? null : jobOf(postingId), requestedVariant, suppliedNote);
		try {
			return commit(staged, false).orElseThrow();
		}
		finally {
			cleanUp(staged);
		}
	}

	/** A build's output, complete in its staging folder and not yet in the pack folder. */
	private record Staged(JobDetails.Detail job, Path staging, Map<String, Path> outputs, List<String> files,
			VariantChooser.Choice choice, String headline, PackDrafter.Draft draft, String note, boolean noteSupplied,
			List<String> warnings, Originals originals, java.util.concurrent.atomic.AtomicBoolean keep) {
	}

	/** Everything slow: choosing, drafting, editing and rendering, all inside a fresh staging folder. */
	private Staged prepare(String jobId, String requestedVariant, String suppliedNote) {
		ProfileState state = profiles.current();
		if (!state.ok()) {
			throw new PackException("Application packs need a valid profile.yaml: " + state.error());
		}
		CandidateProfile profile = state.profile();
		List<CvVariant> usable = profile.cvVariants()
			.entries()
			.stream()
			.filter(CvVariant::usable)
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
		originals.firstUnder(root).ifPresent(cv -> {
			throw new PackException("The applications folder " + root + " contains your CV " + cv
					+ ". Packs are not built there, so that nothing is ever written next to your CVs: set "
					+ "JOBHUNTR_APPLICATIONS_DIR to a folder outside your CV folder.");
		});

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
			boolean noteSupplied = suppliedNote != null;
			String keptNote = suppliedNote == null ? keptNote(job.id()) : null;
			if (suppliedNote != null) {
				draft = drafter.draft(in, false);
				note = suppliedNote;
				warnings.addAll(drafter.checkSupplied(in, suppliedNote));
			}
			else if (keptNote != null) {
				// The user's own note stays: a rebuild for another variant must not replace or lose it.
				draft = drafter.draft(in, false);
				note = keptNote;
				noteSupplied = true;
				warnings.add("Kept your own cover note (" + NOTE_FILE + "); pass cover_note to replace it, or delete "
						+ "the file and rebuild for a drafted one.");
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

			String cvBase = PackFolder.cvBaseName(profile.name(), job.title());
			Map<String, Path> outputs = new LinkedHashMap<>();
			outputs.put(cvBase + ".docx", cvDocx);
			if (cvPdf != null) {
				outputs.put(cvBase + ".pdf", cvPdf);
			}
			if (note != null && keptNote == null) {
				outputs.put(NOTE_FILE, Files.writeString(staging.resolve("note.md"), note, StandardCharsets.UTF_8));
			}
			outputs.put(JOB_FILE, Files.writeString(staging.resolve("job.md"), PackFolder.jobMarkdown(job),
					StandardCharsets.UTF_8));
			List<String> files = PackFolder.generatedFiles(cvBase, cvPdf != null, note != null);
			return new Staged(job, staging, outputs, files, choice, headline, draft, note, noteSupplied, warnings,
					originals, new java.util.concurrent.atomic.AtomicBoolean());
		}
		catch (IOException e) {
			deleteQuietly(staging);
			throw new PackException("Could not build the pack for " + job.id() + ": " + e.getMessage());
		}
		catch (RuntimeException e) {
			deleteQuietly(staging);
			throw e;
		}
	}

	/** Moves a file; a seam so tests can make one move fail. */
	@FunctionalInterface
	interface Mover {

		void move(Path from, Path to) throws IOException;

	}

	/** Plain moves, never replacing: whatever a build replaces has been set aside first. */
	volatile Mover mover = (from, to) -> Files.move(from, to);

	/** Held only while a pack folder is written, never during drafting or rendering. */
	private final Object writeLock = new Object();

	/**
	 * Writes a staged build into the job's pack folder, all or nothing: the files it replaces or removes are
	 * first set aside in the staging folder, and on any failure the new files are taken out again, the
	 * old ones put back, and a folder this build created is removed.
	 * @param onlyIfAbsent skip (empty result) when the job has a folder by now
	 */
	private Optional<Result> commit(Staged s, boolean onlyIfAbsent) {
		synchronized (writeLock) {
			JobDetails.Detail job = s.job();
			Optional<Path> found = existing(job.id());
			if (onlyIfAbsent && (stopping || Thread.currentThread().isInterrupted())) {
				throw new PackException("stopped at shutdown"); // possibly half-made: write nothing
			}
			if (onlyIfAbsent && found.isPresent()) {
				return Optional.empty();
			}
			Path folder = found.orElse(root.resolve(PackFolder.folderName(job.company(), job.title(), job.id())));
			boolean created = !Files.isDirectory(folder);
			List<String> warnings = new ArrayList<>(s.warnings());

			// Every target is checked before anything changes.
			Map<Path, Path> moves = new LinkedHashMap<>();
			for (var e : s.outputs().entrySet()) {
				moves.put(e.getValue(), target(folder, e.getKey(), s.originals()));
			}
			Path manifestFile = target(folder, PackManifest.FILE, s.originals());
			List<Path> replaced = new ArrayList<>(moves.values());
			replaced.add(manifestFile);
			if (!created) {
				PackManifest.read(folder).ifPresent(previous -> {
					for (String name : previous.files()) {
						if (s.files().contains(name)) {
							continue;
						}
						try {
							replaced.add(target(folder, name, s.originals()));
						}
						catch (PackException e) {
							warnings.add("pack.json lists \"" + name
									+ "\", which is not a file of this pack; it was left alone.");
						}
					}
				});
			}

			List<Path[]> setAside = new ArrayList<>();
			List<Path> movedIn = new ArrayList<>();
			boolean manifestWritten = false;
			try {
				Files.createDirectories(folder);
				Path backup = Files.createDirectories(s.staging().resolve("previous"));
				for (Path p : replaced) {
					// On a case-insensitive disk two names may be one file: set aside once, by whichever comes first.
					if (Files.exists(p, LinkOption.NOFOLLOW_LINKS)) {
						Path b = backup.resolve(String.valueOf(setAside.size()));
						mover.move(p, b);
						setAside.add(new Path[] { p, b });
					}
				}
				for (var m : moves.entrySet()) {
					mover.move(m.getKey(), m.getValue());
					movedIn.add(m.getValue());
				}
				manifestWritten = true;
				PackDrafter.Draft d = s.draft();
				new PackManifest(job.id(), s.choice().variant().name(), s.choice().requested(), s.choice().scores(),
						s.headline(), d.promptVersion(), d.model(), Instant.now(), s.files(), warnings, s.noteSupplied())
					.write(folder);
				return Optional.of(new Result(nameAfterJob(folder, job).toAbsolutePath(), s.files(), s.choice().variant().name(),
						s.headline(), s.note(), warnings));
			}
			catch (IOException | RuntimeException e) {
				if (manifestWritten) {
					movedIn.add(manifestFile);
				}
				if (!undo(folder, created, movedIn, setAside)) {
					// The only copies of some old files are in the staging folder: keep it, and say where.
					s.keep().set(true);
					Path previous = s.staging().resolve("previous");
					writeIndex(previous, setAside);
					throw new PackException("Could not write the pack for " + job.id() + ": " + e.getMessage()
							+ ". Some files of the previous pack could not be put back; they are kept in " + previous
							+ " (index.txt there says where each belongs).");
				}
				if (e instanceof RuntimeException re) {
					throw re;
				}
				throw new PackException("Could not write the pack for " + job.id() + " (the previous pack was kept): "
						+ e.getMessage());
			}
		}
	}

	/**
	 * Renames a folder named after a copy to the job's own name, once it holds the job's pack: the copy may
	 * turn out to be another job, and must not take the pack along. Failing that, the folder stays usable.
	 */
	private Path nameAfterJob(Path folder, JobDetails.Detail job) {
		if (PackFolder.find(root, job.id()).isPresent()) {
			return folder;
		}
		try {
			return Files.move(folder, root.resolve(PackFolder.folderName(job.company(), job.title(), job.id())));
		}
		catch (IOException e) {
			log.warn("Could not rename {} after its job {}: {}", folder, job.id(), e.getMessage());
			return folder;
		}
	}

	/**
	 * Takes the new files out, puts the old ones back, and removes a folder this build created.
	 * @return false when some old file could not be put back (it is still in the staging folder)
	 */
	private boolean undo(Path folder, boolean created, List<Path> movedIn, List<Path[]> setAside) {
		boolean restored = true;
		for (Path p : movedIn) {
			try {
				Files.deleteIfExists(p);
			}
			catch (IOException e) {
				log.warn("Could not remove {} after a failed pack write: {}", p, e.getMessage());
			}
		}
		for (int i = setAside.size() - 1; i >= 0; i--) {
			Path[] pair = setAside.get(i);
			try {
				mover.move(pair[1], pair[0]);
			}
			catch (IOException e) {
				log.warn("Could not restore {} after a failed pack write: {}", pair[0], e.getMessage());
				restored = false;
			}
		}
		if (created) {
			try {
				Files.deleteIfExists(folder);
			}
			catch (IOException e) {
				log.warn("Could not remove {} after a failed pack write: {}", folder, e.getMessage());
			}
		}
		return restored;
	}

	/** Lists the set-aside files and where each belongs, for the user to put back by hand. */
	private static void writeIndex(Path dir, List<Path[]> setAside) {
		StringBuilder index = new StringBuilder();
		for (Path[] pair : setAside) {
			if (Files.exists(pair[1], LinkOption.NOFOLLOW_LINKS)) {
				index.append(pair[1].getFileName()).append(" -> ").append(pair[0]).append('\n');
			}
		}
		try {
			Files.writeString(dir.resolve("index.txt"), index);
		}
		catch (IOException e) {
			log.warn("Could not write {}: {}; set-aside files: {}", dir.resolve("index.txt"), e.getMessage(), index);
		}
	}

	/** The note in the job's pack if pack.json says the user supplied it and it is still there, else null. */
	private String keptNote(String jobId) {
		Optional<Path> folder = existing(jobId);
		if (folder.isEmpty()) {
			return null;
		}
		boolean supplied = PackManifest.read(folder.get())
			.filter(m -> m.noteSupplied() && m.files().contains(NOTE_FILE))
			.isPresent();
		Path file = folder.get().resolve(NOTE_FILE);
		if (!supplied || Files.isSymbolicLink(file) || !Files.isRegularFile(file)) {
			return null;
		}
		try {
			return Files.readString(file, StandardCharsets.UTF_8);
		}
		catch (IOException e) {
			return null;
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

	/** Records a failed queued build in a new folder, under the write lock; never over an existing one. */
	private void recordFailure(String jobId, String message) {
		synchronized (writeLock) {
			Path folder = null;
			try {
				JobDetails.Detail job = details.find(jobId).orElse(null);
				ProfileState state = profiles.current();
				if (job == null || !state.ok() || existing(jobId).isPresent()) {
					return;
				}
				Originals originals = Originals.of(state.profile(), state.path());
				if (originals.firstUnder(root).isPresent()) {
					return; // never write into a folder holding the CVs; the log has the reason
				}
				Path candidate = root.resolve(PackFolder.folderName(job.company(), job.title(), job.id()));
				Path jobFile = target(candidate, JOB_FILE, originals);
				target(candidate, PackManifest.FILE, originals);
				folder = Files.createDirectories(candidate);
				Files.writeString(jobFile, PackFolder.jobMarkdown(job));
				new PackManifest(jobId, null, false, Map.of(), null, null, null, Instant.now(),
						List.of(JOB_FILE, PackManifest.FILE), List.of("The pack could not be built: " + message
								+ " Fix this, then call prepare_application to build it."), false)
					.write(folder);
			}
			catch (IOException | RuntimeException e) {
				log.warn("Could not record the failed pack build for {}: {}", jobId, e.getMessage());
				deleteQuietly(folder); // a half-written record would stop the job ever being queued again
			}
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

		/**
		 * A configured CV inside {@code root} (or in a folder below it), if any. Paths are compared as text and
		 * then, for folders that exist, as files, so a root spelled in another case (macOS) or through a
		 * link still matches.
		 */
		Optional<Path> firstUnder(Path root) {
			Path r = root.toAbsolutePath().normalize();
			List<Path> roots = new ArrayList<>(List.of(r));
			try {
				roots.add(root.toRealPath());
			}
			catch (IOException e) {
				// root does not exist yet
			}
			boolean rootExists = Files.isDirectory(r);
			for (Path p : paths) {
				if (roots.stream().anyMatch(p::startsWith)) {
					return Optional.of(p);
				}
				if (!rootExists) {
					continue;
				}
				for (Path a = p.getParent(); a != null; a = a.getParent()) {
					try {
						if (Files.isDirectory(a) && Files.isSameFile(a, r)) {
							return Optional.of(p);
						}
					}
					catch (IOException e) {
						return Optional.of(p); // cannot tell: refuse
					}
				}
			}
			return Optional.empty();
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
