## Context

JobHuntr serves MCP over streamable HTTP at `http://127.0.0.1:8080/mcp` with no authentication. The
original design (D10) bound it to loopback for that reason. It also grouped every tool into read /
write / trigger (`@ToolGroup`) "so they can map onto OAuth scopes later". This change is that later
step, done mainly to learn how MCP authorization works end to end. It must stay optional, so the
single-user local setup keeps working with no login.

The MCP authorization spec separates two roles. This design keeps them separate so each one is visible:

- **Resource server (JobHuntr).** It accepts bearer tokens and tells clients where to get them, through
  Protected Resource Metadata (RFC 9728) and a `WWW-Authenticate` header on `401`.
- **Authorization server (new `auth-server/`).** It logs the user in and issues tokens. It publishes
  Authorization Server Metadata (RFC 8414) and lets clients register themselves (RFC 7591). It requires
  PKCE and binds each token to the resource it was asked for (RFC 8707).

The flow a client goes through the first time:

```mermaid
sequenceDiagram
    participant C as Claude Code / mcp-remote
    participant J as JobHuntr :8080 (resource server)
    participant A as auth-server :9000
    participant B as Browser (you)
    C->>J: POST /mcp (no token)
    J-->>C: 401 WWW-Authenticate: Bearer resource_metadata=".../.well-known/oauth-protected-resource"
    C->>J: GET /.well-known/oauth-protected-resource
    J-->>C: { resource: http://127.0.0.1:8080/mcp, authorization_servers: [http://127.0.0.1:9000] }
    C->>A: GET /.well-known/oauth-authorization-server
    A-->>C: endpoints, PKCE S256, registration_endpoint, scopes
    C->>A: POST /connect/register (redirect_uri = http://localhost:<port>/callback)
    A-->>C: client_id
    C->>B: open /oauth2/authorize?code_challenge=…&resource=http://127.0.0.1:8080/mcp&scope=…
    B->>A: log in, approve scopes
    A-->>C: redirect with code
    C->>A: POST /oauth2/token (code + code_verifier + resource)
    A-->>C: access token (JWT, aud = MCP URL) + refresh token
    C->>J: POST /mcp, Authorization: Bearer <jwt>
    J->>A: GET JWKS (once, cached)
    J-->>C: 200, MCP session
```

**Constraints:**
- Spring Boot 4.2, Spring Security 7 (which now includes Spring Authorization Server), Spring AI 2.1,
  WebMVC, Java 21.
- The community library `mcp-security` 0.1.15 supports Spring AI 2.0.x and 2.1.x and WebMVC only. That
  matches this app.

## Goals / Non-Goals

**Goals:**
- With the switch on, follow the MCP authorization spec closely enough that Claude Code and
  `mcp-remote` complete discovery, registration and login unaided.
- With the switch off, change nothing a user can see.
- Make each part of the flow visible and testable: discovery, `401` challenge, audience check, scopes,
  refresh.
- Keep both servers on loopback.

**Non-Goals:** see the proposal. The main ones:
- Origin and Host header checks: a separate change.
- CIMD
- step-up `403 insufficient_scope`
- multiple users
- remote hosting

## Decisions

### D1. A separate authorization server app, not embedded and not Keycloak
`auth-server/` is a standalone Spring Boot project with its own `pom.xml` and `mvnw` use
(`./mvnw -f auth-server/pom.xml spring-boot:run`) on 127.0.0.1:9000. It is built on Spring Security's
authorization server and `mcp-authorization-server` 0.1.15. That library adds Dynamic Client
Registration that works with MCP clients, resource-indicator support, and a validator that accepts any
port on a `localhost` redirect URI.

**Alternatives considered:**
- **Running the authorization server inside JobHuntr.** One process, but it blurs the two roles. It
  would also share one Spring Security setup between the login page and the bearer-token API, which is
  harder to understand and to switch off. Rejected because the point is to learn the separation.
- **Keycloak in Docker Compose.** Realistic, and DCR works. But it's configuration rather than code, it
  adds a heavy container, and its MCP-specific details (audience mapping, anonymous DCR policy) are
  admin-console settings. Rejected for a Java learning exercise, though a README note can mention it.
- **Converting the root to a multi-module Maven build.** Rejected. It changes every existing command and
  the eval invocation. A standalone second project keeps the main build untouched.

### D2. The switch: `jobhuntr.mcp.auth.enabled`, chosen explicitly at startup
JobHuntr adds `spring-boot-starter-security`. Once Spring Security is on the classpath, Spring Boot
secures everything by default (HTTP Basic with a generated password). So both modes need an explicit
`SecurityFilterChain`, each conditional on the property:

- **Off** (default, `JOBHUNTR_MCP_AUTH` unset or false):
  - A chain permits all requests and turns off CSRF, HTTP Basic, the login form and sessions.
  - The auto-configured user that comes with a generated password is excluded.
  - The startup log states "MCP authentication: off (loopback only)".
- **On:**
  - A chain requires authentication for all requests, configured with
    `McpServerOAuth2Configurer.mcpServerOAuth2()`. That gives Protected Resource Metadata, the
    `WWW-Authenticate` challenge, JWT validation against the issuer, and the audience check
    (`validateAudienceClaim(true)`).
  - CSRF is off, because these are bearer-token requests with no cookies.
  - The startup log states "MCP authentication: OAuth (issuer …)".

We use the lower-level `mcp-server-security` module rather than `mcp-server-security-spring-boot`.
The Boot module switches itself on whenever an issuer URI is set, and the point here is for the switch
to be visible.

**Alternative considered:** Spring profiles (`--spring.profiles.active=oauth`). Rejected. A boolean
reads more plainly in `.env`, can be set inline the same way `JOBHUNTR_REEXTRACT` is, and needs nothing
from the profile mechanism.

### D3. JobHuntr starts even if the authorization server is down
JWT validation uses an issuer location that is resolved lazily on first use. It does not call
`JwtDecoders.fromIssuerLocation`, which fetches at startup. JobHuntr therefore starts and ingests
normally while auth-server is stopped. MCP requests get `401` until it is back. The JWKS is cached,
and the key set is refreshed when an unknown key id appears.

### D4. Scopes come from `@ToolGroup`, checked by one aspect
**Scopes:**
- `jobs:read`: `search_jobs`, `get_job`, `get_run`, the three resources, and the `triage_new` prompt.
- `jobs:write`: `set_job_status`.
- `jobs:trigger`: `refresh_sources`.

**How they are checked:**
- A single Spring AOP aspect wraps every `@McpTool`, `@McpResource` and `@McpPrompt` method. It only
  exists when auth is on.
- It reads the required scope from `@ToolGroup` (resources and prompts are read) and checks the
  authorities of the current `Authentication`, which `mcp-security` populates on the request thread.
- If the scope is missing, the aspect returns a tool error, using the existing tool-error contract with
  `isError=true`. The message says something like "this token lacks scope jobs:write; reconnect and
  approve it".

**Defaults:**
- The authorization server offers all three scopes.
- The consent page lets the user see them.
- Clients that ask for no scope get all three, so plain Claude Code works without configuration.

**Alternatives considered:**
- **`@PreAuthorize` on every method.** It duplicates the information `@ToolGroup` already holds, and it
  can drift out of sync with it. There is a test that checks hints against `@ToolGroup`. The aspect
  keeps one source of truth.
- **HTTP `403 insufficient_scope` with step-up.** This is what the spec prefers. But the scope is only
  known after the JSON-RPC body has been parsed, which is deeper than the HTTP filter. Deferred.

### D5. Audience is bound to the MCP URL
- The resource identifier is `http://127.0.0.1:8080/mcp`. It can be configured, and it is advertised in
  the Protected Resource Metadata.
- The authorization server puts the requested `resource` into the token's `aud` claim.
- JobHuntr rejects tokens whose `aud` doesn't contain it.

This is the RFC 8707 "token passthrough" defence the MCP spec asks for. It's cheap here because both
sides support it.

### D6. Authorization server state persists in Postgres and a key file
- **The signing key** (RSA 2048) is generated once and stored as a JWK file under
  `~/.cache/jobhuntr/auth-server/` with owner-only permissions. Tokens stay valid across restarts.
- **Registered clients, authorizations and consents** are stored with Spring Security's JDBC
  repositories, in schema `authserver` in the existing Postgres. The auth-server's own Flyway creates
  the schema; the DDL is copied from Spring Security's bundled schema files.
- Without persistence, every auth-server restart would forget the client that Claude Code registered,
  and Claude Code would fail until its stored auth was cleared.

**Lifetimes:** access tokens 1 hour, refresh tokens 30 days. Refresh tokens are issued to public
clients that use PKCE, so the user isn't sent back to the browser every hour.

**Alternative considered:** in-memory everything. Simpler, but with the re-registration problem above.
Rejected, apart from tests.

### D7. One local user, credentials from the environment
- `JOBHUNTR_AUTH_USER` (default `jobhuntr`) and `JOBHUNTR_AUTH_PASSWORD` (required: auth-server refuses
  to start without it). The password is hashed with bcrypt in memory at startup.
- Login uses Spring Security's form login page, and consent uses its consent page. No custom UI.

### D8. Clients
- **Claude Code:** `claude mcp add --transport http jobhuntr http://127.0.0.1:8080/mcp` stays the same.
  On the first `401` it runs discovery, DCR and the browser login. It stores the tokens itself.
- **Claude Desktop:** `mcp-remote` does the same OAuth flow and keeps its tokens under `~/.mcp-auth`.
- **Redirect URIs:** both clients register `http://localhost:<port>/…` redirects. DCR accepts loopback
  redirects only. The localhost wildcard-port validator from `mcp-authorization-server` accepts the
  dynamic port.

### D9. Tests
**JobHuntr (Testcontainers Postgres as now, no real auth-server):**
- **Off mode:** the existing MCP tests run unchanged. `initialize` with no token succeeds.
- **On mode, discovery and the `401` challenge:** test with MockMvc.
  - `/mcp` without a token gives `401`, and `WWW-Authenticate` contains `resource_metadata=`.
  - The metadata document names the issuer and the resource.
- **On mode, scopes:** use `spring-security-test` `jwt()` tokens.
  - A `jobs:read` token can call `search_jobs`.
  - Calling `set_job_status` with that token gives a tool error naming `jobs:write`.
  - A token with the wrong `aud` gives `401`.

**auth-server:** a Spring Boot test against Testcontainers Postgres.
- The metadata endpoint advertises PKCE S256 and the registration endpoint.
- DCR returns a `client_id`.
- A full authorization-code + PKCE exchange, driven with MockMvc and a logged-in user, yields a JWT
  with the requested `aud` and scopes.

**Manual end-to-end:** Claude Code connects, logs in, calls a read tool and a write tool. Do it once
and record the result in the README.

## Risks / Trade-offs

- **The community library may change, or stop keeping up with Spring AI.** → Mitigations:
  - Pin 0.1.15.
  - Keep everything behind the switch, so the default path doesn't depend on it at runtime.
  - The resource-server side is thin enough to replace with plain Spring Security if needed.
- **Claude Code's OAuth implementation may differ from the spec in details,** such as the redirect
  port, whether it sends `resource`, or scope handling. → Mitigation: task 1 is a spike against the
  library's sample servers before building anything. If Claude Code doesn't send `resource`, the
  authorization server defaults the audience to the only resource it serves.
- **Adding Spring Security could change behaviour when auth is off,** for example by blocking the SSE
  GET stream, adding CSRF on POST, or creating sessions. → Mitigation: the off-mode chain permits
  everything, and the existing MCP integration tests run in off mode.
- **The signing key file is a secret on disk.** → Mitigations: owner-only permissions, stored outside
  the repo, `.gitignore` unchanged because the file isn't under the repo. It's documented.
- **More moving parts when auth is on:** two processes plus Postgres. → Acceptable, because it's
  opt-in. The README gives the start order and a troubleshooting note ("401 everywhere: is auth-server
  running?").

## Migration Plan

Nothing to migrate. The default is off.

**To try it:**
1. Set `JOBHUNTR_AUTH_PASSWORD`.
2. Start auth-server.
3. Start JobHuntr with `JOBHUNTR_MCP_AUTH=true`.
4. Reconnect the clients; they open a browser once.

**Rollback:** unset the switch and restart JobHuntr. The `authserver` schema can stay; it's unused.

## Open Questions

- Does Claude Code send the `resource` parameter and a scope list, and what redirect URI does it
  register? The spike (task 1) answers this.
- Does `mcp-remote` handle a `401` on the initial POST, or does it expect one on the SSE GET? Also
  covered by the spike.
- Which metadata path does `mcp-security` serve: the root, the path-specific one (`/mcp` suffix), or
  both? The spec requires both, so add whichever is missing. Check this in the spike.
- Off mode does not expose any discovery metadata. That is settled in the specs.
