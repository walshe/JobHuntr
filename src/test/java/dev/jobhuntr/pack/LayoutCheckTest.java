package dev.jobhuntr.pack;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

/** application-pack spec, "Headline keeps the layout" (design D6b). All CVs are fictional. */
class LayoutCheckTest {

	static final String HEADLINE = "Platform Engineer  |  Payments Systems, Go, Postgres";

	@TempDir
	Path dir;

	@Test
	void headlineOnOneLineAndSamePageCountPasses() throws IOException {
		Path edited = pdf("edited.pdf", List.of(List.of("Alex Example", "Platform Engineer | Payments Systems, Go, Postgres")));
		Path unedited = pdf("unedited.pdf", List.of(List.of("Alex Example", "Software Engineer | Payments")));

		LayoutCheck.Result r = LayoutCheck.check(edited, unedited, HEADLINE);

		assertThat(r.ok()).isTrue();
		assertThat(r.headlineOnOneLine()).isTrue();
		assertThat(r.pages()).isEqualTo(1);
	}

	@Test
	void wrappedHeadlineFails() throws IOException {
		Path edited = pdf("edited.pdf",
				List.of(List.of("Alex Example", "Platform Engineer  |  Payments Systems,", "Go, Postgres")));
		Path unedited = pdf("unedited.pdf", List.of(List.of("Alex Example")));

		LayoutCheck.Result r = LayoutCheck.check(edited, unedited, HEADLINE);

		assertThat(r.headlineOnOneLine()).isFalse();
		assertThat(r.problems()).containsExactly("the headline did not fit on one line");
	}

	/** A role-only headline that wrapped must not be "found" inside another line, such as a job entry. */
	@Test
	void sameTextElsewhereDoesNotCountAsTheHeadline() throws IOException {
		Path edited = pdf("edited.pdf", List.of(List.of("Alex Example", "Senior Software", "Engineer",
				"Senior Software Engineer, Example Ltd 2019 - 2023")));
		Path unedited = pdf("unedited.pdf", List.of(List.of("x")));

		assertThat(LayoutCheck.check(edited, unedited, "Senior Software Engineer").headlineOnOneLine()).isFalse();
	}

	@Test
	void extraPageFails() throws IOException {
		Path edited = pdf("edited.pdf", List.of(List.of(HEADLINE), List.of("more"), List.of("spill")));
		Path unedited = pdf("unedited.pdf", List.of(List.of("x"), List.of("more")));

		LayoutCheck.Result r = LayoutCheck.check(edited, unedited, HEADLINE);

		assertThat(r.problems()).containsExactly("the CV has 3 pages instead of 2");
	}

	/** Spec scenario "Converter version changes the page count": the reference is the same converter's render. */
	@Test
	void samePageCountPassesEvenWhenLongerThanTheUsersOwnPdf() throws IOException {
		Path edited = pdf("edited.pdf", List.of(List.of(HEADLINE), List.of("b"), List.of("c")));
		Path unedited = pdf("unedited.pdf", List.of(List.of("a"), List.of("b"), List.of("c")));

		assertThat(LayoutCheck.check(edited, unedited, HEADLINE).ok()).isTrue();
	}

	/** With LibreOffice: a role that fits passes, and one that wraps the headline is caught. */
	@Test
	void realRenderCatchesARoleThatWraps() throws IOException {
		PdfRenderer renderer = new PdfRenderer(System.getenv("JOBHUNTR_SOFFICE"), dir.resolve("lo-profile"),
				Duration.ofSeconds(120));
		assumeThat(renderer.available()).as("LibreOffice installed").isTrue();
		Path cv = FictionalCv.write(dir.resolve("cv.docx"));
		Path unedited = renderer.render(cv, dir.resolve("unedited.pdf")).pdf();

		String fits = HeadlineEditor.edit(cv, dir.resolve("fits.docx"), "backend", FictionalCv.HEADLINE,
				"Platform Engineer");
		Path fitsPdf = renderer.render(dir.resolve("fits.docx"), dir.resolve("fits.pdf")).pdf();
		assertThat(LayoutCheck.check(fitsPdf, unedited, fits).ok()).isTrue();

		String wraps = HeadlineEditor.edit(cv, dir.resolve("wraps.docx"), "backend", FictionalCv.HEADLINE,
				"Principal Distributed Payments Platform Reliability and Infrastructure Engineer");
		Path wrapsPdf = renderer.render(dir.resolve("wraps.docx"), dir.resolve("wraps.pdf")).pdf();
		LayoutCheck.Result r = LayoutCheck.check(wrapsPdf, unedited, wraps);
		assertThat(r.headlineOnOneLine()).isFalse();
		assertThat(r.problems()).contains("the headline did not fit on one line");
	}

	@Test
	void ligaturesSoftHyphensAndSpacingDontCountAsWrapping() {
		assertThat(LayoutCheck.squash("Sta\uFB00 Engineer\u00AD |\u00A0Pro\uFB01les"))
			.isEqualTo(LayoutCheck.squash("Staff Engineer | Profiles"));
	}

	/** One PDF page per list, one text line per string. */
	private Path pdf(String name, List<List<String>> pages) throws IOException {
		Path file = dir.resolve(name);
		try (PDDocument doc = new PDDocument()) {
			PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
			for (List<String> lines : pages) {
				PDPage page = new PDPage();
				doc.addPage(page);
				try (PDPageContentStream text = new PDPageContentStream(doc, page)) {
					text.beginText();
					text.setFont(font, 11);
					text.newLineAtOffset(50, 700);
					for (String line : lines) {
						text.showText(line);
						text.newLineAtOffset(0, -16);
					}
					text.endText();
				}
			}
			doc.save(file.toFile());
		}
		return file;
	}

}
