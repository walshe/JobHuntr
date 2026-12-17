## ADDED Requirements

### Requirement: RSS item extraction input
The extraction input for a raw document from an RSS source SHALL be built from its stored item XML as: the item's title and publication date; then the item's structured feed fields as `name: value` lines; then the item's full text reduced to clean text. The full text SHALL be the `<content:encoded>` content when the item has a non-empty one, and the `<description>` content otherwise. Structured feed fields SHALL be the item's child elements other than title, link, guid, pubDate, description, content:encoded and media or image elements, whose text is non-empty, at most 300 characters, and not a URL. Repeated elements with the same name SHALL be joined into one line, and field lines SHALL total at most 1,500 characters.

#### Scenario: Full text from content:encoded
- **WHEN** an RSS item has a 40-character `<description>` and a 3,500-character `<content:encoded>`
- **THEN** the extraction input SHALL contain the `<content:encoded>` text and not only the description

#### Scenario: Fallback to description
- **WHEN** an RSS item has no `<content:encoded>` element
- **THEN** the extraction input SHALL contain the `<description>` text, as before this change

#### Scenario: Feed fields passed as hints
- **WHEN** an RSS item has `<type>Contract</type>` and `<region>Anywhere in the World</region>`
- **THEN** the extraction input SHALL contain the lines `type: Contract` and `region: Anywhere in the World` before the full text

#### Scenario: Repeated fields are joined
- **WHEN** an RSS item has several `<himalayasJobs:timezoneRestriction>` elements
- **THEN** the extraction input SHALL contain one line for that element with all its values

#### Scenario: Noise is left out
- **WHEN** an RSS item has `<media:content>`, `<guid>`, a `<himalayasJobs:companyLogo>` whose value is a URL, and an element with more than 300 characters of text
- **THEN** none of them SHALL appear as field lines in the extraction input


## MODIFIED Requirements

### Requirement: Work mode classification
Work mode SHALL be one of REMOTE (the job can be done fully remotely; occasional travel or in-person days at most about monthly, such as offsites, are allowed and SHALL be noted in the extraction warnings), HYBRID (regular office days required, or in person preferred with remote considered), ONSITE (in person only) or UNKNOWN (not stated). For HYBRID and ONSITE postings, allowed regions SHALL contain the office's country.

#### Scenario: Hybrid contract
- **WHEN** a posting says "Sheffield / Hybrid, 3 days per week onsite"
- **THEN** work_mode SHALL be HYBRID and allowed_regions SHALL contain GB

#### Scenario: Remote with occasional travel
- **WHEN** a posting says "Location: Shrivenham, UK (Remote with occasional travel)"
- **THEN** work_mode SHALL be REMOTE, remote_scope SHALL be REGION_RESTRICTED and allowed_regions SHALL contain GB

#### Scenario: Monthly in-person collaboration
- **WHEN** a posting says the role is remote with in-person collaboration 1–2 times a month
- **THEN** work_mode SHALL be REMOTE and the extraction warnings SHALL mention the in-person requirement
