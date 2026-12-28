package dev.jobhuntr.pack;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

/**
 * Checks a rendered CV after its headline was edited (application-pack design D6b): the headline must
 * still be on one line, and the CV must have as many pages as the unedited CV rendered by the same
 * converter. The user's own PDF is never the reference, because its layout may come from another
 * LibreOffice version.
 */
public final class LayoutCheck {

	private LayoutCheck() {
	}

	/** The outcome; {@link #problems()} is empty when the layout held. */
	public record Result(boolean headlineOnOneLine, int pages, int uneditedPages, List<String> problems) {

		public Result {
			problems = List.copyOf(problems);
		}

		public boolean ok() {
			return problems.isEmpty();
		}

	}

	public static Result check(Path edited, Path unedited, String headline) throws IOException {
		int uneditedPages;
		try (PDDocument doc = Loader.loadPDF(unedited.toFile())) {
			uneditedPages = doc.getNumberOfPages();
		}
		try (PDDocument doc = Loader.loadPDF(edited.toFile())) {
			int pages = doc.getNumberOfPages();
			PDFTextStripper stripper = new PDFTextStripper();
			stripper.setSortByPosition(true);
			String wanted = squash(headline);
			// The headline is a paragraph of its own, so one extracted line must be exactly it. Containing it
			// is not enough: a role-only headline can also appear inside an experience line.
			boolean oneLine = stripper.getText(doc).lines().map(LayoutCheck::squash).anyMatch(wanted::equals);
			List<String> problems = new ArrayList<>();
			if (!oneLine) {
				problems.add("the headline did not fit on one line");
			}
			if (pages != uneditedPages) {
				problems.add("the CV has " + pages + " pages instead of " + uneditedPages);
			}
			return new Result(oneLine, pages, uneditedPages, problems);
		}
	}

	/**
	 * Comparable form: NFKC (so ligatures such as "ﬀ" become "ff"), without soft hyphens, zero-width
	 * characters or whitespace, so differences in extracted text don't matter; a wrapped line still can't
	 * match.
	 */
	static String squash(String s) {
		return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)
			.replaceAll("[\\s\\u00A0\\u00AD\\u200B-\\u200D\\u2060\\uFEFF]+", "");
	}

}
