package dev.jobhuntr.mcp;

import java.time.Duration;

import dev.jobhuntr.ingestion.run.RunProgress;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** The ingestion thread hands progress over without ever waiting on the client (code review, PR #6). */
class ProgressQueueTest {

	@Test
	void acceptNeverBlocksEvenWhenNobodyDrains() {
		RunTools.ProgressQueue q = new RunTools.ProgressQueue();
		assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
			for (int i = 0; i < 10 * RunTools.ProgressQueue.CAPACITY; i++) {
				q.accept(new RunProgress("run_1", "fast", "step " + i, 0, 1));
			}
		});
		assertThat(q.events).hasSize(RunTools.ProgressQueue.CAPACITY);
		assertThat(q.events.peek().message()).isEqualTo("step 0");
	}

}
