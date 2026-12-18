# Spike notes: mcp-security 0.1.15 samples (tasks 1.1–1.3)

Status: **done** (2026-12-18). Server-side probes, both client checks and the GitHub OAuth app are
done, and the findings are folded into design.md (D3, D8).

## Setup used

- The library is cloned at tag `v0.1.15` into the session scratchpad (`spike/mcp-security`), so it is
  not durable. To set it up again:
  ```sh
  git clone --depth 1 --branch v0.1.15 https://github.com/spring-ai-community/mcp-security.git
  cd mcp-security
  mise exec java@21 -- ./mvnw -q -DskipTests -Dspring-javaformat.skip=true install \
    -pl samples/sample-authorization-server,samples/sample-mcp-server -am
  ```
- Start the authorization server **first**:
  `./mvnw spring-boot:run -pl samples/sample-authorization-server`. It runs on `localhost:9000`.
  Login is `user` / `password`.
- Then start the MCP server: `./mvnw spring-boot:run -pl samples/sample-mcp-server`. It runs on
  `localhost:8090/mcp`.
- To see what clients send, add the Tomcat access log arguments:
  `-Dspring-boot.run.arguments="--server.tomcat.accesslog.enabled=true --server.tomcat.accesslog.directory=<dir> --server.tomcat.accesslog.prefix=as --server.tomcat.accesslog.buffered=false --server.tomcat.accesslog.pattern=%t_%r_%s_%{User-Agent}i"`

## Findings so far

1. **Versions (task 1.2): OK.** The 0.1.15 parent pom pins Spring Boot 4.2.0 and Spring AI 2.1.0,
   the same versions JobHuntr uses. Both samples build and run on Java 21.
2. **The issuer is resolved eagerly. This conflicts with design D3.** The sample MCP server fails at
   startup if the authorization server is down: `McpServerSecurityAutoConfiguration` →
   `JwtDecoderProviderConfigurationUtils` → "Unable to resolve the Configuration with the provided
   Issuer". **Action:** in JobHuntr, build the `JwtDecoder` ourselves with lazy issuer resolution,
   and give it to the configurer, instead of the configurer's issuer-uri path.
3. **The 401 challenge works.** `POST /mcp` with no token returns `401` and
   `WWW-Authenticate: Bearer resource_metadata=http://localhost:8090/.well-known/oauth-protected-resource/mcp`.
4. **Protected Resource Metadata is served at both paths.**
   - `/.well-known/oauth-protected-resource` gives `resource: http://localhost:8090`.
   - `/.well-known/oauth-protected-resource/mcp` gives `resource: http://localhost:8090/mcp`.
   - Both list `authorization_servers: [http://localhost:9000]`.
   - **Missing:** `scopes_supported`. We need to add it.
   - The metadata also claims `tls_client_certificate_bound_access_tokens: true`, which is odd for
     us. Check whether we can turn it off.
5. **Authorization server metadata** (`/.well-known/oauth-authorization-server`):
   - It advertises `code_challenge_methods_supported: [S256]` and
     `registration_endpoint: /oauth2/register`.
   - Grant types: `authorization_code`, `client_credentials`, `refresh_token` and token-exchange.
   - We only want `authorization_code` and `refresh_token`.
6. **Dynamic Client Registration accepts any redirect URI. That is a gap.**
   - A public client (`token_endpoint_auth_method: none`) with redirect
     `http://localhost:53123/callback` gets `201`, as expected.
   - **But** `https://example.com/callback` also gets `201`.
   - **Action:** add our own loopback-only redirect validation at registration, as the spec requires.

7. **Claude Code (v2.1.352): the full flow works.** From the access logs:
   - `POST /mcp` → `401`, then it fetches `/.well-known/oauth-protected-resource/mcp` (the
     path-specific metadata, not the root one), then the authorization server metadata.
   - It registers a **public** client through DCR with redirect `http://localhost:<random port>/callback`.
     Note `localhost`, not `127.0.0.1`: loopback validation must accept both.
   - The authorize request uses PKCE `S256` and sends `resource=http://localhost:8090/mcp` (RFC 8707).
   - **It sends no `scope` parameter**, because the sample's metadata has no `scopes_supported`.
     Our metadata must list `jobs:read jobs:write jobs:trigger`, or tokens carry no scopes.
   - The sample has consent turned off, so no consent screen appeared. Ours turns it on.
   - After the token exchange, the first `POST /mcp` gets `400` (it reuses the session ID from the
     failed 401 attempt) and Claude Code recovers by itself. Then initialize and list calls succeed.
   - The `greet` tool answered "Hello, user!": `sub` is the username, read from the token as expected.
   - After a restart it reconnects without logging in again, so the token is stored.
8. **`mcp-remote` (0.19.0) fails against the sample at registration.**
   - With no `scopes_supported` it registers with `scope: openid email profile` and
     `token_endpoint_auth_method: client_secret_post` (a **confidential** client, not public),
     redirect `http://localhost:<port derived from server URL>/oauth/callback`.
   - The sample returns `400 invalid_scope`. Probing `/oauth2/register` with curl: **any**
     non-empty `scope` is rejected (`openid`, `profile`, `email` each fail; only an empty scope
     gets `201`). Spring Authorization Server's open registration does not allow requested scopes.
   - `--static-oauth-client-metadata '{"scope":""}'` does not help: the empty string is ignored and it
     falls back to `openid email profile`.
9. **Consequences for our auth server:**
   - DCR must **accept requested scopes**: allow any subset of `jobs:read jobs:write jobs:trigger`,
     and drop (not reject) unknown ones such as `openid email profile`, so `mcp-remote` registers.
   - DCR must accept `client_secret_post` registrations as well as public ones (`none`). The spec's
     "public clients only" rule has to change: issue a secret when asked, and still require PKCE.
   - Loopback redirect validation must accept `localhost` and `127.0.0.1`, any port, any path.

## Still to do

- [x] Claude Code: run `claude mcp add --transport http oauth-spike http://localhost:8090/mcp`, then
  `/mcp`, **Authenticate**, and log in with `user` / `password`. Then call `greet`. Restart Claude Code
  and check that it stays connected. Record from the access logs:
  - the redirect URI and port it registers
  - whether it sends `resource` and `scope`
  - which metadata path it fetches
- [ ] Afterwards, remove the test server: `claude mcp remove oauth-spike`.
- [x] `mcp-remote`: the same checks via `npx -y mcp-remote http://localhost:8090/mcp`. It stores its
  tokens under `~/.mcp-auth`.
- [x] Task 1.3: GitHub accepted the `127.0.0.1` callback for an OAuth App. Client ID, secret and the
  allowlisted ID live in the git-ignored `.env`. Register the GitHub OAuth app (callback
  `http://127.0.0.1:9000/login/oauth2/code/github`) and get the numeric ID with
  `gh api user --jq .id`.
- [x] Task 1.4: fold findings 2, 4, 6, 7, 8 and 9 into design.md's decisions and
  Open Questions.
