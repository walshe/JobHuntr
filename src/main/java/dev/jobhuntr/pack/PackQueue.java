package dev.jobhuntr.pack;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/**
 * Background pack builds for shortlisted jobs (application-pack spec "Pack on shortlisting"): one worker,
 * one build at a time. Callers queue after the status change is committed, so a build can neither delay
 * nor roll it back. A job whose folder already exists is not queued, and is skipped again at build time.
 */
@Component
public class PackQueue implements DisposableBean {

	private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PackQueue.class);

	private final PackBuilder builder;

	private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "pack-builder");
		t.setDaemon(true);
		return t;
	});

	/** Jobs queued and not yet built, so a second shortlisting in the meantime does not queue twice. */
	private final Set<String> pending = ConcurrentHashMap.newKeySet();

	public PackQueue(PackBuilder builder) {
		this.builder = builder;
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
		for (String id : jobIds) {
			if (builder.existing(id).isPresent()) {
				continue;
			}
			queued.add(id);
			if (pending.add(id)) {
				worker.execute(() -> {
					try {
						builder.buildQueued(id);
					}
					finally {
						pending.remove(id);
					}
				});
			}
		}
	}

	/** Whether nothing is queued or building (for tests). */
	boolean idle() {
		return pending.isEmpty();
	}

	@Override
	public void destroy() {
		worker.shutdownNow();
	}

}
