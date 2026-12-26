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
    participant G as GitHub
    C->>J: POST /mcp (no token)
    J-->>C: 401 WWW-Authenticate: Bearer resource_metadata=".../.well-known/oauth-protected-resource/mcp"
    C->>J: GET /.well-known/oauth-protected-resource/mcp
    J-->>C: { resource: http://127.0.0.1:8080/mcp, authorization_servers: [http://127.0.0.1:9000], scopes_supported: [jobs:*] }
    C->>A: GET /.well-known/oauth-authorization-server
    A-->>C: endpoints, PKCE S256, registration_endpoint, scopes
    C->>A: POST /oauth2/register (redirect_uri = http://localhost:<port>/…, scope = jobs:*)
    A-->>C: client_id
    C->>B: open /oauth2/authorize?code_challenge=…&resource=http://127.0.0.1:8080/mcp&scope=…
    B->>A: GET /oauth2/authorize (no session)
    A-->>B: redirect to GitHub login
    B->>G: log in (GitHub 2FA), approve the GitHub app
    G-->>A: code → auth-server exchanges it, reads user id
    A->>A: id on JOBHUNTR_ALLOWED_GITHUB_IDS? else access denied
    B->>A: approve jobs:* scopes (consent page)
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
Registration that works with MCP clients and resource-indicator support. The spike showed that its
defaults are not enough on their own (see D8): out of the box it accepts any redirect URI, rejects any
requested scope at registration, and advertises grant types we don't want. We customise those.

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
    `McpServerOAuth2Configurer.mcpServerOAuth2()`. That gives Protected Resource Metadata (served at
    both the root and the `/mcp` path, confirmed in the spike), the `WWW-Authenticate` challenge, and
    the audience check (`validateAudienceClaim(true)`).
  - We give the configurer our own `JwtDecoder` (D3) instead of its issuer-URI path.
  - Session binding (`sessionBinding`) ties each MCP session to the token's `sub`, so another subject's
    token can't use it (MCP security best practices, session hijacking). Bindings are in memory; a
    JobHuntr restart drops them along with the sessions themselves.
  - The metadata is customised to add `scopes_supported` (the library leaves it out, and clients
    choose what to request from it) and to drop the `tls_client_certificate_bound_access_tokens: true`
    claim, which doesn't apply here.
  - CSRF is off, because these are bearer-token requests with no cookies.
  - The startup log states "MCP authentication: OAuth (issuer …)".

We use the lower-level `mcp-server-security` module rather than `mcp-server-security-spring-boot`.
The Boot module switches itself on whenever an issuer URI is set, and the point here is for the switch
to be visible.

**Alternative considered:** Spring profiles (`--spring.profiles.active=oauth`). Rejected. A boolean
reads more plainly in `.env`, can be set inline the same way `JOBHUNTR_REEXTRACT` is, and needs nothing
from the profile mechanism.

### D3. JobHuntr starts even if the authorization server is down
The spike confirmed this needs our own code: the library's issuer-URI path resolves the issuer at
startup, and the sample MCP server fails to start ("Unable to resolve the Configuration with the
provided Issuer") when the authorization server is down. So we build the `JwtDecoder` ourselves.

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
- Clients that ask for no scope get every job scope they registered for: all three for a client that
  registered with none, like Claude Code (which asked for none against the sample, because it advertises
  no scopes). Using the registration rather than always all three keeps a client registered for fewer
  scopes from failing with `invalid_scope`.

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
- The check is our own validator in the JWT decoder, not the library's `validateAudienceClaim(true)`.
  The library builds the expected audience, and the metadata's `resource`, from the request's Host
  header, so a request saying `Host: localhost` would expect a `localhost` audience. Pinning both to
  the configured URL means a forged Host can't change what is accepted. The cost: clients must use the
  configured URL (`http://127.0.0.1:8080/mcp`), not `localhost`.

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
clients that use PKCE, so the user isn't sent back to the browser every hour. Each rotated refresh
token gets a fresh 30 days, so a client in daily use never has to log in again. That is a choice, not
an oversight: what stops a removed account is the allowlist, checked again on every refresh (D7), not
the refresh lifetime. A fixed 30 days from login would also send Claude Code back to the browser
monthly for no gain to a single user.

**No revocation for public clients.** Spring's revocation endpoint authenticates the client, and a
public client has nothing to authenticate with except its `client_id`; the refresh-only exception
below is not extended to it. Nothing we tested calls revoke. To cut a client off, take its account off
the allowlist, or delete its row from `authserver.oauth2_authorization`.

**Refresh tokens for public clients.** Spring's authorization server doesn't issue them by default: its
refresh token generator skips public clients, and it only authenticates a public client by its PKCE
verifier, which a refresh request doesn't carry. Without them Claude Code would reopen the browser every
hour. So the auth server adds a refresh token generator without that exclusion, and a client
authentication step that accepts a public client's `client_id` alone **only** on
`grant_type=refresh_token` requests (code exchanges still go through the PKCE check). OAuth 2.1 allows
this when refresh tokens rotate, and ours do: every refresh returns a new one and the old one stops
working.

**Stored JSON.** Authorizations are stored with the principal and token claims as JSON, read back
through Spring Security's Jackson allowlist. So the principal's attributes are strings, and `aud` is a
`Collections.singletonList`; a `Long` or a `List.of(...)` can't be read back. The principal's
authorities are rebuilt as well: the ones Spring's GitHub user service returns carry the whole GitHub
profile (numbers included), which would both store more than D7 allows and break the code exchange.

**Alternative considered:** in-memory everything. Simpler, but with the re-registration problem above.
Rejected, apart from tests.

### D7. Login is delegated to GitHub, allowlisted by user ID
auth-server holds no passwords. Its login step is Spring Security `oauth2Login` against a GitHub OAuth
app, using `CommonOAuth2Provider.GITHUB` and no extra GitHub scopes, because the public profile is
enough. This makes auth-server two things at once: an OAuth *client* of GitHub, and an OAuth
*authorization server* for MCP clients. The two flows chain together:

1. Claude Code is sent to `/oauth2/authorize` on auth-server.
2. auth-server has no session yet, so it redirects to GitHub.
3. You log in to GitHub (with GitHub's own 2FA) and approve the GitHub app.
4. GitHub redirects to `http://127.0.0.1:9000/login/oauth2/code/github`.
5. auth-server reads the GitHub user's numeric `id`. If it is in `JOBHUNTR_ALLOWED_GITHUB_IDS`
   (comma-separated), the login succeeds. Otherwise it is refused with "this GitHub account is not
   allowed", and the refusal is logged with the ID.
6. auth-server shows its consent page for `jobs:*`, then returns the authorization code to Claude Code.

**Details:**
- **The allowlist uses numeric IDs, not usernames,** because usernames can be renamed and then
  re-registered by someone else.
- **Token claims:** `sub` is `github:<id>`, and a `login` claim carries the username, for logs only.
- **The allowlist is checked again on every token,** at code exchange and on refresh, not only at
  login. Otherwise a removed account keeps its access for as long as its client keeps refreshing.
  Changing the allowlist needs a restart; the account is then cut off at its next refresh, within an
  hour.
- **GitHub's own token is not passed on.** It is used once to read the profile and then discarded.
  JobHuntr never sees it. This is the MCP spec's "no token passthrough" rule.
- **Audit:** one INFO log line per login, refused login and token issued. Each line names the GitHub ID
  and the client.
- **Configuration:** `JOBHUNTR_GITHUB_CLIENT_ID`, `JOBHUNTR_GITHUB_CLIENT_SECRET` and
  `JOBHUNTR_ALLOWED_GITHUB_IDS` are all required. auth-server refuses to start without them and says
  which one is missing. An empty allowlist counts as missing: an allowlist with nobody on it is a
  mistake, not a policy.

**Alternatives considered:**
- **A local user with a password from `.env`.** Simpler and works offline. But it brings password
  handling (hashing, brute force, no reset), and it teaches less. Rejected.
- **GitHub as the authorization server directly.** Not possible: GitHub has no Dynamic Client
  Registration, and it can't issue tokens with JobHuntr as the audience or with our scopes.
- **Discord.** The same pattern would work. GitHub was chosen because a developer audience already has
  an account, and the OAuth app setup is simpler.
- **Checking GitHub organisation or team membership instead of a list.** That needs the `read:org`
  scope and adds nothing for one person. Deferred.

### D8. Clients, and what registration must accept
The spike (spike-notes.md, findings 7–9) ran both clients against the library's samples. They register
differently, and the sample's defaults only work for one of them:

| | Claude Code 2.1.352 | `mcp-remote` 0.19.0 |
|---|---|---|
| Redirect URI | `http://localhost:<random>/callback` | `http://localhost:<port from server URL>/oauth/callback` |
| Client type | public (`none`) | confidential (`client_secret_post`) |
| `scope` at registration | none | `openid email profile` (when the server advertises none) |
| Sends `resource` | yes | not reached |
| Result against the sample | full flow works; token survives restart | `400 invalid_scope` at registration |

- **Claude Code:** `claude mcp add --transport http jobhuntr http://127.0.0.1:8080/mcp` stays the same.
  On the first `401` it runs discovery, DCR and the browser login, and stores the tokens itself.
- **Claude Desktop:** `mcp-remote` does the same flow and keeps its tokens under `~/.mcp-auth`.

So our registration endpoint departs from the sample's defaults in three ways:

- **Requested scopes are filtered, not rejected.** Spring Authorization Server's open registration
  rejects any non-empty `scope`. Ours grants the subset of `jobs:read jobs:write jobs:trigger` that is
  requested, silently drops anything else (such as `openid email profile`), and registers all three
  when nothing usable is left.
- **Public and confidential clients are both accepted.** A client asking for `client_secret_post` or
  `client_secret_basic` gets a secret; one asking for `none` doesn't. Every client must use PKCE S256
  (`requireProofKey`), secret or not.
- **Redirect URIs must be loopback.** The sample accepted `https://example.com/callback`. Ours accepts
  only `http://localhost` and `http://127.0.0.1`, on any port and path, and rejects the rest with
  `invalid_redirect_uri`.

Two implementation notes from building it:
- On Spring Security 7.2, the library's `authorizationCodeRequestValidator(...)` has no effect: the
  authorize endpoint's own validator setting overrides the library's post-processor. Our authorize
  rules (any port on `localhost`, `resource` must be the MCP URL) are set on the endpoint directly.
- Spring 7.2 also serves pushed authorization requests (`/oauth2/par`) by default, without advertising
  them. That endpoint builds its own validator and converter, so it gets the same rules and scope
  filtering explicitly; otherwise a confidential client could push any `resource`.
- Our token generator (needed for public-client refresh tokens) replaces Spring's default one, and with
  it Spring's customiser that binds a token to a DPoP key (`cnf.jkt`). Spring still advertises and
  accepts DPoP, so a DPoP client would get unbound tokens and then fail every refresh. The claim is
  added in our customiser instead. Neither Claude Code nor `mcp-remote` uses DPoP. JobHuntr's `/mcp`
  rejected DPoP-bound tokens until DPoP was switched on in its resource server (task 6.1, spike
  finding 13); it now accepts them with a matching proof and refuses them without one.
  Two gaps in Spring's DPoP support were closed after review: its DPoP challenge has no
  `resource_metadata`, so a failed DPoP request now gets it added (as the Bearer challenge has), and
  the protected resource metadata now lists `dpop_signing_alg_values_supported` (the RSA and EC
  algorithms Spring's proof verifier accepts). Tests also show that the DPoP path applies the same
  audience check, scope checks and session binding as Bearer.
- An empty signing key file is refused with a message, not replaced: the key is linked into place
  complete, so an empty file means something else went wrong, and deleting it could race another start.
- Spring's GitHub preset always asks GitHub for `read:user`. The registration is spelled out instead,
  with no GitHub scopes: public profile data (the numeric ID and login) is all the server reads.

The advertised grant types are cut down to `authorization_code` and `refresh_token` (the sample also
offers `client_credentials` and token exchange).

One quirk to expect: after logging in, Claude Code's first `POST /mcp` reused the MCP session ID from
the failed 401 attempt and got `400`, then recovered on its own. No change is needed for it.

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

**auth-server:** a Spring Boot test against Testcontainers Postgres. GitHub is never called in tests.
The logged-in GitHub user is simulated with `spring-security-test`'s `oauth2Login()`.
- The metadata endpoint advertises PKCE S256 and the registration endpoint.
- DCR returns a `client_id`.
- An unauthenticated `/oauth2/authorize` redirects to the GitHub login.
- An allowlisted GitHub user completes a full authorization-code + PKCE exchange (MockMvc) and gets a
  JWT with the requested `aud`, the scopes and `sub = github:<id>`.
- A GitHub user who isn't on the allowlist is refused, and no code is issued.

**Manual end-to-end:** Claude Code connects, logs in, calls a read tool and a write tool. Do it once
and record the result in the README.

## Risks / Trade-offs

- **The community library may change, or stop keeping up with Spring AI.** → Mitigations:
  - Pin 0.1.15.
  - Keep everything behind the switch, so the default path doesn't depend on it at runtime.
  - The resource-server side is thin enough to replace with plain Spring Security if needed.
- **Clients differ from the spec and from each other in details.** The spike found real differences
  (D8): `mcp-remote` registers as a confidential client and asks for OIDC scopes. → Mitigation: the
  registration rules in D8, and a manual run with both clients (task 6.1). If a client doesn't send
  `resource`, the authorization server defaults the audience to the only resource it serves.
- **Adding Spring Security could change behaviour when auth is off,** for example by blocking the SSE
  GET stream, adding CSRF on POST, or creating sessions. → Mitigation: the off-mode chain permits
  everything, and the existing MCP integration tests run in off mode.
- **The signing key file is a secret on disk.** → Mitigations: owner-only permissions, stored outside
  the repo, `.gitignore` unchanged because the file isn't under the repo. It's documented.
- **Logging in needs GitHub and the internet.** → Refresh tokens don't involve GitHub, so a client
  that is already logged in keeps working offline for up to 30 days. A first login while offline fails
  with a clear page.
- **The GitHub client secret is a secret.** → It lives in `.env`, which is git-ignored, as the
  OpenRouter key does. It is never logged. If it leaks, the damage is limited: someone could pose as
  this GitHub app, but the allowlist still decides who gets JobHuntr tokens.
- **A stolen refresh token isn't detected when it's reused.** Refresh tokens rotate, but if someone
  else refreshes with a stolen one first, they keep the chain and the real client is the one that gets
  `invalid_grant`. Full reuse detection (revoke the whole authorization when a spent token comes back)
  would need the spent tokens kept and looked up, which Spring's JDBC service can't do. → Accepted for
  a loopback, single-user server: the tokens live in the client's own storage on this machine. The
  real client's failed refresh is the signal; the remedy is deleting the account's rows from
  `authserver.oauth2_authorization` (or taking the account off the allowlist).
- **More moving parts when auth is on:** two processes plus Postgres. → Acceptable, because it's
  opt-in. The README gives the start order and a troubleshooting note ("401 everywhere: is auth-server
  running?").

## Migration Plan

Nothing to migrate. The default is off.

**To try it:**
1. Register a GitHub OAuth app with callback `http://127.0.0.1:9000/login/oauth2/code/github`. Put its
   client ID and secret, and your numeric GitHub ID, in `.env`.
2. Start auth-server.
3. Start JobHuntr with `JOBHUNTR_MCP_AUTH=true`.
4. Reconnect the clients; they open a browser once.

**Rollback:** unset the switch and restart JobHuntr. The `authserver` schema can stay; it's unused.

## Open Questions

Answered by the spike (details in spike-notes.md):

- *Does Claude Code send `resource` and a scope list, and what redirect URI does it register?* It sends
  `resource`. It sent no scope, because the sample advertises none. It registers
  `http://localhost:<random port>/callback`. See D8.
- *Does `mcp-remote` handle a `401` on the initial POST?* Yes: it discovers the metadata and tries to
  register. It then failed on scope at registration, which D8 addresses.
- *Which metadata path does `mcp-security` serve?* Both the root and the `/mcp` path. Claude Code
  fetched the `/mcp` one.
- Off mode does not expose any discovery metadata. That is settled in the specs.

Still open:

- Does `mcp-remote` send `resource`, and does its token survive a restart? It never got past
  registration against the sample. Check it in the end-to-end run (task 6.1).
