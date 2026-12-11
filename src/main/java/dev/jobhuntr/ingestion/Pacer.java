package dev.jobhuntr.ingestion;

import java.time.Duration;

/** Waits between requests to respect source rate limits; replaced by a no-op in tests. */
@FunctionalInterface
public interface Pacer {

	void pause(Duration d) throws InterruptedException;

	Pacer SLEEP = d -> Thread.sleep(d.toMillis());

}
