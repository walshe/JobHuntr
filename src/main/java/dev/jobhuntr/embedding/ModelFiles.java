package dev.jobhuntr.embedding;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Downloads a model file once into a cache, verifying its SHA-256. */
final class ModelFiles {

	private static final Logger log = LoggerFactory.getLogger(ModelFiles.class);

	private ModelFiles() {
	}

	static Path cached(String uri, String sha256, Path target) throws IOException {
		if (Files.exists(target) && sha256(target).equals(sha256)) {
			return target;
		}
		Files.createDirectories(target.getParent());
		log.info("Downloading embedding model (~90 MB, once) to {}", target);
		Path tmp = Files.createTempFile(target.getParent(), "download", ".part");
		try {
			HttpClient http = HttpClient.newBuilder()
				.followRedirects(HttpClient.Redirect.NORMAL)
				.connectTimeout(Duration.ofSeconds(20))
				.build();
			HttpResponse<Path> resp = http.send(HttpRequest.newBuilder(URI.create(uri)).timeout(Duration.ofMinutes(10)).build(),
					HttpResponse.BodyHandlers.ofFile(tmp));
			if (resp.statusCode() != 200) {
				throw new IOException("HTTP " + resp.statusCode() + " downloading " + uri);
			}
			String actual = sha256(tmp);
			if (!actual.equals(sha256)) {
				throw new IOException("Checksum mismatch for " + uri + ": expected " + sha256 + ", got " + actual);
			}
			Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			return target;
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted downloading " + uri, e);
		}
		finally {
			Files.deleteIfExists(tmp);
		}
	}

	static String sha256(Path file) throws IOException {
		try (InputStream in = new DigestInputStream(Files.newInputStream(file), MessageDigest.getInstance("SHA-256"))) {
			MessageDigest md = ((DigestInputStream) in).getMessageDigest();
			in.transferTo(java.io.OutputStream.nullOutputStream());
			return HexFormat.of().formatHex(md.digest());
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

}
