package dev.jobhuntr.authserver;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.attribute.PosixFilePermissions;
import java.text.ParseException;
import java.util.UUID;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The token signing key, kept in a file so tokens stay valid across restarts (design D6). Generated on
 * first start as RSA 2048 with owner-only permissions (directory 700, file 600), outside the repository.
 * It is a secret: anyone with it can mint tokens JobHuntr accepts.
 */
final class JwkFile {

	private static final Logger log = LoggerFactory.getLogger(JwkFile.class);

	private JwkFile() {
	}

	static RSAKey loadOrCreate(Path file) {
		try {
			if (Files.exists(file) && Files.size(file) > 0) {
				return RSAKey.parse(Files.readString(file));
			}
			RSAKey key = new RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate();
			Path dir = file.toAbsolutePath().getParent();
			if (!Files.exists(dir)) {
				Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
			}
			// Written in full to a private temp file, then linked into place in one step: an interrupted
			// first start never leaves a half-written key, and unlike a move, the link fails rather than
			// replacing a key another start has just put there.
			Path temp = Files.createTempFile(dir, ".jwk-", ".tmp",
					PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
			try {
				Files.writeString(temp, key.toJSONString());
				if (Files.exists(file) && Files.size(file) == 0) {
					Files.delete(file); // left by an interrupted start; a link is never empty
				}
				Files.createLink(file, temp);
			}
			catch (FileAlreadyExistsException ex) {
				return RSAKey.parse(Files.readString(file)); // another start won the race; use its key
			}
			finally {
				Files.deleteIfExists(temp);
			}
			log.info("Generated a new token signing key at {}", file);
			return key;
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Cannot read or create the signing key " + file, ex);
		}
		catch (ParseException | JOSEException ex) {
			throw new IllegalStateException("The signing key " + file + " is not a valid RSA JWK", ex);
		}
	}

}
