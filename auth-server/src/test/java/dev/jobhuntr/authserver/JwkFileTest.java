package dev.jobhuntr.authserver;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import com.nimbusds.jose.jwk.RSAKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The signing key file (spec, "Authorization server persistence"; design D6). */
class JwkFileTest {

	@TempDir
	Path dir;

	@Test
	void generatedOnceWithOwnerOnlyPermissionsThenReused() throws Exception {
		Path file = dir.resolve("auth-server/jwk.json");

		RSAKey first = JwkFile.loadOrCreate(file);
		RSAKey second = JwkFile.loadOrCreate(file);

		assertThat(second.getKeyID()).isEqualTo(first.getKeyID());
		assertThat(second.toRSAPublicKey()).isEqualTo(first.toRSAPublicKey());
		assertThat(first.isPrivate()).isTrue();
		assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file))).isEqualTo("rw-------");
		assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file.getParent()))).isEqualTo("rwx------");
	}

	@Test
	void emptyFileIsRefusedNotReplaced() throws Exception {
		Path file = dir.resolve("jwk.json");
		Files.createFile(file);

		assertThatThrownBy(() -> JwkFile.loadOrCreate(file)).isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("is empty")
			.hasMessageContaining("Delete it");
		assertThat(Files.size(file)).isZero();
	}

	@Test
	void noTempFileIsLeftBehind() throws Exception {
		Path file = dir.resolve("jwk.json");

		JwkFile.loadOrCreate(file);

		try (var files = Files.list(dir)) {
			assertThat(files).containsExactly(file);
		}
	}

	@Test
	void concurrentFirstStartsAgreeOnOneKey() throws Exception {
		Path file = dir.resolve("jwk.json");
		var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
		try {
			java.util.concurrent.Callable<RSAKey> start = () -> JwkFile.loadOrCreate(file);
			var keys = pool.invokeAll(java.util.Collections.nCopies(8, start));
			RSAKey onDisk = RSAKey.parse(Files.readString(file));
			for (var key : keys) {
				assertThat(key.get().getKeyID()).isEqualTo(onDisk.getKeyID());
			}
		}
		finally {
			pool.shutdown();
		}
	}

	@Test
	void existingKeyReadableByOthersIsMadeOwnerOnly() throws Exception {
		Path file = dir.resolve("jwk.json");
		RSAKey key = JwkFile.loadOrCreate(file);
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));

		RSAKey reloaded = JwkFile.loadOrCreate(file);

		assertThat(reloaded.getKeyID()).isEqualTo(key.getKeyID());
		assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file))).isEqualTo("rw-------");
	}

	@Test
	void newKeyInAnExistingOpenDirectoryIsStillOwnerOnly() throws Exception {
		Path open = Files.createDirectory(dir.resolve("open"),
				PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwxr-xr-x")));
		Path file = open.resolve("jwk.json");

		JwkFile.loadOrCreate(file); // logs a warning about the directory, which is left as the user made it

		assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file))).isEqualTo("rw-------");
		assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(open))).isEqualTo("rwxr-xr-x");
	}

}
