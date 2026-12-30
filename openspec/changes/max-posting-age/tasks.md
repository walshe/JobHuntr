## 1. Implementation

- [x] 1.1 Profile field `max_posting_age_days`, validated; example profile
- [x] 1.2 `JobQuery` and `JobSearch`: posted-since bound for NEW jobs, by newest listing
- [x] 1.3 `search_jobs` argument, profile default and echo
- [x] 1.4 Tests: profile, store query, `search_jobs` through MCP
- [x] 1.5 README and AGENTS.md; `openspec validate max-posting-age`; full suite green

## 2. Code review fixes

- [x] 2.1 A renewed listing gets its newer posting date without re-extraction
- [x] 2.2 At most 60 days, in the profile and in `search_jobs`
- [x] 2.3 Tests and docs; `openspec validate max-posting-age --strict`; full suite green
