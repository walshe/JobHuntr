## 1. Spike: Claude Code and mcp-remote against the library samples

- [x] 1.1 Run `mcp-security` 0.1.15's sample authorization server and sample MCP server (`samples/`) locally. Connect Claude Code to the sample server, then connect `mcp-remote` to it. For each client, record in the change folder (`spike-notes.md`):
  - the redirect URI it registers
  - whether it sends `resource` and `scope`
  - which metadata path it fetches
  - whether its tokens survive a client restart
- [x] 1.2 Confirm that the library builds and runs with Spring Boot 4.2 and Spring AI 2.1.0, our versions. If it doesn't, note the conflict and decide before going on: pin a different version, or use plain Spring Security for the resource server.
- [x] 1.3 Register a GitHub OAuth app for local development (callback `http://127.0.0.1:9000/login/oauth2/code/github`). Check that GitHub accepts the `127.0.0.1` callback, and note your numeric GitHub user ID (`gh api user --jq .id`).
- [x] 1.4 Update design.md's Open Questions with what the spike found. If a decision changes, update the decision too.

## 2. Security switch in JobHuntr (off mode first)

- [x] 2.1 Add the dependencies:
  - `spring-boot-starter-security`
  - `spring-boot-starter-oauth2-resource-server`
  - `org.springaicommunity:mcp-server-security:0.1.15`
  - `spring-security-test` (test scope)
- [x] 2.2 Add `jobhuntr.mcp.auth.enabled` (`${JOBHUNTR_MCP_AUTH:false}`), `jobhuntr.mcp.auth.issuer` (`${JOBHUNTR_AUTH_ISSUER:http://127.0.0.1:9000}`) and `jobhuntr.mcp.auth.resource` (default `http://127.0.0.1:8080/mcp`) to `application.properties`.
- [x] 2.3 Off-mode `SecurityFilterChain`, used when the switch is false:
  - permits all requests
  - turns off CSRF, HTTP Basic, form login and sessions
  - excludes the auto-configured user that has a generated password
  - logs the mode at startup
- [x] 2.4 Check that the full existing test suite passes unchanged in off mode. Add a test that `/.well-known/oauth-protected-resource` returns 404 when off.

## 3. Resource server (on mode)

- [x] 3.1 On-mode `SecurityFilterChain` using `McpServerOAuth2Configurer`:
  - issuer resolved lazily (D3)
  - audience checked against the configured resource (our own validator, not the library's `validateAudienceClaim`, which builds the expected audience from the request's Host header; see D5)
  - CSRF off
  - stateless
  - startup log names the issuer
  - session binding: each MCP session is tied to the token's `sub` (found in review)
- [x] 3.2 Protected Resource Metadata: the library serves both the root and `/mcp` paths (spike). Customise it to add `scopes_supported` (`jobs:read jobs:write jobs:trigger`) and drop `tls_client_certificate_bound_access_tokens`.
- [x] 3.3 Tests (MockMvc, on mode):
  - no token gives 401, and `WWW-Authenticate` carries `resource_metadata`
  - the metadata document has the right `resource` and `authorization_servers`
  - a token with the wrong `aud` gives 401
  - an expired token gives 401
  - the app starts with the issuer unreachable

## 4. Scopes from tool groups

- [x] 4.1 Add `McpScopeAspect`, active only when auth is on:
  - It wraps `@McpTool`, `@McpResource` and `@McpPrompt` methods.
  - It maps `@ToolGroup` to `jobs:read`, `jobs:write` or `jobs:trigger`; resources and prompts count as read.
  - If the current authentication lacks the scope, it returns the tool-error result, or an MCP error for resources and prompts, without calling the method.
- [x] 4.2 Extend `ToolGroupTest`, or add a test, so that every `@McpTool` method's group resolves to a scope.
- [x] 4.3 Integration tests (real signed tokens from the test's fake authorization server, through a real MCP client):
  - `jobs:read` can call search_jobs
  - `jobs:read` calling set_job_status gets an error naming `jobs:write`, and the status is unchanged
  - `jobs:read jobs:write` calling refresh_sources gets an error naming `jobs:trigger`, and no run starts
  - resources and the prompt need `jobs:read`

## 5. Authorization server app (`auth-server/`)

- [x] 5.1 Scaffold a standalone Spring Boot 4.2 project in `auth-server/`:
  - its own `pom.xml`, using the root Maven wrapper with `-f auth-server/pom.xml`
  - `server.address=127.0.0.1`, port 9000
  - a distinct session cookie name
  - depends on Spring Security's authorization server and `mcp-authorization-server:0.1.15`
- [x] 5.2 Security configuration:
  - `McpAuthorizationServerConfigurer` with DCR on
  - our own registration validation (D8): `http` redirect URIs on `localhost` or `127.0.0.1` only, any port and path (the library's default accepted `https://example.com/callback`)
  - public (`none`) and confidential (`client_secret_post` / `client_secret_basic`) clients, PKCE S256 required for both
  - requested registration scopes filtered to `jobs:*` and unknown ones dropped, not rejected (the default rejects any scope, which breaks `mcp-remote`); all three when none are left or none are requested
  - advertised grant types cut to `authorization_code` and `refresh_token`
  - GitHub `oauth2Login` as the login step, followed by the consent page
- [x] 5.3 Token customiser:
  - `aud` is the requested `resource`, falling back to the configured MCP resource URL
  - `scope` is the granted scopes
  - access tokens live 1 hour, refresh tokens 30 days, and refresh tokens are issued to PKCE public clients
- [x] 5.4 GitHub login:
  - an `oauth2Login` client registration from `JOBHUNTR_GITHUB_CLIENT_ID` and `JOBHUNTR_GITHUB_CLIENT_SECRET`
  - a user service that admits only IDs in `JOBHUNTR_ALLOWED_GITHUB_IDS` and refuses the rest with an access-denied page
  - `sub = github:<id>` and a `login` claim in issued tokens
  - INFO audit lines for logins, refusals and token issuance
  - fail at startup when any of the three settings is missing or the allowlist is empty
- [x] 5.5 Persistence:
  - Flyway migrations in schema `authserver` for registered clients, authorizations and consents, using Spring Security's JDBC schemas
  - JDBC repositories for each
  - the datasource is the existing Postgres on 127.0.0.1:5433
- [x] 5.6 Signing key: RSA JWK generated on first start into `~/.cache/jobhuntr/auth-server/jwk.json` with owner-only permissions, and reused after that.
- [x] 5.7 Tests (Testcontainers Postgres):
  - the metadata endpoint advertises S256 and `registration_endpoint`
  - DCR with a loopback redirect returns a `client_id` and no secret
  - DCR shaped like `mcp-remote`'s (`client_secret_post`, `scope: openid email profile`) returns 201 with a secret and scopes `jobs:read jobs:write jobs:trigger`
  - DCR with `scope: jobs:read openid` registers `jobs:read`
  - a non-loopback redirect is rejected
  - authorization without `code_challenge` is rejected
  - an unauthenticated authorize request redirects to GitHub
  - with an allowlisted GitHub user simulated through `oauth2Login()`, the full code + PKCE exchange returns a JWT with the expected `aud`, the scopes, `sub = github:<id>` and a refresh token
  - a GitHub user who isn't on the allowlist is refused and gets no code
  - (restart survival is checked by hand in 6.1 step 5 rather than by restarting a test context: the key file and the database are what persist)
  - public-client refresh: rotates, the old token is spent, confidential and unknown clients can't refresh without a secret, and a code exchange still needs the PKCE verifier

## 6. End to end and docs

- [x] 6.1 Manual run with auth on. Steps:
  1. Start auth-server.
  2. Start JobHuntr with `JOBHUNTR_MCP_AUTH=true`.
  3. Connect Claude Code and log in with GitHub in the browser. Also check that a second GitHub account that isn't on the allowlist is refused.
  4. Call search_jobs and set_job_status.
  5. Restart both servers and confirm Claude Code still works without logging in again.
  6. Repeat with Claude Desktop via `mcp-remote`.
  7. Check whether JobHuntr's `/mcp` accepts a DPoP-bound token (`Authorization: DPoP …` plus a proof). The auth server issues them to clients that send a DPoP proof; neither tested client does. If `/mcp` doesn't, stop advertising DPoP instead.
  - Done 2026-12-19: steps 1, 2, 4, 5, 6 and 7 (spike notes 10–13; step 7 needed DPoP switched on in `McpSecurityConfig`). Step 3 not done by hand (no second GitHub account); the refusal is covered by `AllowlistedGitHubUserServiceTest` and `AuthorizationFlowTest.accountTakenOffTheAllowlistGetsNoToken`.
  - Refresh done 2026-12-23: the auth server logged a `refresh_token` grant for Claude Code (all three scopes) with no login in between. The refresh token had been issued on 2026-12-19 and survived both servers restarting and Postgres going down and coming back.
- [x] 6.2 Manual run with auth off: today's setup works with no changes on the client side.
  - Done 2026-12-26: JobHuntr restarted without `JOBHUNTR_MCP_AUTH` logged "MCP authentication: off", the protected resource metadata returned 404, and Claude Code reconnected and searched with no login.
- [x] 6.3 `.env.example`: add `JOBHUNTR_MCP_AUTH`, `JOBHUNTR_AUTH_ISSUER`, `JOBHUNTR_GITHUB_CLIENT_ID`, `JOBHUNTR_GITHUB_CLIENT_SECRET`, `JOBHUNTR_ALLOWED_GITHUB_IDS`, with comments, plus how to register the GitHub OAuth app.
- [x] 6.4 README:
  - an "Optional: OAuth for MCP" section with the switch, start order and client notes
  - the discovery and login sequence diagram
  - a troubleshooting tip: 401 everywhere means auth-server isn't running, or the client has stale tokens
  - an update to the Tech stack table
  - an update to the "no authentication" note in the MCP section
- [x] 6.5 `openspec validate mcp-oauth`, then the full test suite for both projects.
  - Done 2026-12-26: valid; auth-server 49 tests pass; JobHuntr 188 pass, 1 skipped (the first run after a Docker restart failed to start its test database; the rerun was clean).
