package dev.jobhuntr.pack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.wp.usermodel.HeaderFooterType;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** application-pack spec, "Headline edit preserves the CV". All CVs are generated and fictional. */
class HeadlineEditorTest {

	@TempDir
	Path dir;

	@Test
	void headlineSplitAcrossRunsBecomesOneBoldRunWithTheNewRole() throws IOException {
		Path cv = FictionalCv.write(dir.resolve("cv.docx"));

		String headline = HeadlineEditor.edit(cv, dir.resolve("out.docx"), "backend", FictionalCv.HEADLINE,
				"Platform Engineer");

		assertThat(headline).isEqualTo("Platform Engineer  |  Payments Systems, Go, Postgres");
		try (XWPFDocument doc = open(dir.resolve("out.docx"))) {
			XWPFParagraph p = doc.getParagraphs().get(1);
			assertThat(p.getText()).isEqualTo(headline);
			assertThat(p.getRuns()).singleElement().satisfies(run -> {
				assertThat(run.isBold()).isTrue();
				assertThat(run.getFontSizeAsDouble()).isEqualTo(12.0);
			});
		}
	}

	@Test
	void noOtherContentChanges() throws IOException {
		Path cv = FictionalCv.write(dir.resolve("cv.docx"));

		HeadlineEditor.edit(cv, dir.resolve("out.docx"), "backend", FictionalCv.HEADLINE, "Platform Engineer");

		try (XWPFDocument before = open(cv); XWPFDocument after = open(dir.resolve("out.docx"))) {
			List<String> a = xmlOfEveryParagraph(before);
			List<String> b = xmlOfEveryParagraph(after);
			assertThat(b).hasSameSizeAs(a);
			for (int i = 0; i < a.size(); i++) {
				if (i != 1) {
					assertThat(b.get(i)).as("paragraph %d", i).isEqualTo(a.get(i));
				}
			}
			assertThat(after.getTables().get(0).getRow(0).getCell(0).getText()).isEqualTo(FictionalCv.TABLE_TEXT);
			assertThat(after.getHeaderList().get(0).getText().strip()).isEqualTo(FictionalCv.HEADER);
		}
	}

	@Test
	void theUsersCvIsOnlyRead() throws IOException {
		Path cv = FictionalCv.write(dir.resolve("cv.docx"));
		byte[] original = Files.readAllBytes(cv);

		HeadlineEditor.edit(cv, dir.resolve("out.docx"), "backend", FictionalCv.HEADLINE, "Platform Engineer");
		assertThatThrownBy(() -> HeadlineEditor.edit(cv, cv, "backend", FictionalCv.HEADLINE, "X"))
			.hasMessageContaining("Refusing to overwrite");

		assertThat(Files.readAllBytes(cv)).isEqualTo(original);
	}

	@Test
	void headlineWithoutSpecialitiesIsReplacedByTheRole() throws IOException {
		Path cv = FictionalCv.write(dir.resolve("cv.docx"), "Senior Software Engineer", 3);

		String headline = HeadlineEditor.edit(cv, dir.resolve("out.docx"), "plain", "Senior Software Engineer",
				"Senior Platform Engineer");

		assertThat(headline).isEqualTo("Senior Platform Engineer");
		try (XWPFDocument doc = open(dir.resolve("out.docx"))) {
			assertThat(doc.getParagraphs().get(1).getText()).isEqualTo("Senior Platform Engineer");
		}
	}

	@Test
	void headlineIsMatchedIgnoringSurroundingWhitespace() throws IOException {
		Path cv = FictionalCv.write(dir.resolve("cv.docx"));

		String headline = HeadlineEditor.edit(cv, dir.resolve("out.docx"), "backend",
				"  " + FictionalCv.HEADLINE + "\n", "Platform Engineer");

		assertThat(headline).startsWith("Platform Engineer  |");
	}

	@Test
	void headlineInATableIsFound() throws IOException {
		Path cv = FictionalCv.write(dir.resolve("cv.docx"));

		HeadlineEditor.edit(cv, dir.resolve("out.docx"), "backend", FictionalCv.TABLE_TEXT, "Other Ltd");

		try (XWPFDocument doc = open(dir.resolve("out.docx"))) {
			assertThat(doc.getTables().get(0).getRow(0).getCell(0).getText()).isEqualTo("Other Ltd");
		}
	}

	@Test
	void missingHeadlineNamesTheVariantAndText() throws IOException {
		Path cv = FictionalCv.write(dir.resolve("cv.docx"));
		byte[] original = Files.readAllBytes(cv);

		assertThatThrownBy(() -> HeadlineEditor.edit(cv, dir.resolve("out.docx"), "backend",
				"Data Engineer  |  Spark", "Platform Engineer"))
			.isInstanceOf(HeadlineEditor.HeadlineNotFoundException.class)
			.hasMessageContaining("'backend'")
			.hasMessageContaining("\"Data Engineer  |  Spark\"");
		assertThat(dir.resolve("out.docx")).doesNotExist();
		assertThat(Files.readAllBytes(cv)).isEqualTo(original);
	}

	@Test
	void everyCopyOfTheHeadlineIsChanged() throws IOException {
		Path cv = dir.resolve("cv.docx");
		try (XWPFDocument doc = new XWPFDocument()) {
			doc.createHeader(HeaderFooterType.FIRST).createParagraph().createRun().setText(FictionalCv.HEADLINE);
			doc.createHeader(HeaderFooterType.DEFAULT).createParagraph().createRun().setText(FictionalCv.HEADLINE);
			doc.createParagraph().createRun().setText(FictionalCv.HEADLINE);
			save(doc, cv);
		}

		HeadlineEditor.edit(cv, dir.resolve("out.docx"), "backend", FictionalCv.HEADLINE, "Platform Engineer");

		try (XWPFDocument doc = open(dir.resolve("out.docx"))) {
			String wanted = "Platform Engineer  |  Payments Systems, Go, Postgres";
			assertThat(doc.getParagraphs().get(0).getText()).isEqualTo(wanted);
			assertThat(doc.getHeaderList()).hasSize(2).allSatisfy(h -> assertThat(h.getText().strip()).isEqualTo(wanted));
		}
	}

	@Test
	void tabBeforeTheBarStaysARealTab() throws IOException {
		Path cv = dir.resolve("cv.docx");
		try (XWPFDocument doc = new XWPFDocument()) {
			XWPFRun run = doc.createParagraph().createRun();
			run.setBold(true);
			run.setText("Software Engineer");
			run.addTab();
			run.setText("|  Remote");
			save(doc, cv);
		}

		String headline = HeadlineEditor.edit(cv, dir.resolve("out.docx"), "backend", "Software Engineer\t|  Remote",
				"Platform Engineer");

		assertThat(headline).isEqualTo("Platform Engineer\t|  Remote");
		try (XWPFDocument doc = open(dir.resolve("out.docx"))) {
			XWPFParagraph p = doc.getParagraphs().get(0);
			assertThat(p.getText()).isEqualTo("Platform Engineer\t|  Remote");
			var r = p.getRuns().get(0).getCTR();
			assertThat(r.sizeOfTabArray()).isEqualTo(1);
			assertThat(r.getTList()).allSatisfy(t -> assertThat(t.getStringValue()).doesNotContain("\t"));
			assertThat(r.xmlText()).containsSubsequence("Platform Engineer", "<w:tab/>", "|  Remote");
		}
	}

	@Test
	void runWithoutTextIsKeptAndTheTextRunKeepsItsFormatting() throws IOException {
		Path cv = dir.resolve("cv.docx");
		try (XWPFDocument doc = new XWPFDocument()) {
			XWPFParagraph p = doc.createParagraph();
			p.createRun().getCTR().addNewLastRenderedPageBreak();
			XWPFRun text = p.createRun();
			text.setBold(true);
			text.setFontSize(14);
			text.setText("Software Engineer  |");
			p.createRun().setText("  Go");
			save(doc, cv);
		}

		HeadlineEditor.edit(cv, dir.resolve("out.docx"), "backend", "Software Engineer  |  Go", "AI Engineer");

		try (XWPFDocument doc = open(dir.resolve("out.docx"))) {
			XWPFParagraph p = doc.getParagraphs().get(0);
			assertThat(p.getText()).isEqualTo("AI Engineer  |  Go");
			assertThat(p.getRuns()).hasSize(2);
			assertThat(p.getRuns().get(0).getCTR().sizeOfLastRenderedPageBreakArray()).isEqualTo(1);
			assertThat(p.getRuns().get(1).isBold()).isTrue();
			assertThat(p.getRuns().get(1).getFontSizeAsDouble()).isEqualTo(14.0);
		}
	}

	@Test
	void specialCharactersInOtherRunsDontLinger() throws IOException {
		Path cv = dir.resolve("cv.docx");
		try (XWPFDocument doc = new XWPFDocument()) {
			XWPFParagraph p = doc.createParagraph();
			p.createRun().setText("Full");
			p.createRun().getCTR().addNewNoBreakHyphen();
			p.createRun().setText("Stack Engineer  |  Go");
			save(doc, cv);
		}
		String configured;
		try (XWPFDocument doc = open(cv)) {
			configured = doc.getParagraphs().get(0).getText();
		}

		HeadlineEditor.edit(cv, dir.resolve("out.docx"), "backend", configured, "Platform Engineer");

		try (XWPFDocument doc = open(dir.resolve("out.docx"))) {
			XWPFParagraph p = doc.getParagraphs().get(0);
			assertThat(p.getText()).isEqualTo("Platform Engineer  |  Go");
			assertThat(p.getRuns()).singleElement();
		}
	}

	@Test
	void headlinePartlyInAContentControlIsRefused() throws IOException {
		Path cv = dir.resolve("cv.docx");
		try (XWPFDocument doc = new XWPFDocument()) {
			XWPFParagraph p = doc.createParagraph();
			p.createRun().setText("Software Engineer  ");
			var sdt = p.getCTP().addNewSdt().addNewSdtContent().addNewR();
			sdt.addNewT().setStringValue("|  Go");
			save(doc, cv);
		}
		String configured;
		try (XWPFDocument doc = open(cv)) {
			configured = doc.getParagraphs().get(0).getText();
		}
		assertThat(configured).as("the content control is part of the paragraph's text").isEqualTo("Software Engineer  |  Go");

		assertThatThrownBy(() -> HeadlineEditor.edit(cv, dir.resolve("out.docx"), "backend", configured, "AI Engineer"))
			.hasMessageContaining("'backend'")
			.hasMessageContaining("content control or field");
		assertThat(dir.resolve("out.docx")).doesNotExist();
	}

	@Test
	void leadingTabIsKept() throws IOException {
		Path cv = dir.resolve("cv.docx");
		try (XWPFDocument doc = new XWPFDocument()) {
			XWPFRun run = doc.createParagraph().createRun();
			run.addTab();
			run.setText("Software Engineer  |  Go");
			save(doc, cv);
		}

		String headline = HeadlineEditor.edit(cv, dir.resolve("out.docx"), "backend", "Software Engineer  |  Go",
				"AI Engineer");

		assertThat(headline).isEqualTo("AI Engineer  |  Go");
		try (XWPFDocument doc = open(dir.resolve("out.docx"))) {
			assertThat(doc.getParagraphs().get(0).getText()).isEqualTo("\tAI Engineer  |  Go");
		}
	}

	@Test
	void roleAndWithRole() {
		assertThat(HeadlineEditor.role("Software Engineer  |  Go")).isEqualTo("Software Engineer");
		assertThat(HeadlineEditor.role("Software Engineer")).isEqualTo("Software Engineer");
		assertThat(HeadlineEditor.withRole("Software Engineer  |  Go | Postgres", " AI Engineer "))
			.isEqualTo("AI Engineer  |  Go | Postgres");
		assertThat(HeadlineEditor.withRole("Engineer|Go", "AI Engineer")).isEqualTo("AI Engineer|Go");
	}

	private static void save(XWPFDocument doc, Path file) throws IOException {
		try (var out = Files.newOutputStream(file)) {
			doc.write(out);
		}
	}

	private static XWPFDocument open(Path file) throws IOException {
		try (InputStream in = Files.newInputStream(file)) {
			return new XWPFDocument(in);
		}
	}

	private static List<String> xmlOfEveryParagraph(XWPFDocument doc) {
		List<String> xml = new ArrayList<>();
		for (XWPFParagraph p : doc.getParagraphs()) {
			xml.add(p.getCTP().xmlText());
		}
		return xml;
	}

}
