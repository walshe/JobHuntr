package dev.jobhuntr.pack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import dev.jobhuntr.profile.CandidateProfile;
import dev.jobhuntr.profile.ProfileService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/** application-pack spec, "Profile snapshot". The snapshot is fictional. */
class ProfileSnapshotTest {

	@TempDir
	Path dir;

	@Test
	void editedSnapshotIsUsedOnTheNextRead() throws IOException {
		Path snapshot = dir.resolve("snapshot.md");
		Files.writeString(snapshot, "# Alex Example\n\n- Go and Postgres since 2015\n");
		CandidateProfile p = profile("cv_snapshot: snapshot.md\n");

		assertThat(ProfileSnapshot.read(p, profileFile()).text()).contains("Go and Postgres").doesNotContain("Kafka");
		Files.writeString(snapshot, "- Kafka at Example Payments Ltd\n", java.nio.file.StandardOpenOption.APPEND);

		ProfileSnapshot s = ProfileSnapshot.read(p, profileFile());
		assertThat(s.text()).contains("Kafka at Example Payments Ltd");
		assertThat(s.warnings()).isEmpty();
	}

	@Test
	void missingSnapshotWarnsWithThePath() throws IOException {
		ProfileSnapshot s = ProfileSnapshot.read(profile("cv_snapshot: gone.md\n"), profileFile());

		assertThat(s.text()).isNull();
		assertThat(s.warnings()).singleElement()
			.satisfies(w -> assertThat(w).contains(dir.resolve("gone.md").toString())
				.contains("no such file")
				.contains("profile.yaml alone"));
	}

	@Test
	void unsetSnapshotWarns() throws IOException {
		ProfileSnapshot s = ProfileSnapshot.read(profile("home_country: IE\n"), profileFile());

		assertThat(s.text()).isNull();
		assertThat(s.warnings()).singleElement().satisfies(w -> assertThat(w).contains("cv_snapshot is not set"));
	}

	@Test
	void snapshotIsNeverWritten() throws IOException {
		Path snapshot = dir.resolve("snapshot.md");
		Files.writeString(snapshot, "facts");
		var before = Files.getLastModifiedTime(snapshot);

		ProfileSnapshot.read(profile("cv_snapshot: snapshot.md\n"), profileFile());

		assertThat(Files.readString(snapshot)).isEqualTo("facts");
		assertThat(Files.getLastModifiedTime(snapshot)).isEqualTo(before);
	}

	@Test
	void hugeSnapshotIsCutWithAWarning() throws IOException {
		Files.writeString(dir.resolve("big.md"), "x".repeat(ProfileSnapshot.MAX_CHARS + 10));

		ProfileSnapshot s = ProfileSnapshot.read(profile("cv_snapshot: big.md\n"), profileFile());

		assertThat(s.text()).hasSize(ProfileSnapshot.MAX_CHARS);
		assertThat(s.warnings()).singleElement().satisfies(w -> assertThat(w).contains("only the start was used"));
	}

	private Path profileFile() {
		return dir.resolve("profile.yaml");
	}

	private CandidateProfile profile(String yaml) throws IOException {
		Files.writeString(profileFile(), yaml);
		return new ProfileService(profileFile()).current().profile();
	}

}
