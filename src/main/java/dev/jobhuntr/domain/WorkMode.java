package dev.jobhuntr.domain;

/** Whether a role is remote at all (design D8); who may do it remotely is RemoteScope. */
public enum WorkMode {

	REMOTE, HYBRID, ONSITE, UNKNOWN

}
