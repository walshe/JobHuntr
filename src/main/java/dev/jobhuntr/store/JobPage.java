package dev.jobhuntr.store;

import java.util.List;

/**
 * A page of results.
 *
 * @param nextCursor pass back as {@link JobQuery#cursor()} for the next page; null on the last page
 * @param total number of postings matching the filters (all pages), counted when the page is read
 */
public record JobPage(List<JobRow> rows, String nextCursor, long total) {

}
