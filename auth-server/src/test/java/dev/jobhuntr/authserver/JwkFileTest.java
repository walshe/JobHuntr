package dev.jobhuntr.authserver;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import com.nimbusds.jose.jwk.RSAKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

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

}
