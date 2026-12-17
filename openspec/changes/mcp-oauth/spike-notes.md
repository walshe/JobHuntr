# Spike notes: mcp-security 0.1.15 samples (tasks 1.1–1.3)

Status: **in progress** (2026-12-17). The server-side probes are done. The client checks (Claude Code,
`mcp-remote`) are next.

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

## Still to do

- [ ] Claude Code: run `claude mcp add --transport http oauth-spike http://localhost:8090/mcp`, then
  `/mcp`, **Authenticate**, and log in with `user` / `password`. Then call `greet`. Restart Claude Code
  and check that it stays connected. Record from the access logs:
  - the redirect URI and port it registers
  - whether it sends `resource` and `scope`
  - which metadata path it fetches
- [ ] Afterwards, remove the test server: `claude mcp remove oauth-spike`.
- [ ] `mcp-remote`: the same checks via `npx -y mcp-remote http://localhost:8090/mcp`. It stores its
  tokens under `~/.mcp-auth`.
- [ ] Task 1.3: register the GitHub OAuth app (callback
  `http://127.0.0.1:9000/login/oauth2/code/github`) and get the numeric ID with
  `gh api user --jq .id`.
- [ ] Task 1.4: fold findings 2, 4 and 6, and the client results, into design.md's decisions and
  Open Questions.
