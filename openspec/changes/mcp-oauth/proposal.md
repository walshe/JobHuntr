## Why

The MCP endpoint has no authentication. Today the only protection is binding to 127.0.0.1, which leaves
any local process, or a browser page using DNS rebinding, able to read and change job data. The MCP
specification defines how a server should be protected: OAuth 2.1, with the MCP server as a resource
server and a separate authorization server. Implementing that properly is the main goal here, as a
learning exercise. It is opt-in, so day-to-day use stays as simple as it is now.

## What Changes

- New opt-in switch `jobhuntr.mcp.auth.enabled`, set by the env var `JOBHUNTR_MCP_AUTH` and false by
  default. When it is off, the MCP endpoint behaves exactly as it does today: no token is needed.
- When it is on, JobHuntr acts as an OAuth 2.1 **resource server** for `/mcp`:
  - It publishes Protected Resource Metadata (RFC 9728) at `/.well-known/oauth-protected-resource`,
    naming the authorization server.
  - A request without a valid bearer token gets `401` with a `WWW-Authenticate` header that points to
    that metadata, so clients can discover where to log in.
  - Tokens are JWTs. JobHuntr checks the signature against the authorization server's keys, the issuer,
    the expiry, and the audience. The audience must be JobHuntr's own MCP URL (RFC 8707 resource
    indicators), so a token issued for another resource is rejected.
  - Each tool group requires an OAuth scope: read → `jobs:read`, write → `jobs:write`, trigger →
    `jobs:trigger`. Resources and the triage prompt need `jobs:read`. The read / write / trigger groups
    already exist in the code with this mapping in mind.
- New **authorization server**: a small separate Spring Boot app in `auth-server/`, listening on
  127.0.0.1:9000. It uses Spring Security's authorization server with the `mcp-authorization-server`
  extensions and supports:
  - authorization code with PKCE
  - Dynamic Client Registration (RFC 7591), so Claude Code and `mcp-remote` can register themselves
  - refresh tokens
  - login delegated to GitHub ("Log in with GitHub"): auth-server is an OAuth client of a GitHub
    OAuth app, and only GitHub accounts whose numeric user ID is on an allowlist get in
  - a consent page
  - no passwords of its own, so no sign-up, password reset or brute-force handling to build
- Registered clients and issued authorizations are stored in the existing Postgres, in a separate
  schema owned by the authorization server. The token signing key is kept in a local file. Together
  these let logins survive restarts.
- The README gets a section on enabling OAuth and connecting Claude Code and Claude Desktop with it,
  plus a diagram of the discovery and login flow.

There are no **BREAKING** changes: with the switch off, behaviour is the same as today.

## Capabilities

### New Capabilities
- `mcp-authorization`: optional OAuth 2.1 protection of the MCP endpoint (Protected Resource Metadata,
  bearer token validation, audience check, scopes per tool group) and the local authorization server
  that issues the tokens (discovery metadata, client registration, PKCE login, refresh, persistence).

### Modified Capabilities
- `mcp-surface`: the "MCP transport" requirement changes from "no authentication in this version" to
  "no authentication unless OAuth is enabled". The "Tool groups and annotations" requirement gains the
  scope each group requires when OAuth is enabled.

## Impact

- **Code:**
  - new `dev.jobhuntr.security` package: security configuration for the on and off modes, and the
    check that maps tool groups to scopes
  - small changes where tools are dispatched, so that a missing scope comes back as a tool error
  - a new `auth-server/` Maven project, standalone and with its own `pom.xml`. The root build stays a
    single module.
- **Dependencies:**
  - JobHuntr: `spring-boot-starter-security`, `spring-boot-starter-oauth2-resource-server` and
    `org.springaicommunity:mcp-server-security` 0.1.15
  - auth-server: Spring Security's authorization server and
    `org.springaicommunity:mcp-authorization-server` 0.1.15
  - `mcp-security` is a community project that Spring AI does not officially endorse. Version 0.1.15
    states support for Spring AI 2.0.x and 2.1.x.
- **Config:** `JOBHUNTR_MCP_AUTH`, `JOBHUNTR_AUTH_ISSUER` (default `http://127.0.0.1:9000`), plus the
  auth-server's `JOBHUNTR_GITHUB_CLIENT_ID`, `JOBHUNTR_GITHUB_CLIENT_SECRET` and
  `JOBHUNTR_ALLOWED_GITHUB_IDS`. All are documented in
  `.env.example`.
- **Database:** a new `authserver` schema, created by the auth-server's own Flyway migrations. JobHuntr's
  own schema is untouched.
- **GitHub:** a GitHub OAuth app, registered once by hand, with callback
  `http://127.0.0.1:9000/login/oauth2/code/github`. Logging in needs internet access. Clients that are
  already logged in keep working offline, because refreshing a token doesn't involve GitHub.
- **Clients:** with OAuth on, Claude Code and `mcp-remote` open a browser for a one-time login. With it
  off, nothing changes.
- **Not affected:** ingestion, extraction, embeddings, search and the eval.

## Non-goals / Deferred

- **Origin and Host header checks against DNS rebinding:** a separate small change. They're worth
  having in both modes and need no authorization server.
- **Hosting JobHuntr off the local machine, TLS, or putting it behind a proxy.** Both servers stay on
  loopback, and OAuth 2.1 allows plain `http` there.
- **Real multiple users.** The allowlist can hold several GitHub IDs, but the data stays single-user,
  so everyone on it shares one profile and one set of job statuses. Also out: other identity providers
  (Google, Discord), GitHub organisation or team checks, and our own MFA (GitHub's 2FA covers login).
- **Client ID Metadata Documents (CIMD),** which newer MCP spec revisions prefer over Dynamic Client
  Registration. The library supports it, but it is left for a follow-up once DCR works end to end.
- **Step-up authorization:** answering HTTP 403 `insufficient_scope` so the client asks for more scopes.
  A missing scope is reported as a tool error instead (see design).
- **Token revocation UI and key rotation.**
