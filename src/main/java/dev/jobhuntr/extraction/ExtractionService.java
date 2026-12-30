package dev.jobhuntr.extraction;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import dev.jobhuntr.domain.Engagement;
import dev.jobhuntr.embedding.LocalEmbedder;
import dev.jobhuntr.ingestion.PostedDate;
import dev.jobhuntr.ingestion.RawDocument;
import dev.jobhuntr.ingestion.run.RunStep;
import dev.jobhuntr.ingestion.run.SourceCounts;
import dev.jobhuntr.normalise.RateNormaliser;
import dev.jobhuntr.normalise.Regions;
import dev.jobhuntr.normalise.SkillNormaliser;
import dev.jobhuntr.store.NormalisedPosting;
import dev.jobhuntr.store.PostingStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Extracts a source's PENDING raw documents after each fetch (posting-extraction spec): LLM extraction,
 * normalisation, embedding, then posting upsert. Non-jobs are marked SKIPPED, failures FAILED with the
 * error. Refuses to run without an API key, leaving documents PENDING for a later run.
 */
@Service
public class ExtractionService implements RunStep {

	private static final Logger log = LoggerFactory.getLogger(ExtractionService.class);

	static final int MAX_DESCRIPTION = 20_000;

	static final String NO_KEY = "extraction not run: OPENROUTER_API_KEY is not set, documents stay PENDING";

	private final Extractor extractor;

	private final ExtractionConfigCheck config;

	private final RateNormaliser rates;

	private final SkillNormaliser skills;

	private final Regions regions;

	private final LocalEmbedder embedder;

	private final PostingStore postings;

	private final JdbcClient jdbc;

	private final TransactionTemplate tx;

	private final Clock clock;

	private final int concurrency;

	public ExtractionService(Extractor extractor, ExtractionConfigCheck config, RateNormaliser rates,
			SkillNormaliser skills, Regions regions, LocalEmbedder embedder, PostingStore postings, JdbcClient jdbc,
			TransactionTemplate tx, Clock clock, @Value("${jobhuntr.extraction.concurrency:4}") int concurrency) {
		this.extractor = extractor;
		this.config = config;
		this.rates = rates;
		this.skills = skills;
		this.regions = regions;
		this.embedder = embedder;
		this.postings = postings;
		this.jdbc = jdbc;
		this.tx = tx;
		this.clock = clock;
		this.concurrency = Math.max(1, concurrency);
	}

	enum Result {

		NEW, UPDATED, SKIPPED, FAILED,
		/** Temporary LLM failure (rate limit, 5xx, timeout): the document stays PENDING for the next run. */
		DEFERRED,
		/**
		 * A settings error (key, credits, model), or not tried because one was seen in this run: the
		 * document stays PENDING, and the run reports the problem once per source (llm-key-errors D2).
		 */
		STOPPED

	}

	/** A queued document plus when its listing was first fetched and last seen. */
	record Pending(long id, RawDocument doc, Instant lastSeenAt) {
	}

	/** Stored on a posting whose source document no longer extracts to a job (search can hide these). */
	public static final String NOT_A_JOB_WARNING = "NOT_A_JOB: the source document no longer describes a job";

	@Override
	public List<String> afterFetch(String runId, SourceCounts counts, Consumer<String> progress) {
		List<Pending> pending = pending(counts.source);
		if (pending.isEmpty()) {
			return List.of();
		}
		if (!config.apiKeyConfigured()) {
			// Not a source error: fetching worked. The documents wait for a run with a key.
			log.warn("{}: {} ({} documents)", counts.source, NO_KEY, pending.size());
			progress.accept(counts.source + ": " + NO_KEY + " (" + pending.size() + ")");
			return List.of();
		}
		String stoppedBy = stoppedBy(runId);
		if (stoppedBy != null) {
			return List.of(stoppedMessage(stoppedBy, pending.size()));
		}
		try {
			embedder.embed("warm-up"); // fail before paying for LLM calls if the local model can't load
		}
		catch (RuntimeException | LinkageError e) {
			return List.of("extraction not run: embedding model unavailable (" + e.getMessage()
					+ "), documents stay PENDING");
		}
		progress.accept(counts.source + ": extracting " + pending.size());
		AtomicInteger done = new AtomicInteger();
		AtomicInteger stopped = new AtomicInteger();
		List<String> problems = new ArrayList<>();
		try (ExecutorService pool = Executors.newFixedThreadPool(concurrency)) {
			List<Future<?>> futures = new ArrayList<>();
			for (Pending p : pending) {
				futures.add(pool.submit(() -> {
					Result r = stoppedBy(runId) != null ? Result.STOPPED : extractOne(p, runId);
					synchronized (counts) {
						switch (r) {
							case NEW -> {
								counts.extracted++;
								counts.newJobs++;
							}
							case UPDATED -> counts.extracted++;
							case FAILED, DEFERRED -> counts.failed++;
							case STOPPED -> stopped.incrementAndGet();
							case SKIPPED -> {
							}
						}
					}
					int n = done.incrementAndGet();
					if (n % 10 == 0 || n == pending.size()) {
						progress.accept(counts.source + ": " + n + "/" + pending.size() + " extracted");
					}
				}));
			}
			for (Future<?> f : futures) {
				try {
					f.get();
				}
				catch (Exception e) {
					problems.add("extraction task failed: " + e.getMessage());
				}
			}
		}
		String stopReason = stoppedBy(runId);
		if (stopReason != null && stopped.get() > 0) {
			problems.add(stoppedMessage(stopReason, stopped.get()));
		}
		return problems;
	}

	/** The run stopped by a settings error, and its message; one at a time is enough (runs are serial). */
	private volatile String[] stoppedRun;

	private String stoppedBy(String runId) {
		String[] s = stoppedRun;
		return s != null && s[0].equals(runId) ? s[1] : null;
	}

	private static String stoppedMessage(String problem, int left) {
		return RunStep.NOT_A_FETCH_PROBLEM + " " + problem + " " + left + (left == 1 ? " document stays" : " documents stay")
				+ " PENDING for the next run.";
	}

	List<Pending> pending(String source) {
		return jdbc.sql("""
				select id, source, source_ref, url, fetched_at, last_seen_at, content_type, body, content_hash
				  from raw_document where source = :s and extraction_state = 'PENDING' order by id""")
			.param("s", source)
			.query((rs, i) -> new Pending(rs.getLong("id"),
					new RawDocument(rs.getString("source"), rs.getString("source_ref"), rs.getString("url"),
							rs.getTimestamp("fetched_at").toInstant(), rs.getString("content_type"), rs.getString("body"),
							rs.getString("content_hash")),
					rs.getTimestamp("last_seen_at").toInstant()))
			.list();
	}

	Result extractOne(Pending p) {
		return extractOne(p, null);
	}

	Result extractOne(Pending p, String runId) {
		String version = extractor.version();
		try {
			LlmExtractor.Outcome o = extractor.extract(p.doc());
			if (!o.ok() && o.settingsError()) {
				// Not temporary: nothing succeeds until the user changes the setting. Stop the run, keep the
				// document for the run after the fix (llm-key-errors D2, D3).
				jdbc.sql("update raw_document set error = :e where id = :id")
					.param("e", o.error())
					.param("id", p.id())
					.update();
				if (runId != null && stoppedBy(runId) == null) {
					stoppedRun = new String[] { runId, o.error() };
					log.warn("Extraction stopped for run {}: {}", runId, o.error());
				}
				return Result.STOPPED;
			}
			if (!o.ok() && o.retryable()) {
				jdbc.sql("update raw_document set error = :e where id = :id")
					.param("e", "temporary, will retry: " + o.error())
					.param("id", p.id())
					.update();
				return Result.DEFERRED;
			}
			if (!o.ok()) {
				mark(p.id(), "FAILED", version, o.error());
				return Result.FAILED;
			}
			if (!o.posting().isJobPosting()) {
				tx.executeWithoutResult(s -> {
					postings.lock(); // before any posting row, as status changes do
					mark(p.id(), "SKIPPED", version, null);
					flagNoLongerAJob(p.id(), version);
				});
				return Result.SKIPPED;
			}
			NormalisedPosting n = normalise(o.posting(), p.doc());
			float[] embedding = embedder.embed(n.embeddingText());
			for (int attempt = 1;; attempt++) {
				try {
					Boolean isNew = tx.execute(s -> {
						boolean inserted = postings.upsert(p.id(), p.doc().source(), p.doc().sourceRef(), p.doc().url(),
								n, embedding, version, p.doc().fetchedAt(), p.lastSeenAt());
						mark(p.id(), "DONE", version, null);
						return inserted;
					});
					return Boolean.TRUE.equals(isNew) ? Result.NEW : Result.UPDATED;
				}
				catch (DuplicateKeyException e) {
					// A jp_ id collision aborts the transaction, so the retry is a fresh transaction (new id).
					if (attempt == 3) {
						throw e;
					}
				}
			}
		}
		catch (RuntimeException | LinkageError e) {
			// LinkageError: a native library (ONNX Runtime, tokenizer) failed to load.
			log.warn("Extraction of raw document {} failed", p.id(), e);
			mark(p.id(), "FAILED", version, e.getClass().getSimpleName() + ": " + e.getMessage());
			return Result.FAILED;
		}
	}

	/** An existing posting keeps the user's status and notes but is flagged, not left looking live. */
	private void flagNoLongerAJob(long rawId, String version) {
		jdbc.sql("""
				update job_posting
				   set extraction_warnings = case when :w = any(extraction_warnings) then extraction_warnings
				                                  else array_append(extraction_warnings, :w) end,
				       extractor_version = :v
				 where raw_document_id = :id""")
			.param("w", NOT_A_JOB_WARNING)
			.param("v", version)
			.param("id", rawId)
			.update();
		postings.relinkClosed(rawId);
	}

	private void mark(long id, String state, String version, String error) {
		jdbc.sql("update raw_document set extraction_state = :st, extractor_version = :v, error = :e where id = :id")
			.param("st", state)
			.param("v", version)
			.param("e", error)
			.param("id", id)
			.update();
	}

	NormalisedPosting normalise(ExtractedPosting x, RawDocument doc) {
		List<String> warnings = new ArrayList<>(x.warnings() == null ? List.of() : x.warnings());
		Engagement engagement = x.engagement() == null ? Engagement.UNKNOWN : x.engagement();
		if (engagement == Engagement.UNKNOWN && warnings.stream().noneMatch(w -> w.toLowerCase(Locale.ROOT).contains("engagement"))) {
			warnings.add("engagement not stated");
		}
		ExtractedPosting.RateConfidence confidence = x.rateConfidence() == null ? ExtractedPosting.RateConfidence.NONE
				: x.rateConfidence();
		String currency = x.currency() == null ? null : x.currency().toUpperCase(Locale.ROOT);
		RateNormaliser.Result rate = rates.normalise(x.rateMin(), x.rateMax(), currency, x.ratePeriod(), confidence);
		warnings.addAll(rate.warnings());
		Regions.Result region = regions.normalise(x.allowedRegions());
		warnings.addAll(region.warnings());
		String description = ExtractionInput.toText(doc);
		return new NormalisedPosting(truncate(x.title().trim(), 300), blankToNull(x.company()), engagement.name(),
				x.workMode() == null ? "UNKNOWN" : x.workMode().name(), blankToNull(x.rateText()), decimal(x.rateMin()),
				decimal(x.rateMax()), currency, x.ratePeriod() == null ? null : x.ratePeriod().name(), rate.usdDayEst(),
				confidence.name(),
				x.remoteScope() == null ? "UNCLEAR" : x.remoteScope().name(), region.regions(), blankToNull(x.tzOverlap()),
				skills.normalise(x.skills()), x.summary() == null ? null : truncate(x.summary().trim(), 200),
				truncate(description, MAX_DESCRIPTION), PostedDate.of(doc), List.copyOf(warnings));
	}

	/**
	 * Queues every extracted, skipped or failed document of the given sources whose extractor version
	 * differs from the current one, so a run re-extracts it from the stored body without refetching
	 * (posting-extraction spec). Limited to sources a run will process, so nothing is left queued.
	 */
	public int requeueOutdated(java.util.Collection<String> sources) {
		if (sources.isEmpty()) {
			return 0;
		}
		return jdbc.sql("""
				update raw_document set extraction_state = 'PENDING', error = null
				 where extraction_state in ('DONE', 'SKIPPED', 'FAILED') and extractor_version is distinct from :v
				   and source = any(:sources)""")
			.param("v", extractor.version())
			.param("sources", sources.toArray(String[]::new))
			.update();
	}

	private static BigDecimal decimal(Double d) {
		return d == null ? null : BigDecimal.valueOf(d);
	}

	private static String blankToNull(String s) {
		return s == null || s.isBlank() ? null : s.trim();
	}

	private static String truncate(String s, int max) {
		return s.length() <= max ? s : s.substring(0, max - 1) + "…";
	}


}
