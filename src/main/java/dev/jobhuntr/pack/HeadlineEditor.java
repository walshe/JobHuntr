package dev.jobhuntr.pack;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFHeaderFooter;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTR;

/**
 * Copies a CV {@code .docx} with only its headline's role changed (application-pack design D3, D6a).
 *
 * <p>
 * The headline is the first paragraph, in the body, tables, headers or footers, whose text equals the
 * variant's configured headline ignoring surrounding whitespace. Its first run gets the new text, so its
 * formatting is kept, and the paragraph's other runs are removed. The new headline is the role followed
 * by the original from its first {@code |} onwards, spacing included (the role alone when there is no
 * {@code |}). The source file is only read.
 */
public final class HeadlineEditor {

	private HeadlineEditor() {
	}

	/** The headline could not be found in the variant's {@code .docx}. */
	public static final class HeadlineNotFoundException extends IOException {

		HeadlineNotFoundException(String message) {
			super(message);
		}

	}

	/** The role part of a headline: the text before its first {@code |}, or all of it. */
	public static String role(String headline) {
		int bar = headline.indexOf('|');
		return (bar < 0 ? headline : headline.substring(0, bar)).strip();
	}

	/** The headline with its role replaced, keeping everything from the first {@code |} as it was. */
	public static String withRole(String headline, String role) {
		String original = headline.strip();
		int bar = original.indexOf('|');
		if (bar < 0) {
			return role.strip();
		}
		String before = original.substring(0, bar);
		String gap = before.substring(before.stripTrailing().length());
		return role.strip() + gap + original.substring(bar);
	}

	/**
	 * Writes {@code target}, a copy of {@code source} with the headline's role replaced, and returns the new
	 * headline.
	 * @throws HeadlineNotFoundException when no paragraph has the configured headline's text
	 */
	public static String edit(Path source, Path target, String variant, String headline, String role)
			throws IOException {
		if (Files.exists(target) && Files.isSameFile(source, target)) {
			throw new IOException("Refusing to overwrite the CV itself: " + source);
		}
		try (InputStream in = Files.newInputStream(source); XWPFDocument doc = new XWPFDocument(in)) {
			XWPFParagraph paragraph = find(doc, headline);
			if (paragraph == null) {
				throw new HeadlineNotFoundException("CV variant '" + variant + "': the headline \"" + headline.strip()
						+ "\" was not found in " + source
						+ ". Set the variant's headline to the line exactly as it appears in the .docx.");
			}
			String updated = withRole(paragraph.getText(), role);
			replaceText(paragraph, updated);
			Files.createDirectories(target.toAbsolutePath().getParent());
			try (OutputStream out = Files.newOutputStream(target)) {
				doc.write(out);
			}
			return updated;
		}
	}

	private static XWPFParagraph find(XWPFDocument doc, String headline) {
		String wanted = headline.strip();
		for (XWPFParagraph p : paragraphs(doc)) {
			if (p.getText().strip().equals(wanted) && !p.getRuns().isEmpty()) {
				return p;
			}
		}
		return null;
	}

	/** Body paragraphs first, then tables (nested ones too), headers and footers. */
	private static List<XWPFParagraph> paragraphs(XWPFDocument doc) {
		List<XWPFParagraph> all = new ArrayList<>(doc.getParagraphs());
		doc.getTables().forEach(t -> addTable(t, all));
		for (XWPFHeaderFooter h : doc.getHeaderList()) {
			all.addAll(h.getParagraphs());
			h.getTables().forEach(t -> addTable(t, all));
		}
		for (XWPFHeaderFooter f : doc.getFooterList()) {
			all.addAll(f.getParagraphs());
			f.getTables().forEach(t -> addTable(t, all));
		}
		return all;
	}

	private static void addTable(XWPFTable table, List<XWPFParagraph> into) {
		for (XWPFTableRow row : table.getRows()) {
			for (XWPFTableCell cell : row.getTableCells()) {
				into.addAll(cell.getParagraphs());
				cell.getTables().forEach(t -> addTable(t, into));
			}
		}
	}

	/** The first run keeps its formatting and gets the whole text; the other runs go. */
	private static void replaceText(XWPFParagraph paragraph, String text) {
		XWPFRun first = paragraph.getRuns().get(0);
		CTR r = first.getCTR();
		while (r.sizeOfTabArray() > 0) {
			r.removeTab(0);
		}
		while (r.sizeOfBrArray() > 0) {
			r.removeBr(0);
		}
		if (r.sizeOfTArray() == 0) {
			first.setText(text);
		}
		else {
			first.setText(text, 0);
			while (r.sizeOfTArray() > 1) {
				r.removeT(1);
			}
		}
		for (int i = paragraph.getRuns().size() - 1; i > 0; i--) {
			paragraph.removeRun(i);
		}
	}

}
