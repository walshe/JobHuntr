package dev.jobhuntr.pack;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.poi.wp.usermodel.HeaderFooterType;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;

/**
 * Generates a fictional CV for tests (application-pack task 3.1): a name, a headline split across two
 * bold runs, a header, a table and some body text. Nothing in it is about a real person.
 */
final class FictionalCv {

	static final String NAME = "Alex Example";

	static final String HEADLINE = "Software Engineer  |  Payments Systems, Go, Postgres";

	static final String HEADER = "Alex Example · alex@example.com";

	static final String TABLE_TEXT = "Example Payments Ltd";

	private FictionalCv() {
	}

	/** A one-page CV with {@link #HEADLINE} as its headline. */
	static Path write(Path file) throws IOException {
		return write(file, HEADLINE, 6);
	}

	/**
	 * A CV with the given headline (split across two runs at its first "|", or in the middle) and roughly
	 * {@code bullets} lines of experience; more bullets make more pages.
	 */
	static Path write(Path file, String headline, int bullets) throws IOException {
		try (XWPFDocument doc = new XWPFDocument()) {
			XWPFParagraph header = doc.createHeader(HeaderFooterType.DEFAULT).createParagraph();
			header.createRun().setText(HEADER);

			XWPFRun name = doc.createParagraph().createRun();
			name.setText(NAME);
			name.setFontSize(20);

			XWPFParagraph line = doc.createParagraph();
			int split = headline.indexOf('|') > 0 ? headline.indexOf('|') : headline.length() / 2;
			XWPFRun first = line.createRun();
			first.setBold(true);
			first.setFontSize(12);
			first.setText(headline.substring(0, split));
			XWPFRun second = line.createRun();
			second.setBold(true);
			second.setFontSize(12);
			second.setText(headline.substring(split));

			doc.createParagraph().createRun().setText("Engineer who builds dependable payment services.");

			XWPFTable table = doc.createTable(1, 2);
			table.getRow(0).getCell(0).setText(TABLE_TEXT);
			table.getRow(0).getCell(1).setText("2020 – 2024");

			XWPFRun heading = doc.createParagraph().createRun();
			heading.setBold(true);
			heading.setText("Experience");
			for (int i = 1; i <= bullets; i++) {
				doc.createParagraph()
					.createRun()
					.setText("Built service " + i + " for a fictional payments platform, in Go and Postgres.");
			}

			Files.createDirectories(file.toAbsolutePath().getParent());
			try (OutputStream out = Files.newOutputStream(file)) {
				doc.write(out);
			}
		}
		return file;
	}

}
