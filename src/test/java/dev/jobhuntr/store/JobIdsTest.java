package dev.jobhuntr.store;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JobIdsTest {

	@Test
	void generatedIdsMatchTheFormat() {
		for (int i = 0; i < 1000; i++) {
			assertThat(JobIds.next()).matches(JobIds.PATTERN);
		}
	}

	@Test
	void generatedIdsAreDistinct() {
		Set<String> ids = new HashSet<>();
		for (int i = 0; i < 10_000; i++) {
			ids.add(JobIds.next());
		}
		assertThat(ids).hasSizeGreaterThan(9_990);
	}

	@Test
	void validation() {
		assertThat(JobIds.isValid("jp_7f3k2q")).isTrue();
		assertThat(JobIds.isValid("jp_7F3K2Q")).isFalse();
		assertThat(JobIds.isValid("jp_7f3k2")).isFalse();
		assertThat(JobIds.isValid("job_7f3k2q")).isFalse();
		assertThat(JobIds.isValid(null)).isFalse();
	}

}
