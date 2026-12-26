# mcp-authorization Specification

## Purpose
Optional OAuth 2.1 for the MCP endpoint: JobHuntr as a resource server (protected resource metadata, token challenge and validation, scopes per tool group, session binding) and a separate local authorization server (client registration, authorization code with PKCE, GitHub login limited to an allowlist, persistence).
## Requirements
### Requirement: Protected resource metadata
When authentication is on, the system SHALL publish OAuth 2.0 Protected Resource Metadata (RFC 9728) without requiring a token, at `/.well-known/oauth-protected-resource` and at the path-specific location for the MCP URL (`/.well-known/oauth-protected-resource/mcp`). The document SHALL contain `resource` (the MCP endpoint URL, default `http://127.0.0.1:8080/mcp`, configurable), `authorization_servers` (a list holding the configured issuer, default `http://127.0.0.1:9000`, env `JOBHUNTR_AUTH_ISSUER`) and `scopes_supported` (`jobs:read`, `jobs:write`, `jobs:trigger`).

#### Scenario: Metadata names the issuer
- **WHEN** authentication is on and a client requests `/.well-known/oauth-protected-resource`
- **THEN** it SHALL receive 200 JSON whose `resource` is the MCP URL and whose `authorization_servers` contains the issuer

### Requirement: Bearer token challenge
When authentication is on, every request to `/mcp` without a valid bearer token SHALL receive HTTP 401 with a `WWW-Authenticate: Bearer` header carrying `resource_metadata` set to the URL of the protected resource metadata. No MCP processing SHALL happen for such a request.

#### Scenario: No token
- **WHEN** authentication is on and a client POSTs an `initialize` request to `/mcp` with no Authorization header
- **THEN** it SHALL receive 401 and a `WWW-Authenticate` header whose `resource_metadata` is an absolute URL on 127.0.0.1:8080 that returns the protected resource metadata

#### Scenario: Malformed or expired token
- **WHEN** authentication is on and a client sends a bearer token that is not a valid JWT, is expired, or is signed by an unknown key
- **THEN** it SHALL receive 401 with `WWW-Authenticate` error `invalid_token`

### Requirement: Token validation
When authentication is on, the system SHALL accept a bearer token only if it is a JWT signed by a key from the issuer's published JWK set, its `iss` equals the configured issuer, it is not expired, and its `aud` contains the MCP resource URL. The issuer's keys SHALL be fetched on first use and cached, so the application SHALL start and ingest while the authorization server is unreachable.

#### Scenario: Token for another resource
- **WHEN** a client sends a token signed by the issuer whose `aud` is `http://127.0.0.1:9999/other`
- **THEN** it SHALL receive 401

#### Scenario: Authorization server down at startup
- **WHEN** authentication is on and the authorization server is not running when the application starts
- **THEN** the application SHALL start, scheduled ingestion SHALL run, and MCP requests SHALL receive 401 until tokens can be validated

### Requirement: Session binding
When authentication is on, each MCP session SHALL be bound to the `sub` of the token that started it. A request carrying that session's `Mcp-Session-Id` with a valid token for a different subject SHALL receive HTTP 403 and SHALL NOT be processed.

#### Scenario: Another subject reuses a session
- **WHEN** a client with a token for `github:1` initializes a session, and a request with a valid token for `github:2` sends that session's `Mcp-Session-Id`
- **THEN** the second request SHALL receive 403, while further requests from `github:1` on the session SHALL succeed

### Requirement: Scope enforcement
When authentication is on, a tool, resource or prompt call SHALL succeed only if the token carries the scope of its group (see mcp-surface "Tool groups and annotations"). A call whose token lacks the scope SHALL return a tool error (`isError=true`), or for resources and prompts an MCP error, whose message names the missing scope and says to reconnect and approve it. The call SHALL have no side effects.

#### Scenario: Read token reads
- **WHEN** a client with a token holding only `jobs:read` calls search_jobs
- **THEN** it SHALL receive normal results

#### Scenario: Read token cannot write
- **WHEN** a client with a token holding only `jobs:read` calls set_job_status
- **THEN** it SHALL receive a tool error naming `jobs:write`, and no status SHALL change

#### Scenario: Trigger needs its own scope
- **WHEN** a client with a token holding `jobs:read` and `jobs:write` calls refresh_sources
- **THEN** it SHALL receive a tool error naming `jobs:trigger`, and no run SHALL start

### Requirement: Authorization server metadata and registration
A separate authorization server application SHALL listen on 127.0.0.1 only (default port 9000) and publish OAuth 2.0 Authorization Server Metadata (RFC 8414) at `/.well-known/oauth-authorization-server`, advertising the authorization, token, JWK set and registration endpoints, `code_challenge_methods_supported` containing `S256`, grant types `authorization_code` and `refresh_token` only, and scopes `jobs:read`, `jobs:write`, `jobs:trigger`. It SHALL support Dynamic Client Registration (RFC 7591) without an initial access token, accepting only `http` redirect URIs on `localhost` or `127.0.0.1` (any port, any path). It SHALL register public clients (`token_endpoint_auth_method` `none`, no secret) and confidential clients (`client_secret_post` or `client_secret_basic`, issued a secret), SHALL reject any other `token_endpoint_auth_method`, and SHALL require PKCE S256 for both. A requested `scope` SHALL NOT cause rejection: the client SHALL be registered with the requested scopes that are among `jobs:read`, `jobs:write`, `jobs:trigger`, other scopes SHALL be ignored, and a client left with none SHALL be registered with all three.

#### Scenario: Discovery
- **WHEN** a client requests `/.well-known/oauth-authorization-server` from the authorization server
- **THEN** it SHALL receive metadata with `registration_endpoint` and `code_challenge_methods_supported` containing `S256`

#### Scenario: Client registers itself
- **WHEN** a client POSTs a registration with redirect URI `http://localhost:53123/callback`
- **THEN** it SHALL receive 201 with a `client_id` and no client secret

#### Scenario: Confidential client with OIDC scopes registers
- **WHEN** a client POSTs a registration with redirect URI `http://localhost:30976/oauth/callback`, `token_endpoint_auth_method` `client_secret_post` and `scope` `openid email profile`
- **THEN** it SHALL receive 201 with a `client_id` and a `client_secret`, and its registered scopes SHALL be `jobs:read jobs:write jobs:trigger`

#### Scenario: Requested job scopes are kept
- **WHEN** a client registers with `scope` `jobs:read openid`
- **THEN** it SHALL receive 201 and its registered scope SHALL be `jobs:read`

#### Scenario: Unusable client authentication method refused
- **WHEN** a client registers with `token_endpoint_auth_method` other than `none`, `client_secret_basic` or `client_secret_post` (such as `private_key_jwt`)
- **THEN** the registration SHALL be rejected with `invalid_client_metadata`, and the metadata SHALL advertise only those three methods

#### Scenario: Non-loopback redirect refused
- **WHEN** a client registers with redirect URI `https://example.com/callback`
- **THEN** the registration SHALL be rejected with `invalid_redirect_uri`

### Requirement: Authorization code flow with PKCE
The authorization server SHALL issue tokens only through the authorization code grant with PKCE (S256) and through refresh. Authorization requests without a code challenge SHALL be rejected. The user SHALL authenticate as described in "Login with GitHub" and approve the requested scopes on a consent page. A request with no scope SHALL be treated as requesting all the job scopes the client registered for (all three for a client that registered for none). The access token SHALL be a JWT with `aud` set to the requested `resource` parameter, or to the MCP resource URL when none is given, and with the granted scopes in `scope`. Access tokens SHALL live 1 hour and refresh tokens 30 days.

#### Scenario: Login issues a bound token
- **WHEN** a registered client completes authorization with a code challenge, `resource=http://127.0.0.1:8080/mcp` and scopes `jobs:read jobs:write`, the user logs in and approves, and the client exchanges the code with the matching verifier
- **THEN** it SHALL receive a JWT access token with `aud` containing `http://127.0.0.1:8080/mcp` and `scope` `jobs:read jobs:write`, and a refresh token

#### Scenario: No scope requested
- **WHEN** a client registered with scope `jobs:read` sends an authorization request with no `scope`
- **THEN** the consent page SHALL offer `jobs:read` only, and the request SHALL NOT fail with `invalid_scope`

#### Scenario: Missing PKCE
- **WHEN** a client sends an authorization request without `code_challenge`
- **THEN** the request SHALL be rejected

### Requirement: Login with GitHub
The authorization server SHALL hold no user passwords. It SHALL authenticate the user by OAuth login against a GitHub OAuth app (`JOBHUNTR_GITHUB_CLIENT_ID`, `JOBHUNTR_GITHUB_CLIENT_SECRET`), requesting no GitHub scopes beyond the public profile, and SHALL admit only GitHub accounts whose numeric user ID is listed in `JOBHUNTR_ALLOWED_GITHUB_IDS` (comma-separated). Access tokens it issues SHALL carry `sub` = `github:<id>`. The allowlist SHALL be checked again whenever a token is issued, at code exchange and on refresh, so an account removed from it (followed by a restart) gets no further tokens. The GitHub access token SHALL NOT be stored beyond the login or passed to the MCP server. Each login, refused login and token issuance SHALL be logged at INFO with the GitHub ID and client ID, and never with a token or secret.

#### Scenario: Unauthenticated authorize goes to GitHub
- **WHEN** a browser with no session opens the authorization endpoint
- **THEN** it SHALL be redirected to GitHub's authorize URL for the configured OAuth app

#### Scenario: Allowlisted account
- **WHEN** GitHub returns a user whose `id` is in the allowlist
- **THEN** the user SHALL reach the consent page and the flow SHALL continue

#### Scenario: Account not on the allowlist
- **WHEN** GitHub returns a user whose `id` is not in the allowlist
- **THEN** the authorization server SHALL show an access-denied page, SHALL NOT issue an authorization code, and SHALL log the refused ID

#### Scenario: Account removed from the allowlist
- **WHEN** a client holds a refresh token for `github:<id>` and that ID is no longer in `JOBHUNTR_ALLOWED_GITHUB_IDS`
- **THEN** the refresh SHALL fail with `invalid_grant` and no access token SHALL be issued

#### Scenario: GitHub settings missing
- **WHEN** the authorization server starts without `JOBHUNTR_GITHUB_CLIENT_ID`, `JOBHUNTR_GITHUB_CLIENT_SECRET`, or with an empty `JOBHUNTR_ALLOWED_GITHUB_IDS`
- **THEN** it SHALL fail to start with a message naming the missing variable

### Requirement: Authorization server persistence
The authorization server SHALL keep registered clients, authorizations and consents in Postgres in a schema `authserver`, created by its own migrations and separate from the application's tables. It SHALL keep its token signing key in a file outside the repository (default `~/.cache/jobhuntr/auth-server/jwk.json`) readable only by the owner, generating it on first start. After a restart of the authorization server, previously registered clients, unexpired tokens and refresh tokens SHALL keep working.

#### Scenario: Restart keeps clients and tokens
- **WHEN** a client has registered and obtained tokens, and the authorization server is restarted
- **THEN** the existing access token SHALL still be accepted by the MCP server and the refresh token SHALL still yield a new access token

