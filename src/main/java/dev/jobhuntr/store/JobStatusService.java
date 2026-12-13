package dev.jobhuntr.store;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;

import dev.jobhuntr.domain.JobStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Status changes (job-store spec, "Status lifecycle"). Any status can follow any other; each real change
 * records a status event, and setting a posting to the status it already has changes nothing, so a
 * retried call is safe.
 */
@Service
public class JobStatusService {

	/** Outcome per id, in the order given (duplicates counted once). */
	public record StatusChange(List<String> updated, List<String> unchanged, List<String> notFound) {

	}

	private final JdbcClient jdbc;

	public JobStatusService(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * Sets {@code status} on each posting. Unknown (or malformed) ids are reported as not found and don't
	 * stop the others.
	 */
	@Transactional
	public StatusChange setStatus(List<String> ids, JobStatus status, String note) {
		String n = note == null || note.isBlank() ? null : note.strip();
		List<String> updated = new ArrayList<>();
		List<String> unchanged = new ArrayList<>();
		List<String> notFound = new ArrayList<>();
		for (String id : new LinkedHashSet<>(ids)) {
			if (id == null) {
				continue;
			}
			if (!JobIds.isValid(id)) {
				notFound.add(id);
				continue;
			}
			// The status test is in the update itself, so two concurrent identical calls can't both
			// record an event.
			Optional<String> changed = jdbc
				.sql("update job_posting set status = :s where id = :id and status <> :s returning id")
				.param("s", status.name())
				.param("id", id)
				.query(String.class)
				.optional();
			if (changed.isPresent()) {
				jdbc.sql("insert into job_status_event (job_id, status, note) values (:id, :s, :note)")
					.param("id", id)
					.param("s", status.name())
					.param("note", n)
					.update();
				updated.add(id);
			}
			else if (exists(id)) {
				unchanged.add(id);
			}
			else {
				notFound.add(id);
			}
		}
		return new StatusChange(List.copyOf(updated), List.copyOf(unchanged), List.copyOf(notFound));
	}

	private boolean exists(String id) {
		return jdbc.sql("select count(*) from job_posting where id = :id")
			.param("id", id)
			.query(Long.class)
			.single() > 0;
	}

}
