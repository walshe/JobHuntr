package dev.jobhuntr.pack;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Background pack builds for shortlisted jobs (application-pack spec "Pack on shortlisting"): one worker,
 * one build at a time. Callers queue after the status change is committed, so a build can neither delay
 * nor roll it back. A job whose folder already exists is not queued, and is skipped again at build time.
 *
 * <p>
 * The queue lives in memory. So that a restart loses nothing, startup queues again the jobs shortlisted
 * in the last {@code jobhuntr.packs.requeue-days} days (default 7, 0 for none) that have no pack folder;
 * older shortlistings are left alone, since each build is a paid LLM call (design D9a). On shutdown, a
 * build in progress is interrupted and writes nothing.
 */
@Component
public class PackQueue implements DisposableBean {

	private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PackQueue.class);

	private final PackBuilder builder;

	private final JdbcClient jdbc;

	private final int requeueDays;

	private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "pack-builder");
		t.setDaemon(true);
		return t;
	});

	/** Jobs queued and not yet built, so a second shortlisting in the meantime does not queue twice. */
	private final Set<String> pending = ConcurrentHashMap.newKeySet();

	public PackQueue(PackBuilder builder, JdbcClient jdbc, @Value("${jobhuntr.packs.requeue-days:7}") int requeueDays) {
		this.builder = builder;
		this.jdbc = jdbc;
		this.requeueDays = requeueDays;
	}

	/**
	 * Queues a build for each job without a pack folder; returns the ids queued (also those already
	 * waiting). Empty when packs are off.
	 */
	public List<String> queue(List<String> jobIds) {
		List<String> queued = new ArrayList<>();
		try {
			if (!jobIds.isEmpty() && builder.enabled()) {
				queueEach(jobIds, queued);
			}
		}
		catch (RuntimeException e) {
			// The status change is already stored: never let pack trouble turn it into an error.
			log.warn("Could not queue application packs for {}: {}", jobIds, e.getMessage());
		}
		return List.copyOf(queued);
	}

	private void queueEach(List<String> jobIds, List<String> queued) {
		for (String given : jobIds) {
			// A copy's id builds its job's pack; the result still lists the id as given.
			String id;
			try {
				id = builder.jobOf(given);
				if (builder.existing(id).isPresent()) {
					continue;
				}
			}
			catch (RuntimeException e) {
				// One failed lookup must not cost the other ids their packs.
				log.warn("Could not queue the application pack for {}: {}", given, e.getMessage());
				continue;
			}
			if (pending.add(id)) {
				try {
					worker.execute(() -> {
						try {
							builder.buildQueued(id);
						}
						finally {
							pending.remove(id);
						}
					});
				}
				catch (RejectedExecutionException e) {
					pending.remove(id); // shutting down
					continue;
				}
			}
			queued.add(given);
		}
	}

	/** Queues again the recent shortlistings a restart dropped (see the class comment). */
	@EventListener(ApplicationReadyEvent.class)
	public void requeueAfterStart() {
		if (requeueDays <= 0) {
			return;
		}
		try {
			if (!builder.enabled()) {
				return;
			}
			List<String> ids = jdbc.sql("""
					select distinct coalesce(p.duplicate_of, p.id) as job from job_posting p
					where p.status = 'SHORTLISTED'
					  and (select max(e.at) from job_status_event e where e.job_id = p.id and e.status = 'SHORTLISTED') >= :since
					order by job""")
				.param("since", java.sql.Timestamp.from(Instant.now().minus(Duration.ofDays(requeueDays))))
				.query(String.class)
				.list();
			List<String> queued = queue(ids);
			if (!queued.isEmpty()) {
				log.info("Queued application packs again after start for {} recently shortlisted jobs: {}",
						queued.size(), queued);
			}
		}
		catch (RuntimeException e) {
			log.warn("Could not queue application packs after start: {}", e.getMessage());
		}
	}

	/** Whether nothing is queued or building (for tests). */
	boolean idle() {
		return pending.isEmpty();
	}

	@Override
	public void destroy() {
		builder.stop();
		worker.shutdownNow();
		try {
			worker.awaitTermination(10, TimeUnit.SECONDS);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

}
