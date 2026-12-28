package dev.jobhuntr.pack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

/** application-pack spec, "PDF rendering". The real conversion is skipped where LibreOffice isn't installed. */
class PdfRendererTest {

	@TempDir
	Path dir;

	@Test
	void noConverterIsAWarningNamingTheSetting() throws IOException {
		PdfRenderer.Lookup none = PdfRenderer.locate(null, dir.toString(), List.of(dir.resolve("nowhere/soffice")));
		PdfRenderer renderer = new PdfRenderer(none, dir.resolve("lo-profile"), Duration.ofSeconds(5));

		PdfRenderer.Result r = renderer.render(FictionalCv.write(dir.resolve("cv.docx")), dir.resolve("cv.pdf"));

		assertThat(renderer.available()).isFalse();
		assertThat(r.ok()).isFalse();
		assertThat(r.warning()).contains("LibreOffice was not found").contains("JOBHUNTR_SOFFICE");
		assertThat(dir.resolve("cv.pdf")).doesNotExist();
	}

	@Test
	void configuredPathThatIsNotAProgramIsNamed() {
		PdfRenderer.Lookup bad = PdfRenderer.locate(dir.resolve("no-such-soffice").toString(), null, List.of());

		assertThat(bad.soffice()).isNull();
		assertThat(bad.problem()).contains("JOBHUNTR_SOFFICE is set to").contains("no-such-soffice");
	}

	@Test
	void configuredWinsThenPathThenBundle() throws IOException {
		Path configured = script(dir.resolve("a/soffice"), "exit 0");
		Path onPath = script(dir.resolve("b/soffice"), "exit 0");
		Path bundle = script(dir.resolve("c/soffice"), "exit 0");

		assertThat(PdfRenderer.locate(configured.toString(), onPath.getParent().toString(), List.of(bundle)).soffice())
			.isEqualTo(configured);
		assertThat(PdfRenderer.locate(" ", "/nowhere:" + onPath.getParent(), List.of(bundle)).soffice()).isEqualTo(onPath);
		assertThat(PdfRenderer.locate(null, "/nowhere", List.of(bundle)).soffice()).isEqualTo(bundle);
	}

	@Test
	void failedConversionIsAWarning() throws IOException {
		Path failing = script(dir.resolve("bin/soffice"), "echo 'Error: source file could not be loaded'; exit 1");
		PdfRenderer renderer = new PdfRenderer(new PdfRenderer.Lookup(failing, null), dir.resolve("lo-profile"),
				Duration.ofSeconds(10));

		PdfRenderer.Result r = renderer.render(FictionalCv.write(dir.resolve("cv.docx")), dir.resolve("cv.pdf"));

		assertThat(r.ok()).isFalse();
		assertThat(r.warning()).contains("could not convert cv.docx").contains("exit 1").contains("could not be loaded");
	}

	@Test
	void hungConverterTimesOut() throws IOException {
		Path hanging = script(dir.resolve("bin/soffice"), "sleep 30");
		PdfRenderer renderer = new PdfRenderer(new PdfRenderer.Lookup(hanging, null), dir.resolve("lo-profile"),
				Duration.ofMillis(500));

		PdfRenderer.Result r = renderer.render(FictionalCv.write(dir.resolve("cv.docx")), dir.resolve("cv.pdf"));

		assertThat(r.warning()).contains("took longer than");
	}

	/** Like soffice on Linux: the launcher waits on a child that does the work. Both must go. */
	@Test
	void timeoutKillsTheConvertersChildrenToo() throws Exception {
		Path pidFile = dir.resolve("child.pid");
		Path launcher = script(dir.resolve("bin/soffice"), "sleep 60 & echo $! > " + pidFile + "; wait");
		PdfRenderer renderer = new PdfRenderer(new PdfRenderer.Lookup(launcher, null), dir.resolve("lo-profile"),
				Duration.ofMillis(1500));

		PdfRenderer.Result r = renderer.render(FictionalCv.write(dir.resolve("cv.docx")), dir.resolve("cv.pdf"));

		assertThat(r.warning()).contains("took longer than");
		assertGone(Long.parseLong(Files.readString(pidFile).strip()));
	}

	@Test
	void interruptedBuildKillsTheConverter() throws Exception {
		Path pidFile = dir.resolve("child.pid");
		Path launcher = script(dir.resolve("bin/soffice"), "sleep 60 & echo $! > " + pidFile + "; wait");
		PdfRenderer renderer = new PdfRenderer(new PdfRenderer.Lookup(launcher, null), dir.resolve("lo-profile"),
				Duration.ofSeconds(60));
		Path cv = FictionalCv.write(dir.resolve("cv.docx"));
		PdfRenderer.Result[] result = new PdfRenderer.Result[1];
		Thread build = new Thread(() -> result[0] = renderer.render(cv, dir.resolve("cv.pdf")));

		build.start();
		for (int i = 0; i < 100 && !(Files.exists(pidFile) && Files.size(pidFile) > 0); i++) {
			Thread.sleep(50);
		}
		build.interrupt();
		build.join(10_000);

		assertThat(build.isAlive()).isFalse();
		assertThat(result[0].warning()).contains("interrupted");
		assertGone(Long.parseLong(Files.readString(pidFile).strip()));
	}

	private static void assertGone(long pid) throws InterruptedException {
		for (int i = 0; i < 50 && ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false); i++) {
			Thread.sleep(100);
		}
		assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)).as("child %d still running", pid)
			.isFalse();
	}

	@Test
	void realConversionWithItsOwnProfile() throws IOException {
		PdfRenderer renderer = new PdfRenderer(System.getenv("JOBHUNTR_SOFFICE"), dir.resolve("lo-profile"),
				Duration.ofSeconds(120));
		assumeThat(renderer.available()).as("LibreOffice installed").isTrue();

		PdfRenderer.Result r = renderer.render(FictionalCv.write(dir.resolve("cv.docx")), dir.resolve("out/CV.pdf"));

		assertThat(r.warning()).isNull();
		assertThat(r.pdf()).isEqualTo(dir.resolve("out/CV.pdf")).exists();
		try (PDDocument doc = Loader.loadPDF(r.pdf().toFile())) {
			assertThat(doc.getNumberOfPages()).isEqualTo(1);
			assertThat(new PDFTextStripper().getText(doc)).contains(FictionalCv.NAME);
		}
		assertThat(dir.resolve("lo-profile")).isDirectory();
		try (var left = Files.list(dir)) {
			assertThat(left.map(p -> p.getFileName().toString())).noneMatch(n -> n.startsWith(".pdf-"));
		}
	}

	private static Path script(Path file, String body) throws IOException {
		Files.createDirectories(file.getParent());
		Files.writeString(file, "#!/bin/sh\n" + body + "\n");
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
		return file;
	}

}
