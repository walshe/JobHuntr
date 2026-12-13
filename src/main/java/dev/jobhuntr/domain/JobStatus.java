package dev.jobhuntr.domain;

/** Where a posting is in the user's pipeline (job-store spec, "Status lifecycle"). New postings are NEW. */
public enum JobStatus {

	NEW, SHORTLISTED, APPLIED, IN_PROCESS, OFFER, REJECTED, DISMISSED

}
