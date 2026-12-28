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
import org.apache.xmlbeans.impl.xb.xmlschema.SpaceAttribute;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTR;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTText;

/**
 * Copies a CV {@code .docx} with only its headline's role changed (application-pack design D3, D6a).
 *
 * <p>
 * The headline is every paragraph, in the body, tables, headers or footers, whose text equals the
 * variant's configured headline ignoring surrounding whitespace (usually one; a CV may repeat it in a
 * page header). In each, the first run holding text gets the new text, so its formatting is kept, tabs
 * stay real tabs, the other text runs are removed, and runs without text (an icon, say) are kept. The new headline is the role followed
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
			List<XWPFParagraph> found = find(doc, headline);
			if (found.isEmpty()) {
				throw new HeadlineNotFoundException("CV variant '" + variant + "': the headline \"" + headline.strip()
						+ "\" was not found in " + source
						+ ". Set the variant's headline to the line exactly as it appears in the .docx.");
			}
			String updated = withRole(found.get(0).getText(), role);
			for (XWPFParagraph paragraph : found) {
				String runsText = paragraph.getRuns().stream().map(XWPFRun::text).reduce("", String::concat);
				if (!runsText.equals(paragraph.getText())) {
					throw new IOException("CV variant '" + variant + "': the headline \"" + headline.strip()
							+ "\" is partly inside a content control or field in " + source
							+ ", which can't be edited safely. Make it plain text in the .docx.");
				}
				// Leading and trailing whitespace (a tab that aligns the line, say) stays as it was.
				String text = paragraph.getText();
				String lead = text.substring(0, text.length() - text.stripLeading().length());
				String trail = text.substring(text.stripTrailing().length());
				replaceText(paragraph, lead + withRole(text, role) + trail);
			}
			Files.createDirectories(target.toAbsolutePath().getParent());
			try (OutputStream out = Files.newOutputStream(target)) {
				doc.write(out);
			}
			return updated;
		}
	}

	private static List<XWPFParagraph> find(XWPFDocument doc, String headline) {
		String wanted = headline.strip();
		return paragraphs(doc).stream()
			.filter(p -> p.getText().strip().equals(wanted) && p.getRuns().stream().anyMatch(HeadlineEditor::hasText))
			.toList();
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

	/**
	 * The first run with text keeps its formatting and gets the whole text, with tabs as tab elements; the
	 * other runs with text, tabs or breaks go; runs without text (drawings, fields, bookmarks) stay.
	 */
	private static void replaceText(XWPFParagraph paragraph, String text) {
		List<XWPFRun> runs = paragraph.getRuns();
		int target = 0;
		while (!hasText(runs.get(target))) {
			target++;
		}
		CTR r = runs.get(target).getCTR();
		clearText(r);
		String[] parts = text.split("\t", -1);
		for (int i = 0; i < parts.length; i++) {
			if (i > 0) {
				r.addNewTab();
			}
			if (!parts[i].isEmpty()) {
				CTText t = r.addNewT();
				t.setStringValue(parts[i]);
				t.setSpace(SpaceAttribute.Space.PRESERVE);
			}
		}
		for (int i = runs.size() - 1; i >= 0; i--) {
			if (i != target && isTextual(runs.get(i).getCTR())) {
				paragraph.removeRun(i);
			}
		}
	}

	private static boolean hasText(XWPFRun run) {
		return run.getCTR().sizeOfTArray() > 0;
	}

	/** Holds anything that reads as part of the line: text, tabs, breaks, special hyphens, symbols. */
	private static boolean isTextual(CTR r) {
		return r.sizeOfTArray() > 0 || r.sizeOfTabArray() > 0 || r.sizeOfBrArray() > 0 || r.sizeOfCrArray() > 0
				|| r.sizeOfNoBreakHyphenArray() > 0 || r.sizeOfSoftHyphenArray() > 0 || r.sizeOfSymArray() > 0
				|| r.sizeOfPtabArray() > 0;
	}

	private static void clearText(CTR r) {
		while (r.sizeOfTArray() > 0) {
			r.removeT(0);
		}
		while (r.sizeOfTabArray() > 0) {
			r.removeTab(0);
		}
		while (r.sizeOfBrArray() > 0) {
			r.removeBr(0);
		}
		while (r.sizeOfCrArray() > 0) {
			r.removeCr(0);
		}
		while (r.sizeOfNoBreakHyphenArray() > 0) {
			r.removeNoBreakHyphen(0);
		}
		while (r.sizeOfSoftHyphenArray() > 0) {
			r.removeSoftHyphen(0);
		}
		while (r.sizeOfSymArray() > 0) {
			r.removeSym(0);
		}
		while (r.sizeOfPtabArray() > 0) {
			r.removePtab(0);
		}
	}

}
