package dev.jobhuntr.authserver;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.text.ParseException;
import java.util.Set;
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

	/**
	 * An existing key that others could read (restored from a backup, say) is made owner-only again,
	 * with a warning: it may already have been copied, and deleting it makes a new one.
	 */
	private static void ownerOnly(Path file) throws IOException {
		Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(file);
		if (permissions.stream().anyMatch(permission -> !permission.name().startsWith("OWNER_"))) {
			Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
			log.warn("The signing key {} was readable by others ({}); made it owner-only. If others may have "
					+ "copied it, delete it and restart to make a new one (everyone then logs in again).", file,
					PosixFilePermissions.toString(permissions));
		}
		warnIfOpen(file.toAbsolutePath().getParent());
	}

	/** A directory we didn't create may be open to others; say so, but leave the user's directory alone. */
	private static void warnIfOpen(Path dir) throws IOException {
		Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(dir);
		if (permissions.stream().anyMatch(permission -> !permission.name().startsWith("OWNER_"))) {
			log.warn("The signing key's directory {} is open to others ({}); consider chmod 700.", dir,
					PosixFilePermissions.toString(permissions));
		}
	}

	static RSAKey loadOrCreate(Path file) {
		try {
			if (Files.exists(file)) {
				if (Files.size(file) == 0) {
					// Never written by this code, which links a complete file into place. Not deleted here:
					// two starts could both see it empty, and the second would replace a key the first is
					// already signing with.
					throw new IllegalStateException("The signing key " + file
							+ " is empty, perhaps left by an interrupted start. Delete it and start again.");
				}
				ownerOnly(file);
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
				Files.createLink(file, temp);
			}
			catch (FileAlreadyExistsException ex) {
				return RSAKey.parse(Files.readString(file)); // another start won the race; use its key
			}
			finally {
				Files.deleteIfExists(temp);
			}
			log.info("Generated a new token signing key at {}", file);
			warnIfOpen(dir);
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
