# application-pack spike notes

No personal content goes in this file: the CVs and the snapshot stay in the user's own folder.

## Task 1.1: where the headline sits (2026-12-25)

Both of the user's `.docx` CVs (a backend engineer CV and an enterprise backend consultant and AI
engineer CV) were inspected by reading `word/document.xml`:

- The headline is the second paragraph of the body, right after the name.
- It is one or two runs, in the form "<role> | <specialities>".
- Neither file has text boxes, tables, or header/footer parts.

So design D3 (find the paragraph by its text, keep the first run's formatting) should work as is.
Still to check in 1.2: that replacing it leaves the layout unchanged.

## Task 1.5: profile snapshot (2026-12-25)

The online CV is static HTML (no client-side rendering), so a plain download has all the content.
It was converted to Markdown once, outside JobHuntr, and saved next to the CVs: about 600 lines with
the summary, every role, education, skills, portfolio, certifications and courses. The site already
masks phone and email. Design D7 was changed accordingly: JobHuntr only reads the file.

## Task 1.2: the headline edit (2026-12-26)

Throwaway POI code (outside the repo) applied design D3 to copies of both CVs, changing only the role
before the `|`:

- Only the headline paragraph changed in the document body (57 and 67 paragraphs compared).
- The other parts were re-serialised by POI on save: attribute and element order, timestamps cut to
  whole seconds, and four empty relationship parts added in one file. Compared as canonical XML, and
  relationships and content types as sets, their content is unchanged.
- A configured headline that isn't in the file is reported, and nothing is written.

## Task 1.3: LibreOffice headless (2026-12-26)

- The user's own PDFs were exported from LibreOffice 24.2 (Writer). This Mac has LibreOffice 25.2.
- Five conversions took about 12 seconds in all, start-up included.
- The edited copy and the unedited `.docx`, converted by the same LibreOffice, differ in about 0.4% of
  page 1's pixels (the headline) and not at all on other pages. Fonts (Carlito, the metric-compatible
  stand-in for Calibri), colours and all 8 links are kept.
- **Version drift:** one CV, unedited, renders a page longer on 25.2 than the user's PDF from 24.2:
  page 1's text ends about 12 pt lower, so the last two lines move to a new page. The other CV renders
  the same on both. So the pack must compare its PDF with the unedited `.docx` rendered by the same
  converter, not with the user's PDF (design D6b).
- **Wrapping:** a 55-character role (inside the planned 60-character limit) wrapped the headline onto a
  second line and pushed four lines of page 1 onto page 2. Roles about as long as the original stayed
  on one line. A rule of "original role plus ten characters" was then tried at its limit on both CVs:
  it fitted one and wrapped the other, whose headline already nearly fills the line. So the role may
  be at most as long as the original role, and a post-render check is the guarantee (design D6b).
- The spike used its own LibreOffice profile (`-env:UserInstallation=`), which the design adopts so a
  LibreOffice window the user has open is not involved.

## Task 1.4: a Java-only converter (2026-12-26)

docx4j 11.5 with FOP, on the same edited copies: fonts swapped to Times and Helvetica, colours lost,
tab-aligned role and date lines broken apart, and 7–19 seconds per file. Rejected.

## Task 1.6: decisions

- Headline: text matching (design D3), no placeholder.
- PDF: LibreOffice headless with its own profile, one conversion at a time (design D4).
- New: the role length rule (no longer than the original role) and the layout check against the unedited render (design D6b; spec
  "Headline keeps the layout"; tasks 3.7 and 4.4).
