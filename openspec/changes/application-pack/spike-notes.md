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
