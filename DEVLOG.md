# Devlog

## Phase 1: Skeleton (2026-12-27)

**Done:** Spring Boot 4.2.1 project from start.spring.io (Maven, Java 21, jar), `GET /ping`
returning `{"status":"ok"}`, and two tests: the generated `contextLoads` and a `@WebMvcTest`
for the endpoint.

**Decisions**
- Only dependency chosen is Spring Web (`spring-boot-starter-webmvc`); its test starter comes
  with it. Everything else in the stack waits for its phase.
- Maven coordinates `com.aaronyalong:llmux`, base package `com.aaronyalong.llmux`.
- `.gitignore` = the existing local-only entries + `.env` + the generator's file.
- The endpoint test uses a web slice (`@WebMvcTest` + `MockMvcTester`), not a full
  application start, so it stays fast as the app grows.

**Learned**
- `@SpringBootApplication` on a class in the base package is what makes Spring scan that
  package and below for components. Nothing registers the controller by hand.
- A starter is a dependency bundle; the parent POM pins every version, so the `pom.xml`
  lists dependencies with no version numbers.
- `./mvnw` downloads Maven itself, but it still needs a JDK. A JRE has no `javac`, and Maven
  reports that as "release version 21 not supported".

## Phase 2: POST /v1/chat forwarding to Claude (2026-12-27)

**Done:** `POST /v1/chat` takes `{"message": "..."}`, forwards it to the Claude Messages API and
returns `{reply, model, stopReason, usage}`. Settings come from `llmux.claude.*`, the key from
`ANTHROPIC_API_KEY`. Every error leaves as RFC 9457 problem JSON with a `code` field.

**Decisions**
- HTTP client: Spring `RestClient` on the JDK `HttpClient`, not the Anthropic Java SDK. No new
  dependency, but the wire format (`ClaudeApi`) and error mapping are ours to maintain.
- Added `spring-boot-starter-validation` for `@Valid` on the request and `@Validated` on the
  settings.
- Without a key the app still starts; chat requests return 503. Other providers will not need
  this key, so a missing one should not stop the whole gateway.
- Provider failures become one `ProviderException` with a `Kind`; `ApiExceptionHandler` is the
  only place that chooses HTTP statuses. Upstream 401/402/403/404 map to 500, not 401: they
  mean the gateway's key or model is wrong, not the caller's request.
- Defaults: model `claude-opus-5-6`, `max_tokens` 16000, effort `medium`, read timeout 10 min.
  Requests opt in to server-side refusal fallbacks (`fallbacks: "default"`, a beta header).
- No retries yet. A 429 or 529 from Claude goes straight back to the caller. Phase 6 (fallback)
  is the natural place for a retry policy.
- No `ChatProvider` interface yet: one implementation does not need one. Phase 6 adds it.

**Learned**
- `@ConfigurationProperties` on a record binds and validates settings at startup; the
  `${ANTHROPIC_API_KEY:}` placeholder in `application.properties` connects an arbitrary
  environment variable to a property name.
- Two ways to register a bean: `@RestController`/`@Component` (found by scanning) and a `@Bean`
  method in a `@Configuration` class (built by hand, used for `ClaudeClient`).
- `@RestControllerAdvice` handles exceptions for all controllers, like FastAPI's
  `@app.exception_handler`.
- `MockRestServiceServer` swaps the HTTP engine under a `RestClient`, so client tests need
  neither a network nor a Spring context. `@MockitoBean` replaces a bean in a slice test.
- The JDK client sends request bodies with chunked transfer encoding over HTTP/1.1.

## Phase 3: PostgreSQL with JPA and Flyway (started 2026-12-28)

### Step 1: projects table, end to end

**Done:** PostgreSQL connection settings, Flyway migration `V1__create_projects.sql`, the
`Project` entity and `ProjectRepository`, a `compose.yaml` for the development database, and
tests that run against a real PostgreSQL 18 through Testcontainers.

**Decisions**
- Flyway owns the schema. Hibernate runs with `ddl-auto=validate`: it never changes tables and
  refuses to start when an entity and the schema disagree.
- Testcontainers moved forward from Phase 7, so migrations are tested on the production engine.
  `testcontainers-junit-jupiter` was not needed: the container is a Spring bean.
- Development database on host port 5434, because 5432 and 5433 are taken on this machine.
  Its password lives only in the ignored `.env`, which both docker compose and Spring read.
- `projects.id` is a bigint identity column, not a UUID: the usage log will reference it on
  every request, and nothing outside the gateway needs to guess or merge ids.
- `spring.jpa.open-in-view=false`, so database work ends before the response is written.

**Learned**
- A migration is plain SQL named `V<number>__<description>.sql`; Flyway records each one in
  `flyway_schema_history` and never runs it twice. Never edit one that has been applied.
- A Spring Data repository is an interface. `findByName` has no body; the query comes from
  the method name.
- An entity is a class with a no-argument constructor, not a record.
- `@DataJpaTest` starts only the persistence layer and rolls each test back.
  `@ServiceConnection` hands the container's URL, user and password to Spring.
- Hibernate delays SQL until a flush, so a constraint violation only appears at
  `saveAndFlush`, not at `save`.

### Step 2: API keys, stored hashed

**Done:** Migration `V2__create_api_keys.sql`, the `ApiKey` entity with a `@ManyToOne` link to
its project, and `ApiKeyService`, which issues a key, finds an active key from the value a
caller presents, and revokes a key. No new dependency and no HTTP endpoint yet.

**Decisions**
- Hashed, not encrypted. The gateway only ever has to check a key a caller presents, never
  to read one back, so nothing reversible is stored and there is no decryption key to protect.
- SHA-256 without a salt, not bcrypt or Argon2. A key is 256 random bits, so guessing is
  hopeless at any hash speed, and an unsalted hash is the same every time, which lets a key be
  found with one lookup on a unique index. Slow salted hashes are for passwords people choose.
- Key format `llmux_` + 32 random bytes in URL-safe Base64. The fixed prefix makes a leaked key
  recognisable. The first 14 characters are stored as `key_prefix` to tell keys apart in a list.
- The key exists only in the `IssuedApiKey` returned by `issue`. A lost key cannot be
  recovered: revoke it and issue another. Revoking sets `revoked_at`; the row is kept.
- A project with keys cannot be deleted (plain foreign key, no cascade).
- No endpoint for issuing keys until Phase 4: without authentication, anyone who can reach
  the port could mint one.

**Learned**
- `@ManyToOne(fetch = LAZY)` leaves a placeholder that is filled on first use, and only while
  a transaction is open. With `open-in-view=false`, reading it later throws
  `LazyInitializationException`. `@EntityGraph` on the repository method loads it in the same
  query with a join.
- `@Transactional` on a service method opens a transaction around it. Inside one, a changed
  entity is written at commit without a `save` call (dirty checking).
- `@DataJpaTest` wraps each test in its own transaction, which hides both of those mistakes.
  `@Transactional(propagation = NOT_SUPPORTED)` on the test class turns that off; the tests
  then have to delete their own rows.
- Hibernate's `validate` checks tables, columns and types, not constraints: the foreign key
  and the unique index are enforced only by the migration.

### Step 3: usage log, written on each chat call

**Done:** Migration `V3__create_usage_log.sql`, the `UsageRecord` entity, and `UsageRecorder`,
which `ChatController` calls after every answered `/v1/chat` request. A row holds the project,
provider, the model that answered, input and output tokens, and the provider call's duration
in milliseconds. This completes Phase 3.

**Decisions**
- `project_id` is nullable until Phase 4, because an unauthenticated request has no project.
  The Phase 4 migration deletes the rows without a project and makes the column `NOT NULL`.
- Only answered calls are logged. A failed call throws before the recorder runs, and the
  current error type carries no token counts.
- Tokens only, no cost. Prices come with budgets in Phase 5.
- `duration_ms` is the time spent waiting for the provider, measured with `System.nanoTime()`
  around the client call, not the whole HTTP request.
- The recorder never throws. When the row cannot be saved, the caller still gets the reply
  (the tokens are already spent) and the numbers are written to the error log.
- The model stored is the one in the provider's response, which can differ from the
  configured model after a fallback.

**Learned**
- Every Spring Data repository method runs in its own transaction, so a single `save` needs
  no `@Transactional` on the service.
- The provider call happens outside any transaction. With `open-in-view=false` no database
  connection is held while waiting for the provider.
- `@SpringBootTest` with `@AutoConfigureMockMvc` runs requests through the whole application
  without opening a port. `@MockitoBean` there replaces one bean and leaves the rest real.
- A `@WebMvcTest` only creates the controller, so every bean the controller needs has to be
  supplied as a mock: adding `UsageRecorder` to the controller meant adding one to the test.

## Phase 4: API-key authentication with Spring Security (started 2026-12-28)

### Step 1: /v1/chat requires a valid key

**Done:** Spring Security added. `SecurityConfig` defines the one filter chain;
`ApiKeyAuthenticationFilter` reads `Authorization: Bearer <key>` and looks the key up by its
hash; `ChatController` receives the key through `@AuthenticationPrincipal` and passes its
project to the usage recorder. 401 and 403 answers are problem JSON like every other error.

**Decisions**
- The key travels as `Authorization: Bearer <key>`, the standard header for this.
- The filter only identifies the caller and never rejects. Rejecting is left to the rules, so
  there is one place that decides and one place that writes the 401.
- Closed by default: `/ping` is open, `/v1/**` needs a project key, everything else is denied.
- 401 means the caller is unknown (no key, unknown key, revoked key), always with the same
  message so keys cannot be probed. 403 means the caller is known and not allowed.
- Stateless: no session and no CSRF protection, because there are no cookies.
- The principal is the `ApiKey` entity with its project loaded (the `@EntityGraph` from
  Phase 3). The key the caller sent is not kept after the lookup.
- No `spring-security-test` dependency. Tests send real headers through the real filters.
- Spring Boot's default user with a generated password is switched off; nothing would use it.

**Learned**
- Spring Security is a chain of servlet filters that runs before the DispatcherServlet. A
  `SecurityFilterChain` bean defines it, and defining one replaces Boot's default login form.
- Authentication (who is calling) and authorization (what they may do) are separate filters.
  The result of the first is an `Authentication` in the `SecurityContext`, kept per request.
- Errors in the filter chain never reach `@RestControllerAdvice` on their own. The entry point
  (401) and the access-denied handler (403) pass them to MVC's `HandlerExceptionResolver`.
- A filter must not be a `@Component` if it belongs to the security chain: Boot would also
  register it with the web server and run it twice.
- A failed request is re-dispatched to `/error`, and the rules apply to that dispatch too.
  Without `dispatcherTypeMatchers(ERROR).permitAll()` a 500 came out as a 401. MockMvc has no
  such dispatch, so that needed a test over real HTTP (`webEnvironment = RANDOM_PORT`).
- In Boot 4 a `@WebMvcTest` slice does not include Spring Security's setup. `@EnableWebSecurity`
  on the config class plus `@Import(SecurityConfig.class)` in the test brings it in.

### Step 2: every usage row has a project and a key

**Done:** Migration `V4__require_project_and_key_in_usage_log.sql` deletes usage rows without
a project, makes `project_id` `NOT NULL`, and adds `api_key_id` as a `NOT NULL` foreign key to
`api_keys`. `UsageRecorder` now takes the `ApiKey` the caller authenticated with.

**Decisions**
- Both columns stay. `api_key_id` says which key made the call (useful when one key leaks);
  `project_id` is what budgets will sum over. The recorder reads the project from the key, so
  the two cannot disagree.
- A row that has a project but no key makes the migration stop instead of being deleted or
  guessed at: only rows without a project were agreed to be removable. None existed.
- No index on these columns yet. Phase 5 adds the one its queries need.

**Learned**
- On PostgreSQL, Flyway runs each migration in one transaction, and DDL is transactional
  there. A migration that fails halfway leaves no trace, not even its earlier `DELETE`.
- Never edit an applied migration: tightening `V3` is a new file, `V4`.
- Adding a `NOT NULL` column without a default only works on a table with no rows.
- A migration that changes existing data needs a test that starts with data. Flyway can be
  run by hand in a test (`Flyway.configure()...target("3")`) to stop at an older version,
  insert old-style rows, and then migrate the rest.

### Step 3: admin endpoints behind an admin token

**Done:** `POST /admin/projects`, `POST /admin/projects/{id}/keys`,
`GET /admin/projects/{id}/keys` and `DELETE /admin/keys/{id}`, all requiring the ADMIN role.
The role is given by the token in `LLMUX_ADMIN_TOKEN`. This completes Phase 4.

**Decisions**
- No token configured means the admin endpoints are closed: the rule for `/admin/**` is always
  there and `AdminToken` matches nothing, not even an empty value. A warning is logged at start.
- The token is compared in constant time: both sides are hashed with SHA-256 and the digests
  compared with `MessageDigest.isEqual`, so neither the content nor the length shows in timing.
- A token shorter than 32 characters stops the application from starting. The error message
  does not repeat the token.
- One filter (`BearerAuthenticationFilter`) and one chain for both kinds of caller. A project
  key on `/admin/**` is a 403, and so is the admin token on `/v1/chat`: both callers are known,
  neither is allowed there.
- The issued key is in the body of the issue response and nowhere else. Log lines carry the
  key's id and prefix. A key list item is `id`, `keyPrefix` and `status`; the id is needed to
  revoke.
- Revoking is `DELETE /admin/keys/{id}` and is idempotent. The row stays, marked revoked.
- A duplicate project name is a 409, decided by the database's unique constraint and not by a
  check before the insert, which two simultaneous requests could both pass.
- Not built: listing projects, renaming or deleting them.

**Learned**
- `@Value("${name:default}")` injects a single setting; `@ConfigurationProperties` is for groups.
- Roles are plain strings on the `Authentication`. `hasRole("ADMIN")` checks for `ROLE_ADMIN`.
- 401 or 403 falls out of the chain by itself: anonymous and denied is 401, authenticated and
  denied is 403.
- `OutputCaptureExtension` lets a test read everything the application logged, which is how
  "the key is never logged" became a test instead of a promise.
- `String.equals` returns at the first different character, so it must not be used on secrets.

## Phase 5: rate limits and monthly budgets (started 2026-12-28)

### Step 1: rate limit per project, in Redis

**Done:** `spring-boot-starter-data-redis`, a Redis service in `compose.yaml`, and a token-bucket
limit on `/v1/**`: `RateLimiter` runs a Lua script in Redis, and `RateLimitInterceptor` calls it
before the controller. Over the limit is a 429 with `Retry-After` and code `rate_limited`.

**Decisions**
- Token bucket: a burst of 10 requests, refilled at 30 per minute. Two numbers describe bursty
  callers, and there is no double allowance at a window boundary as with fixed windows.
- Per project, not per key: a second key or a key rotation must not double the allowance.
- The bucket lives in Redis as a hash (`tokens`, `updated_ms`) that expires once it would be
  full again. Time comes from the Redis server, so several gateway instances would agree.
- When Redis cannot be reached, requests are let through (`on-redis-failure=allow`) and one
  error is logged per minute. The monthly budget stays as the cap on spending. `deny` refuses
  chat requests with 503 instead.
- Redis timeouts are 250 ms, so a Redis that does not answer costs a request little.
- Enforced in a `HandlerInterceptor`, not in the security filter chain: it needs the
  authenticated project, and its exception goes through the normal error handling.
- Every authenticated request to `/v1/**` takes a token, including one that then fails
  validation. Requests without a valid key take none.
- The development Redis has no password and no volume: it holds only counters, and its port
  is published on this machine only.
- Limits are the same for every project for now. Per-project values come with budgets.

**Learned**
- Redis runs a Lua script atomically, which is what makes "read, refill, take" safe when
  requests arrive together. A test sends 100 at once and exactly 10 get through.
- `StringRedisTemplate` is auto-configured from `spring.data.redis.*` and connects on first
  use, so the application starts without Redis.
- A `HandlerInterceptor` runs inside Spring MVC, after the security filters and before the
  controller; a `WebMvcConfigurer` bean registers it for a path pattern.
- `@ServiceConnection(name = "redis")` on a `GenericContainer` wires a Testcontainers Redis.
- `@WebMvcTest` slices do not load `RateLimitConfig`, so they run without the limit; the
  limit is tested against the whole application.

### Step 2: monthly budgets in dollars, and per-project limits

**Done:** A price table in `application.properties`; the cost of each call stored on its usage
row (`V5`); a budget check before every chat call; nullable per-project settings on `projects`
(`V6`) for the budget and the two rate-limit values; `GET` and `PUT
/admin/projects/{id}/limits`; and a README with a "Known limitations" section. This completes
Phase 5.

**Decisions**
- Budgets are in US dollars, because input and output tokens and different models do not cost
  the same. Prices are per model, in dollars per million tokens, read from Anthropic's pricing
  page on 2026-12-28: Opus 5.6 and 5.5 at 4 and 20, Opus 5 and 4.8 at 5 and 25. The table holds
  the configured model and the models a refused request can fall back to.
- A model with no configured price is charged at the highest price in the table, with a
  warning, never at zero.
- Cost is stored on each usage row when it is written, as `numeric(16,8)`, so a later price
  change does not alter past spending. `V5` priced the rows that already existed at the same
  list prices.
- What a project has spent is the sum of its usage rows for the calendar month (UTC), read
  from PostgreSQL on every chat request. No running total is kept in Redis.
- Over budget is a 402 with code `budget_exceeded`, not a 429, so clients do not retry it.
- The rate limit is checked before the budget: the cheap Redis check first.
- Per-project settings are set with a `PUT` that replaces all three; a null or missing field
  means "use the default". A budget of 0 blocks every chat call.

**Known limitations (also in the README)**
- Usage can be under-counted. `UsageRecorder` never throws: when the usage row cannot be
  saved, the caller still gets the reply and the numbers go to the error log only. That call is
  missing from the budget. There is no retry queue; this was decided on 2026-12-28. The gap is
  limited to calls in flight when the database fails, because a new request needs the database
  to check its key.
- The budget is a soft cap: it is checked before the call, so a project can overshoot by the
  cost of its calls in flight.
- Costs are estimates from list prices. Only the attempt that produced the reply is counted,
  so an earlier attempt before a fallback is not. The provider's invoice is the truth.

**Learned**
- Money is `BigDecimal` in Java and `numeric` in PostgreSQL. `compareTo` compares values;
  `equals` also compares the number of decimal places, so 5.0 and 5.00 are not `equals`.
- `@ConfigurationProperties` binds a `Map`: `llmux.pricing.models.<key>.<field>=<value>`.
- `@Query` with JPQL is for queries a method name cannot express; `coalesce(sum(...), 0)`
  avoids a null for "no rows".
- An entity changed outside a transaction is not written by itself; `save` merges it.
- Interceptors run in the order given by `.order(...)`.

## Phase 6: second provider with fallback; streaming (started 2026-12-28)

### Step 1: the provider interface, with no behavior change

**Decisions**
- `ChatProvider` is the interface the controller depends on: `name()` and `chat(message)`.
  `ClaudeClient` implements it. Every failure leaves a provider as a `ProviderException`, so
  the error mapping stays in one place and does not know which provider failed.
- The provider name comes from the bean (`provider.name()`), not from a constant on the
  Claude class. The usage log stores it with each row.
- The interface is only as large as today's code needs. The text consumer for streaming and
  the `provider` field in the response would both change behavior, so they wait for their
  own steps.
- Nothing visible changes: same requests, same responses, same usage rows, same 157 tests.

**Learned**
- Spring injects by type. A constructor that asks for an interface gets the one bean that
  implements it; with two such beans the application does not start until one is chosen
  (`@Primary`, `@Qualifier`) or the constructor asks for a `List` of them.
- `@MockitoBean ClaudeClient` still satisfies the controller, because the mock is a
  `ClaudeClient` and therefore a `ChatProvider`. A mock answers null for every method that
  is not stubbed, including `name()`, so the tests stub it.

### Step 2: Ollama as the second provider, with fallback

**Decisions**
- `ProviderChain` holds the retry and fallback rules. A provider makes one attempt and
  reports what happened; it knows nothing about retries or about other providers. The
  controller asks the chain, and the chain is not a `ChatProvider` itself.
- The order is configuration: `llmux.providers=claude,ollama`. A name that no provider has
  stops the application at startup, with the known names in the message.
- The rule is "fall back when the provider is the problem, not when the request is":
  - rate limited, overloaded, unavailable: two retries (0.5 s, 1 s), then the next provider;
  - no key, or key or model rejected: the next provider at once, and an error in the log on
    every request, not once a minute;
  - rejected request, too large, refused, read timeout: the caller gets the error.
- A connection that takes too long to open now counts as "cannot connect" (unavailable),
  not as a timeout, for both providers. Nothing was sent, so it is safe to retry and to send
  elsewhere. For Claude this changes that one case from a 504 to a 502.
- When every provider fails, the caller gets the primary's error.
- The response has a `provider` field. `stopReason` is passed on in the provider's own
  words; it is not translated to one vocabulary.
- Ollama: `POST /api/chat` with `"stream": false`, model `qwen3.5:9b`, no key. A missing
  model is a 404 and is treated as misconfigured. The model's thinking is left at its
  default and is not part of the reply.
- Ollama calls cost $0 through `llmux.pricing.free-providers=ollama`. They are still logged
  with their tokens and still rate limited. Over budget stays a 402 for every chat call.
- The usage row's duration is what the caller waited: it includes failed attempts and the
  waits between them.
- The tests that are not about providers now mock the chain, not the Claude client: the
  chain reads each provider's name at startup, before a test can stub a mock.
- `src/test/resources/config/application.properties` points both providers at a closed
  port for every Spring test, so a test that forgets to replace them cannot reach the real
  Claude API or the Ollama on this machine.

**Known limitations (also in the README)**
- No circuit breaker. During an outage every request pays the retries before it falls back.
- A fallback answer comes from a much smaller model, with no error to say so. The
  `provider` field is the only sign.

**Observed once by hand, not measured** (2026-12-28, Ollama 0.40.19, `qwen3.5:9b`, the
prompt "Reply with the single word: ready")
- The reply was the one word, and the reasoning came in a separate `message.thinking` field.
- `eval_count` was 130 in one call and 182 in another for that one-word reply, so it
  includes the thinking tokens. The Ollama docs do not say either way.
- The calls took about 23 s (model not loaded) and about 20 s (loaded). Thinking makes the
  fallback slow; turning it off with `"think": false` is an open option.

**Learned**
- A constructor or `@Bean` parameter of type `List<SomeInterface>` receives every bean of
  that type. A `Map<String, SomeInterface>` would receive them by bean name.
- A `switch` over an enum with no `default` branch does not compile when a constant is
  added, which forces a decision about the new case.
- Environment variables bind to properties without a `${...}` placeholder:
  `LLMUX_OLLAMA_BASE_URL` sets `llmux.ollama.base-url` (relaxed binding).
- `@DynamicPropertySource` sets a property from a value that is only known at run time,
  such as the port of a test server.
- `Set.of(...)` and `Set.copyOf(...)` throw on `contains(null)`. A test found this.
- `HttpConnectTimeoutException` is a subclass of `HttpTimeoutException`, so the order of
  the `instanceof` checks decides which one a connect timeout is taken for.
- The editor's Java extension also compiles into `target/`. A Maven run that overlaps
  with it can pick up half-built classes ("Unresolved compilation problem"); running again
  fixes it.

### Step 2b: thinking off for Ollama, and one stopReason vocabulary

**Decisions** (2026-12-28; step 2 had left both open)
- `llmux.ollama.think`, default `false`, is sent as the `think` field of every Ollama
  request. It is sent even when false, because a model that can think does so unless told
  not to.
- `stopReason` is an enum, `StopReason`, with three values: `end_turn`, `max_tokens` and
  `other`. Each provider class translates its own words. The first two are the words the
  gateway has returned since Phase 2, so callers that check them need no change.
- A word with no translation becomes `other`, and the provider's word goes to the log as a
  warning. A missing stop reason is `other` too.
- Claude's `stop_sequence` maps to `end_turn` and `model_context_window_exceeded` to
  `max_tokens`. A refusal stays an error (422), not a stop reason.
- `think=true` with a model that cannot think is not caught at startup. Ollama answers 400
  to every request, and the caller sees it as a rejected request.

**Observed once by hand, not measured** (2026-12-28, Ollama 0.40.19)
- `qwen3.5:9b` with `"think": false`: the reply "ready", no `thinking` field, `eval_count` 2.
- `llama3.2`, which cannot think: `"think": false` is accepted; `"think": true` is a 400
  with `"llama3.2:latest" does not support thinking`.

**Learned**
- An enum with `@JsonValue` on a method is written to JSON as that method's result, not as
  the constant's name.
- `case null, default ->` lets a `switch` on a `String` handle null without a separate check.

### Step 3: streaming

**Decisions** (2026-12-28)
- A request with `"stream": true` is answered as server-sent events: `delta` for each piece
  of text, then one `done` (provider, model, stop reason, usage) or one `error`. Without the
  flag the reply is one JSON object, as before.
- The providers always read the upstream answer as a stream (Claude: server-sent events,
  Ollama: one JSON object per line), also for a caller that did not ask for one. There is
  one code path per provider, and the plain reply is the pieces joined.
- A provider is given a `ChatListener`, not the `Consumer<String>` from the proposal. It
  hears the text and also the model and token counts as they become known, because a
  stream that is cut short needs the counts seen so far for its usage row.
- Retries and fallback stop once text has reached the caller. A failure after that ends
  the stream with an `error` event and is not sent to another provider.
- An error before the stream starts is an ordinary HTTP error. After that the status is
  already 200, so the error is an event with the same body an HTTP error would have had.
- A stream that is cut short (the provider failed after text, or the caller hung up) gets
  a usage row with `interrupted = true` (migration V7) and the counts seen so far. For
  Claude that is the exact input count and an output count that is too low; for Ollama it
  is zero tokens. This is a second way usage can be under-counted, and it is in the README.
- When the model changes inside a Claude stream (a `fallback` block), the usage row and the
  `done` event name the model that took over.
- `stream` is a `Boolean`, not a `boolean`, in the request record. Jackson 3 rejects a
  missing value for a primitive, which made every request without the field a 400.
- The HTTP client's read timeout limits the whole answer (10 minutes for Claude, 5 for
  Ollama), not the wait for the first byte. When it fires in the middle of a body the
  error is a plain "closed", so the clients call it a timeout when the time since the
  request was sent has reached the limit. A timeout is still neither retried nor sent to
  another provider.
- When reading stops early, the client closes the response body itself before Spring
  closes the response (`TransportFailures.hangUp`). See the first point under "Learned".
- The bearer filter also saves who is calling on the request
  (`RequestAttributeSecurityContextRepository`), and the rate-limit and budget interceptors
  skip the async dispatch. See the second point under "Learned".

**Known limitations (also in the README)**
- Interrupted streams under-count usage, as above.
- A caller's hang-up is noticed only when the next piece of text is sent, and never for a
  request that is not streamed.

**Checked** (repeatable with `./mvnw test`; 298 tests)
- Over a real connection: the first `delta` reaches the caller while the fake provider
  still has pieces to send, and when the caller closes the socket the fake provider sees
  its own connection closed before it has sent the whole answer.
- Each of these, removed by hand, made a test fail, and was put back: `hangUp` in the
  Claude and the Ollama client, the async-dispatch check in each interceptor, and saving
  the caller on the request in the bearer filter.

**Learned**
- Closing a `RestClient` response reads the rest of the body first, so that the connection
  can be used again. For a stream nobody is listening to any more, that means reading, and
  paying for, the rest of the answer. A test with a slow fake provider found this: the
  caller had hung up, and the gateway was still reading when the test gave up 5 s later.
  Closing the body's `InputStream` directly closes the connection instead.
- An `SseEmitter` is a response that stays open: the controller returns it at once and
  another thread writes events into it. It is the counterpart of FastAPI's
  `StreamingResponse` over a generator, except that the writing is pushed from a thread of
  my choosing, not pulled by the server. Here that thread is a virtual thread per stream.
- When such a response ends, the web server sends the request through the filters and
  interceptors one more time (an "async dispatch"). A `OncePerRequestFilter` does not run
  on that pass, so the request arrived at the authorization rule as anonymous and was
  refused after the response had already been sent. The interceptors did run on that pass,
  and would have counted every stream as two requests.
- MockMvc gives a test the whole response when it is over. To see that text arrives early,
  or what a hang-up does, a test needs the real server on a port and a real socket.
- The only sign that a caller has gone is a write that fails. There is no event for it.
- `exchange()` on a `RestClient` hands over the response while its body is still arriving;
  `retrieve()` reads it to the end first.

## Phase 7: Docker Compose, CI, load test (started 2026-12-28)

### Step 1: an image of the gateway, and compose running all three

**Decisions**
- The `Dockerfile` has two stages: a JDK 21 image builds the jar with the Maven wrapper, and
  a JRE 21 image runs it as a user that is not root. Java 21 is what `pom.xml` builds for;
  my own machine runs the tests on Java 25.
- `pom.xml` is copied and its dependencies are downloaded before the sources are copied, so
  a code change does not download them again. The jar is unpacked into Spring Boot's
  layers, so a code change also replaces only a small layer of the final image.
- The tests do not run in the image build: they need Docker for PostgreSQL and Redis, and
  there is none inside a build.
- The gateway is a service in the existing `compose.yaml` under the profile `app`. Without
  the profile the file does what it did before.
- The secrets reach the container as environment variables when it starts. `.dockerignore`
  keeps `.env`, `CLAUDE.md` and `.claude/` out of the build altogether.
- The container runs with `llmux.providers=claude`. The host's Ollama listens on loopback
  only, and making it listen wider is a choice about the machine, not about this project.
  `LLMUX_PROVIDERS=claude,ollama` in `.env` is the switch.
- The health check calls `/ping`. It shows that the gateway answers, not that the database
  and Redis do. A fuller check would need the Actuator starter, which is not added.
- The container has a memory limit of 1 GB and the JVM may use 75% of it for its heap.

**Checked by hand** (2026-12-28, under another compose project name, with other ports and
throwaway secrets)
- All three containers became healthy, and Flyway applied the seven migrations.
- `/ping` answered 200 and a chat call without a key 401. A project and a key were created
  through the admin API. A chat call with that key reached the provider step and failed
  there with 502, because the Claude address was a closed port on purpose.
- The image has no `.env`, no `CLAUDE.md` and no Java sources, and the process runs as
  uid 10001.
- From inside the container, the host's Ollama port did not answer, and a test listener on
  all of the host's interfaces did.
- `docker stop` ended with "Graceful shutdown complete" in half a second.

**Learned**
- `localhost` in a container is that container. Other compose services are reached by
  their service names, on the port they listen on inside their own container
  (`postgres:5432`), not on the port published to the host (`5434`).
- Compose reads `.env` to fill in the `${...}` in `compose.yaml`. A variable reaches a
  container only when that service's `environment:` names it. In the container Spring then
  binds `LLMUX_PROVIDERS` to `llmux.providers` by itself (relaxed binding).
- `jarmode=tools ... extract --layers` names the unpacked jar after the jar it came from.
  My first image had `llmux-0.0.1-SNAPSHOT.jar` where the `ENTRYPOINT` expected
  `application.jar`; the fix was to give the jar a fixed name before unpacking it.
- The `ENTRYPOINT` in list form makes java process 1, so `docker stop` signals the JVM
  directly. Spring Boot then finishes the requests in flight before it exits.
- The JVM takes a quarter of the memory it can see for its heap by default. In a container
  with a limit, `-XX:MaxRAMPercentage` raises that share.
- A compose service with `profiles:` is skipped unless the profile is named, and
  `depends_on` with `condition: service_healthy` waits for a health check, not just for the
  container to start.

### Step 2: a GitHub Actions workflow

**Decisions**
- One workflow, `.github/workflows/ci.yml`, on every push to `main` and every pull request,
  with two jobs that run side by side.
- `test`: Temurin 21 and `./mvnw -B verify`. No `services:` block: the tests start
  PostgreSQL and Redis themselves through Testcontainers, and the runner has Docker.
- `image`: `docker compose --profile app up -d --build --wait` with throwaway values, then
  `/ping` must answer and a chat call without a key must get a 401. Nothing is pushed to
  a registry.
- No repository secrets. The workflow's token can only read the code, and the checkout
  keeps no credentials.
- The actions are pinned to a major version (`actions/checkout@v7`,
  `actions/setup-java@v6`), not to a commit.
- No load test and no timing numbers in CI: shared runners are too uneven for that.

**Checked before the first push** (2026-12-28; the workflow itself only runs on GitHub)
- A rehearsal of the `test` job: a fresh clone with no `.env`, in an `eclipse-temurin:21-jdk`
  container with the same Maven command. Three runs with 4 CPUs and one with 2. The
  first failed, see below; the other three passed with 298 tests.
- A rehearsal of the `image` job from the same clone, with the workflow's values: the
  three containers became healthy, `/ping` answered, the chat call got 401.

**Learned**
- "Works on my machine" had a concrete cause here: my `.env`. The application reads it
  from the working directory in tests too, so on my machine the admin token is set, and
  in a fresh clone it is not and startup logs a warning. One streaming test asserted "no
  warning in the output" over output that included the startup, and failed only in the
  clone. It now looks only at what is logged after the test begins.
- Captured output in a test (`OutputCaptureExtension`) can include the application's
  startup when that test class is the one that starts it.
- A runner is a clean machine each time. What makes that bearable is caching:
  `cache: maven` in `setup-java` keeps `~/.m2` between runs, keyed on `pom.xml`.
- `permissions:` at the top of a workflow narrows what its token may do. The default is
  wider than a build needs.
- `docker compose up --wait` returns only when every service is healthy, and fails when
  one is not, which makes it usable as a test step.

### Step 2b: the tests no longer read my `.env` or my shell's Claude key

**Decisions** (2026-12-28)
- The `.env` import in `application.properties` moved into a second document of the file
  that is active only while the profile `test` is not. The test configuration
  (`src/test/resources/config/application.properties`) turns that profile on.
- The test configuration sets `llmux.claude.api-key` to empty, which replaces the main
  file's `${ANTHROPIC_API_KEY:}`. The tests that need a key now set the property itself
  (`llmux.claude.api-key=key-from-test`), no longer the variable.
- `OutsideConfigurationTests` guards both, and also checks the two lines of the main file
  that no test starts the application with any more.
- Not closed: an exported variable that Spring maps onto a property by its name, such as
  `LLMUX_ADMIN_TOKEN` or `SERVER_PORT`. I first added `llmux.admin.token=` to the test
  configuration for that; a check with the variable exported showed it had no effect, so
  it is gone again. Nothing of that kind is exported on my machine today.
- The README has the CI status badge for `main`.

**Learned**
- A properties file can hold several documents separated by `#---`, and a document can be
  switched on or off by profile with `spring.config.activate.on-profile`.
- Spring Boot does not take `#---` for a separator when a comment line comes directly
  before or after it; blank lines in between do not help. My first version had a comment
  after it, which made the whole main file one document that tests did not load. Three
  new tests passed anyway. Printing the names of the loaded configuration sources is what
  showed it, and there is now a test for it.
- The order of who wins: properties on the test class, then environment variables, then
  properties files (a file in `config/` before the one next to it).
- "Relaxed binding" works on the names of real environment variables only:
  `LLMUX_ADMIN_TOKEN` in the environment sets `llmux.admin.token`, and no file can
  override it. `ANTHROPIC_API_KEY` maps to no property by name; it only gets in where a
  file says `${ANTHROPIC_API_KEY:}`, and that line a file can replace.

### Step 2c: Surefire keeps exported settings out of the test JVM

**Decisions** (2026-12-28; closes the point step 2b left open)
- I export `.env` into my shell (`set -a; source .env`), so the variables are real
  environment variables when `./mvnw test` runs. `pom.xml` now configures Surefire's
  `excludedEnvironmentVariables` with `ANTHROPIC_API_KEY`, `SERVER_PORT`, every `LLMUX_`
  name the repository mentions and the common `SPRING_` ones.
- Surefire compares exact names; it has no patterns. The pattern (`LLMUX_*`, `SPRING_*`,
  `SERVER_PORT`, `ANTHROPIC_API_KEY`) is kept by a test in `OutsideConfigurationTests`:
  it fails when such a variable still reaches the test JVM, names it, and says to add it
  to the list.
- That test only applies when Surefire started the JVM, which a system property set in
  the same configuration tells it. Tests started from the editor do not go through
  Surefire; for them the `.env` file and the Claude key are still kept out (step 2b), and
  other exported variables are not.

**Checked** (repeatable: export the variables, then `./mvnw test`)
- With throwaway values exported for `LLMUX_ADMIN_TOKEN`, `LLMUX_DB_PASSWORD`,
  `LLMUX_DB_URL`, `LLMUX_PROVIDERS`, `SERVER_PORT` and `SPRING_PROFILES_ACTIVE`: 303 tests
  pass, as with nothing exported.
- With two variables that are not on the list exported: the new test fails and names both.

**Learned**
- Surefire runs the tests in a JVM it starts itself ("forks"), and builds that JVM's
  environment. That is why it can leave variables out, and why nothing in the test code
  could: a running JVM cannot remove a variable from its own environment.
- Spring Boot's parent pom already manages Surefire and its version. A `<plugin>` block
  with only `<configuration>` adjusts it without adding anything.

### Step 3: a load test against a fake provider

**Decisions** (2026-12-29)
- Everything for it is in `loadtest/`, and one command runs it: `./loadtest/run.sh`.
  It is not part of CI and not part of the Maven build. No dependency was added to the
  project; the test uses Docker images (k6 2.4.0, PostgreSQL, Redis, Temurin) and `python3`.
- The fake provider is one Java file run by the JDK's source launcher, with only the
  JDK's own HTTP server. It answers `POST /v1/messages` with a fixed Claude event stream
  (12 input and 34 output tokens) after a delay the test sets, and counts requests and the
  most calls it held at once.
- A real provider is out of reach in four ways: the load test has its own compose file
  with a made-up key written into it; the Claude address is the fake's; the Docker network
  is `internal`, and `run.sh` stops when the gateway can reach the internet; and each
  scenario stops unless the first answer carries the fake's marker text.
- The gateway that is measured is the committed one. `run.sh` writes into
  `environment.txt` whether `src`, `pom.xml` and the `Dockerfile` are unchanged since
  the commit it names.
- Each run begins with an empty database and Redis and makes its projects and keys
  through the admin endpoints. The throughput projects get limits so high they never apply
  (the limiter and the budget check still run on every request); the limiter scenarios
  use the default limits.
- Each step: 30 s of load that is thrown away, then 60 s that are measured. Three runs;
  the report shows the median and the lowest and highest run. Counts that should be exact
  are shown for every run.
- CPU limits on every container, 2 CPUs for the gateway. Without them the result would
  mostly say how many cores the laptop has.
- `report.py` writes the tables from k6's files, into `summary.md` and between two marker
  lines in the README. The result files of the full runs are committed under
  `loadtest/results/`; logs and quick checks go to `loadtest/.out/`, which git ignores.
- Callers are "closed loop": each sends its next request when the last one is answered.
  That measures how much the gateway can do. It hides queueing delay, which only shows
  with requests arriving at a fixed rate; the steady limiter scenario does use a fixed rate.
- Streaming is left out: k6 waits for the whole answer, so it cannot time the first piece.
- I changed nothing in the gateway to get better numbers. What the test found is written
  down below and in the README; what to do about it is a later decision.

**Learned**
- The JDK's built-in HTTP server leaves Nagle's algorithm on. Each answer then waited
  about 40 ms for the client's delayed acknowledgement, and my first "straight to the fake
  provider" numbers were all 41 ms. `-Dsun.net.httpserver.nodelay=true` (set in the fake
  provider's code) removes it. A baseline that slow would have made the gateway look free.
- k6 hands the value `setup()` returns to the summary function. Mine held the issued API
  key, so the first summary file had a key in it. The result files now keep the metrics
  only. No file under `loadtest/results/` contains a key (checked with `grep llmux_`).
- k6 only reports a metric for one scenario when a threshold names it, so the scripts
  carry thresholds that can never fail, such as `max>=0`.
- A container's CPU limit works in 100 ms periods: with `cpus: 2` it may use 200 ms of
  CPU time in each, and when that is used up it is stopped until the next period. A
  request caught by such a stop waits out the rest of the period. `cpu.stat` in the
  container's cgroup counts the periods and how many ended in a stop. In short trial
  runs it was the gateway that got stopped (the JVM was still compiling); in the
  measured minutes it was the database, in every period from 4 callers up.
- Short runs gave a different picture from long ones. In 10-second trials the gateway
  looked like the limit, at its 2 CPUs. After 30 seconds of warm-up it used about a
  third of that, and the database was the limit. The 30 seconds that are thrown away
  matter.
- Tomcat serves each request on one of 200 threads by default, and a thread stays with
  its request while the provider is working. That is the limit on calls in flight.

**Measured** (repeatable: `./loadtest/run.sh`; the numbers are in the README and in
`loadtest/results/2026-12-29-c3b891e/`)
- Three runs, 66 result files, no failed request in any step. The three runs agree
  closely.
- The rate limiter's counts are the expected ones in every run.
- The database is the limit on throughput from 4 callers up, and each measured minute is
  slower in its second half than in its first.
- With a provider that takes 2 seconds and 300 callers, the provider held 200 calls at
  most.

**Seen once by hand, not part of the repeatable run**
- The budget check's statement (the sum of a project's cost for the month), timed with
  `EXPLAIN ANALYZE` on the load test's database: about 1 ms for a project with about
  3,500 rows and 10 to 12 ms for one with about 33,000. An earlier look gave about 3 ms
  at 13,000 rows and a little over 4 ms at 31,000.
- A new project's latency with one caller was 2.9 ms (p50) before and 3.2 ms after another
  project had been given 33,000 rows. So it is the project's own rows that count.
- The gateway reuses its connections to the provider: the fake provider accepted 36
  connections for about 8,100 requests.
- I did not time the other statements of a request (the key lookup and the insert), so
  "the budget check is the cause" is the likely reading, not a proven one.

**Open, for a later decision**
- A running total per project and month (in Redis, or a small table) in place of the sum.
- Virtual threads for request handling, to lift the 200 calls in flight.

## Phase 8: what the load test found (started 2026-12-29)

### Step 1: a running total per project and month, kept next to the usage log

**The cause, confirmed first** (two hand runs with `pg_stat_statements` on a throwaway
copy of the load-test stack, 16 callers; not part of the repeatable run)
- The budget check's sum was 95 % of the database's time in the first half of the
  measured minute and 98 % in the second, at 4.4 ms and 16.8 ms a call. The usage insert
  took about 0.2 ms and the key lookup under 0.1 ms.
- The index on `usage_log (project_id, created_at)` has been there since V5. It finds
  the rows; the sum still reads every one of them.
- A covering index (`INCLUDE (cost_usd)`) changed nothing: 307 requests a second against
  331, the sum still 97 to 99 % of the time, and the planner did not use an index-only
  scan even after `VACUUM`. So an index alone is not the fix.

**Decisions**
- Migration V8 adds `project_monthly_spend (project_id, month, cost_usd)`, one row per
  project and UTC month, with the primary key on the first two. `month` is the first day
  of the month and a CHECK constraint keeps it so.
- `cost_usd` is `numeric(16, 8)`, the same as in `usage_log`. I had proposed
  `numeric(20, 8)`; the same type is what was asked for and it cannot round. It holds up
  to $99,999,999.99999999 a month, which is also the largest budget the admin endpoint
  accepts.
- The same migration fills the table from the usage rows that exist, grouped by project
  and by `date_trunc('month', created_at AT TIME ZONE 'UTC')`.
- The write: a new bean, `UsageWriter`, with one `@Transactional` method. It inserts the
  usage row first (`saveAndFlush`) and adds to the total last, so the total's row lock is
  held only from that statement to the commit.
- The addition is one SQL statement, `INSERT ... ON CONFLICT DO UPDATE SET cost_usd =
  cost_usd + EXCLUDED.cost_usd`, not "load, add in Java, save". It also covers the first
  call of a month.
- `UsageRecorder` keeps its promise never to throw. It now catches a failure of the
  whole transaction, and the "Usage not saved" line is as before.
- A `Clock` bean (`TimeConfig`). `UsageRecorder` and `BudgetService` ask it for the time.
- A usage row's time is cut to microseconds before it is used, because that is what
  PostgreSQL stores.
- The budget check still reads the sum in this step. Switching it is step 2.

**Checked** (repeatable: `./mvnw test`; 316 tests)
- One rule, in `UsageTotals`: for every project and UTC month the total equals the sum
  of the usage rows, compared in both directions. The 11 test classes that empty the
  tables after each test now check the rule first, so every test that writes usage
  through any path checks it.
- `MonthlySpendTests`: first call and later calls; two projects; the last nanosecond of
  December and the first instant of January; a call that cost nothing; 400 calls from 16
  threads; a total that cannot be updated leaves no usage row; a usage row that cannot be
  saved leaves no total; the usage INSERT has already run while the call waits for the
  total's lock.
- `MonthlySpendMigrationTests`: rows just before and just after two month boundaries in
  UTC, one written with a `+01:00` offset, one of the smallest amount and one of zero,
  over three projects, migrated from V7 with Flyway's session set to Auckland time; the
  five expected totals and no others; an empty usage log; and the type of `cost_usd` is
  the same in both tables.
- Each of these changes made a test fail, and was then undone: no `@Transactional`; the
  total before the usage row; read, add in Java and write back; no cut to microseconds;
  the backfill without `AT TIME ZONE 'UTC'`.

**Learned**
- `@Transactional` is done by a proxy around the bean. A call from another bean goes
  through the proxy; a method calling another method of its own class does not, and gets
  no transaction. Hence the separate `UsageWriter`.
- JPA has no "add to this column". `@Modifying` with `nativeQuery = true` runs plain SQL
  from a Spring Data repository, inside the same transaction as the JPA calls around it.
- A key of two columns needs a class of its own in JPA (`@EmbeddedId`); a record works.
- The PostgreSQL driver rounds a Java time to microseconds, it does not cut. Without my
  own cut, a call at the last nanosecond of December was stored as the first instant of
  January while its cost went to December's total. The test for it failed exactly so.
- `@DataJpaTest` wraps each test in a transaction and rolls it back, which hides commits
  and rollbacks of the code under test. `@Transactional(propagation = NOT_SUPPORTED)` on
  the test class switches that off.
- A PostgreSQL sequence does not roll back. That is how a test can see that an INSERT
  has run in a transaction that is still open.
- `TRUNCATE` refuses a table that another table references unless that table is named
  in the same statement, so the new table had to join every test's clean-up.

### Step 2: the budget check reads the total

**Decisions**
- `BudgetService.spentThisMonth` reads the project's row of `project_monthly_spend` for
  the current UTC month by its primary key (`findById` with a `MonthlySpendId`). No row
  means the project has not made a call this month, and the answer is 0.
- The budget check and the admin endpoint's `spentThisMonthUsd` both go through that one
  method, so both changed together.
- `UsageRecordRepository.sumCostSince` is removed. Nothing in the application adds up
  usage rows any more.
- The index `usage_log (project_id, created_at)` from V5 stays. The application no
  longer needs it, but looking through one project's usage by hand does.
- README: the limitation "the budget check gets slower through the month" is gone. In
  its place is a note that the load test numbers are from before this change, until the
  rerun in step 3, and a new limitation: nothing recomputes the total if usage rows are
  changed by hand.

**Checked** (repeatable: `./mvnw test`; 323 tests)
- `BudgetServiceTests`, with a fixed `Clock` and totals written without usage rows: no
  row is 0; the last nanosecond of November, both ends of December and the first instant
  of January each read their own month; another project's total does not count; a usage
  row without a total counts for nothing; a cost added after a read is seen by the next
  read; 4.99999999 of a 5.00 budget passes and 5.00000000 is refused.
- The budget and admin tests from earlier phases pass unchanged.
- Each of these changes made a test fail, and was then undone: last month's row instead
  of this month's; the machine's clock instead of the `Clock` bean; refusing only above
  the budget instead of at it.

**Learned**
- `findById` works with a key of two columns: the argument is the key class.
- A `@Modifying` query from a repository interface does not start a transaction of its
  own. Called outside one it fails with "No active transaction for update or delete
  query". In the application `UsageWriter` supplies the transaction; my first version of
  the new test called it without one.
- With `spring.jpa.open-in-view=false` and no transaction around the budget check, each
  `findById` goes to the database. Inside one transaction a second `findById` of the same
  key would return the object loaded the first time, without asking the database, even
  if an SQL statement had changed the row in between.

### Step 3: the same load test again, before and after

**Decisions**
- `./loadtest/run.sh` was rerun unchanged at commit `9fb5545`; the results are in
  `loadtest/results/2026-12-30-9fb5545/`. The harness files are the ones of the first
  run, and between the two commits only the running total changed in the gateway.
- `report.py` takes `--before <folder>` and then also writes `comparison.md`: requests
  per second, p50 and p99 through the gateway; the CPUs the gateway and the database
  used; the second half of the measured minute against the first; and the rows that do
  not pass through the gateway, as a control. It also compares the two
  `environment.txt` files and says so if the machine, kernel, Docker, Java, limits or
  images differ.
- In the README the comparison has its own marker lines. A later plain `run.sh` rewrites
  the results table and leaves the comparison, which names its two folders, alone.
- `run.sh` is unchanged.
- Known limitations: "the load test numbers are older than the budget check" is gone.
  New: the calls of one project are written one at a time. It has no numbers in the
  README, because the load test does not measure it (see below).

**Measured** (repeatable: `./loadtest/run.sh`; 3 runs each, median)
- Requests per second through the gateway at 1 / 4 / 16 / 64 callers: 202 / 345 / 312 /
  285 before, 283 / 1,016 / 887 / 850 after.
- p50 at 16 callers: 80.33 ms before, 8.28 ms after.
- The second half of the measured minute at 16 callers took 5.7 times as long as the
  first before, 1.0 times after.
- What stops throughput moved. Before: database at 2.00 of 2 CPUs, gateway at about
  0.65. After, from 4 callers up: gateway at 2.00 of 2 CPUs and paused in every period,
  database at 0.80 to 1.03.
- The control rows (straight to the fake provider) are 10 to 15 % lower in the second
  run, so the machine was somewhat slower then. The gain is not flattered by it.
- Calls in flight and the rate limiter came out as before: 200 calls at most, 102
  requests a second; 10 of 50 answered in the burst; no failed request.

**Does the one total row limit throughput at 64 callers on one project?** Measured by
hand, once, on a throwaway copy of the load test's stack with `pg_stat_statements`
switched on. Not repeatable with `run.sh`, so not in the README.
- Method: 64 callers, 30 s warm-up and 60 s measured, as in the load test. In turn: all
  64 callers on one project, then 64 projects with one caller each, so that no two
  callers share a total row. Two discarded steps first, to warm the JVM up. Database
  sessions waiting for a lock were counted five times a second.
- With the load test's 2 gateway CPUs, three pairs: one project 829, 845, 841 requests a
  second; 64 projects 889, 868, 880. One project is 3 to 7 % lower in every pair. The
  gateway is at its 2 CPUs in both. The database uses 1.01 to 1.05 CPUs with one project
  and 0.79 to 0.82 with 64.
- The lock is busy all the same. With one project, 5 to 6 of the gateway's 10 database
  connections were waiting for it on average, and the statement that adds to the total
  took 6.8 to 7.0 ms on average. With 64 projects nothing waited and it took 0.05 ms.
- With 6 gateway CPUs, two pairs: one project 1,255 and 1,212 requests a second; 64
  projects 1,546 and 1,503, so about 19 % lower. The gateway is then not at its limit
  (3.5 to 3.7 and 4.6 to 4.8 CPUs) and the database is at its 2 CPUs in both.
- So: at the load test's settings the lock is not what stops throughput; the gateway's
  CPUs are. It costs a few percent there, and about a fifth once the gateway has CPUs to
  spare, where the database's 2 CPUs are the limit and one project gets less out of them.

**Learned**
- A lock can be waited for constantly without being the bottleneck. The requests that
  wait for the total row would otherwise wait for a gateway CPU.
- The row lock is held from the statement that takes it until the commit, and the
  commit is a round trip from the gateway. That is why a statement of 0.05 ms can hold up
  others for milliseconds.
- My first try at the lock measurement was useless because the gateway was cold: 345
  requests a second in the first step, 656 in the second, about 830 from the third on.
  With 2 CPUs, 30 seconds of warm-up are not enough from a cold start. In `run.sh` the
  64-caller step is warm because the steps before it did the warming. The 1-caller step
  is the gateway's first, and there the second half of the minute is faster than the
  first (3.64 ms and 2.95 ms), so that row still contains some warming up.
- Removing one bottleneck shows the next one. The numbers after a fix describe a
  different limit than the numbers before it.

## Phase 9: virtual threads (started 2026-12-30)

### Before the change: what I looked at

**Found**
- The 200 limit only ever applied to calls that are not streamed. A streamed call has had
  a virtual thread of its own since Phase 6 and gives its request thread back at once.
- `spring.threads.virtual.enabled` reaches four things in Spring Boot 4.2.1: Tomcat's
  request threads, the application task executor, the task scheduler and the Redis
  connection factory's executor. Not the database pool, not the provider clients.
- The container runs Java 21. There a virtual thread that blocks inside `synchronized`
  stays on its carrier thread ("pinned"), and the gateway has 2 carriers, one per CPU.
  My machine runs the tests on Java 25, where that is no longer so. CI uses 21.
- Our own code has no `synchronized`, no locks, no thread-locals of its own and one
  executor (`ChatStreamer`). In the libraries on the request path I found no lock around
  blocking I/O: none in Hikari's borrow path, in `ResponseBodyEmitter` or in the Redis
  connection factory; in the PostgreSQL driver only around its sets of type IDs; a few
  short ones in the JDK's HTTP client and in Tomcat.
- The JDK 21 HTTP client has an error "too many concurrent streams" for an HTTP/2
  connection that is at the server's limit (`Http2Connection.reserveStream0`). Read in
  the class file, not tested.

**Measured by hand, once**, on a throwaway copy of the load test's stack, with the switch
set through an environment variable and `-Djdk.tracePinnedThreads=short`. Not repeatable
with `run.sh` as it is; step 2 adds a 2,000-caller step that is.
- Provider taking 2 seconds, 300 / 1,000 / 2,000 callers: 300 / 1,000 / 2,000 calls at
  the provider at once; 149 / 473 / 697 requests a second, where the provider alone would
  do 150 / 500 / 1,000; p50 2,008 / 2,070 / 2,865 ms; no failed request.
- The gateway's memory in the middle of those steps: 563 / 868 / 1,017 MiB of its 1 GB.
  Part of that is heap the JVM took and keeps.
- No pinned-thread trace in those steps, in 50 streams at once, or in two 64-caller
  throughput steps (891 and 889 requests a second; the committed run has 850).
- Kernel threads grew from 60 to 205 with the callers. A thread dump shows 2 carrier
  threads and the rest in the JDK HTTP client's own worker pool.
- Not exercised: Redis down, provider errors and retries, a full database pool, TLS and
  HTTP/2 to a real provider.

**Decisions** (approved before the change)
- The setting, then a full rerun of the load test with an added 2,000-caller step.
- The Claude client's HTTP version stays as it is. The untested HTTP/2 limit is a known
  limitation.
- No cap on calls in flight in this phase. Memory is the bound; a configurable cap is
  the next phase.

### Step 1: the setting, and a test that needs it

**Decisions**
- `spring.threads.virtual.enabled=true` in `application.properties`, so it also holds
  in every test.
- `ChatStreamer` keeps its own virtual-thread executor.
- README: the limitation "at most 200 calls in flight" is replaced by three: the load
  test's in-flight numbers predate the switch (until step 2), nothing caps the calls in
  flight, and the HTTP/2 limit is untested.

**Checked** (repeatable: `./mvnw test`; 324 tests)
- `ChatCallsInFlightTests`: the real web server, 250 calls that are not streamed, and a
  fake provider that takes every call and answers none until told to. All 250 are at
  the provider at the same moment, then all get their answer and 250 usage rows exist.
- The fake server got a way to hold its answers back (`holdAnswers`, `releaseAnswers`),
  so the test does not depend on how fast the calls arrive.
- With `-Dspring.threads.virtual.enabled=false` the test fails with "expected: 250 but
  was: 200".
- The new test and `ChatStreamOverHttpTests` also pass on Java 21.0.13, the version of
  the container and of CI.

**Learned**
- A virtual thread is still a thread to the code: thread-locals, `Thread.sleep` and
  blocking calls work as before. What changes is what a blocked one costs.
- A thread pool is also a limit. Taking the pool away takes the limit away, and whatever
  it protected (here: memory) needs a limit of its own.
- Closing a JDK `HttpClient` waits for its calls. A test that holds calls open has to
  let them go in a `finally`, or a failure turns into a timeout.

### Step 2: the load test again, with a 2,000-caller step

**Decisions**
- `run.sh` got one more step at the end of every run: calls in flight with 2,000
  callers, straight to the fake provider and through the gateway. At the end, so that
  the steps before it run as they did in earlier results.
- `run.sh` also records the gateway's memory as the kernel counts it for the container
  (`memory.current`, the limit, and the count of kills for going over it), next to the
  CPU readings.
- `report.py`: the in-flight table has a row per caller count and shows the gateway's
  CPUs, paused share and memory. A comparison has an in-flight table too.
- A comparison (`--before`) now writes only the comparison. Before, it also rewrote the
  folder's summary and the README's results table, which would have put an old run's
  numbers under "Results" when an old comparison was made again.
- The README's comparison markers name their two folders, so it holds both
  comparisons: the running total and virtual threads. The first one was made again with
  the new script and gained the in-flight table (200 before and after).
- The summaries of the two older result folders are left as the script of their day
  wrote them.

**Measured** (repeatable: `./loadtest/run.sh`; 3 runs, median; commit `92a3e6d`)
- 300 callers, provider taking 2 seconds: 300 calls at the provider at once in every run
  (before: 200); 150 requests a second (before: 102); p50 2,017 ms (before: 2,413).
- 2,000 callers: 2,000 at once in every run; 816 requests a second where the provider
  alone does 1,000; p50 2,446 ms; gateway at 1.62 CPUs and paused in 52 % of periods;
  memory 1,021 of 1,024 MiB; not killed; no failed request.
- Throughput with a provider that answers at once: 411 / 1,261 / 1,135 / 1,136 requests
  a second at 1 / 4 / 16 / 64 callers, against 283 / 1,016 / 887 / 850 before. The
  control rows rose from 5,765 / 17,669 / 24,626 / 22,704 to 7,141 / 22,842 / 33,629 /
  32,122. Both rose by a quarter to a half, so I cannot credit virtual threads with it.
- The rate limiter's counts are the expected ones. Its time to answer a refused request
  went from 2.13 to 2.76 ms at p50, although the machine was faster. I do not know why.
- Straight to the fake provider at 2,000 callers, 0, 2 and 11 of 60,000 measured
  requests failed, with "EOF" in k6's log. My guess, not checked: the JDK's built-in
  server, which the fake provider is, closes kept-alive connections once more than 200
  are idle, and k6 now and then sends on one of them. Nothing failed through the gateway.

**Learned**
- A control row earns its place. Without the rows that skip the gateway I would have
  written that virtual threads made the gateway a third faster.
- The same machine is not the same on two occasions. The control was 10 to 15 % slower
  in the last run than in the first and is a quarter to a half faster in this one.
- With every caller waiting 2 seconds and then sending again, the load arrives in waves.
  A container can be paused in half of all periods while using only 1.6 of its 2 CPUs on
  average.
- `memory.current` of a JVM's container says how close the container is to its limit,
  not how much the application needs: the heap grows to its maximum and stays there.

## Phase 10: a cap on calls in flight (started 2026-12-30)

### Before the change: what the gateway's memory is made of

**Measured by hand, once per level**, on a throwaway copy of the load test's stack, same
limits (2 CPUs, 1 GB), provider taking 2 seconds. The JVM was started with native memory
tracking and a garbage-collection log, and read with `jcmd` from a JDK mounted into the
container. Not repeatable with `run.sh` as it is; the load-test step of this phase makes
swap and the limit part of every run.

| Calls in flight | Live heap, MiB | Container memory, MiB | Swapped out, MiB | Stopped for collection | Requests/s, of what the provider can answer |
|---|---|---|---|---|---|
| idle | about 50 | 430 | 0 | | |
| 300 | 95 | 577 | not read | 2 % | 150 of 150 |
| 1,000 | 211 | 873 to 888 | 0 | 8 % | 485 of 500 |
| 2,000 | 347 | 1,019 to 1,022 | 68 to 96 | 17 % | 848 of 1,000 |
| 4,000 | 549 | 988 to 1,011 | 143 to 149, peak 229 | 44 % | 577 of 2,000 |

- "Live heap" is what a full collection leaves, the median of those in the step. It
  rises by about 0.15 MiB for each call in flight, from 300 calls to 4,000.
- "Stopped for collection" is the sum of the collector's pauses over 40 seconds in the
  middle of the step.
- At 1,000 calls the container never reached its limit (the kernel's count of that is
  0). During the 2,000-caller step it reached it 514 times, during the 4,000-caller step
  about 5,200 times more.
- At 4,000 callers the provider saw 3,880 calls at once, p50 was 7.3 seconds, and full
  collections ran back to back, about half a second each. Nothing was killed and no
  request failed.
- The test's calls are as small as calls get: the message is "Hello" and the answer is
  short.

**Found**
- The gateway was swapping at 2,000 callers. Docker gives a container with a memory
  limit the same amount again as swap unless told otherwise, and my machine has swap.
  The committed run (`92a3e6d`) recorded memory and kills, not swap, so "at the limit
  and not killed" left out why.
- Why the container reaches its limit at all: the heap may grow to 768 MiB (the
  Dockerfile's 75 % of 1 GB), and the JVM had 262 to 292 MiB outside the heap
  (metaspace 101, compiled code 60, symbols 42, thread stacks 5 to 40, and smaller
  parts), plus 5 to 34 MiB the kernel counts for the container. A full heap and the rest
  do not fit in 1,024 MiB.
- With 2 CPUs and 1 GB the JVM picks the serial collector by itself. A full collection
  stops every thread: about 0.1 seconds with 95 MiB live, 0.4 with 350.
- `ChatRequest.message` has no size limit, so what one call holds is not bounded.
- The key check is a database query for every request, a refused one included.

**Decisions** (approved before the change)
- The cap is a semaphore in the gateway's own memory. A full gateway refuses at once
  with 503, `Retry-After: 1` and the code `at_capacity`; nothing queues.
- It sits after the key check and before the rate limit and the budget, so a refusal
  costs one key lookup and does not spend the caller's rate-limit token.
- A streamed call takes its slot over from the request and gives it back when the
  stream ends, on the stream's own thread.
- Default 500: half of 1,000, the highest level measured that stayed under the limit
  without swap, because real calls are larger than the test's. Not yet measured at 500.
- The load test forbids swap for the gateway and records it, then a full rerun.
- The heap's share goes from 75 % to 60 % in a step of its own, before the rerun.
- A size limit on messages is not part of this phase; it becomes a known limitation.

### Step 1: the README corrected

**Decisions**
- Two passages said that the gateway's memory stood at the limit at 2,000 callers and
  that it was not killed. Both now say that the container may swap, that the run did
  not record it, and that a check by hand showed it swapping.
- No figure for swap in the README: the hand measurement is not a run that can be
  repeated from the repository. The figures are in the table above.
- The tables and the line under them that `report.py` writes are unchanged.

**Learned**
- "Not killed" is only evidence of staying within a memory limit when the container
  cannot swap. Read `memory.swap.current` and the `max` count in `memory.events` next
  to `memory.current`.
- The last entry's lesson needs a correction: the heap does not always grow to its
  maximum. It grows to roughly two and a half times what is live (here: 239 MiB of heap
  at 300 calls, 530 at 1,000) and reaches the maximum only when that much is needed.
- A measurement that ends in a reassuring word deserves one more question: what would
  have happened otherwise, and was that possible here?

### Step 2: the cap

**Decisions**
- `llmux.calls-in-flight.max`, default 500. A value of 0 or less stops the application
  at startup: a cap of 0 would refuse every call, quietly.
- `CallsInFlight` wraps a `java.util.concurrent.Semaphore`. `tryEnter()` never waits.
- An interceptor on `/v1/**`, ordered one before the rate limit, takes the slot in
  `preHandle` and gives it back in `afterCompletion`.
- A slot has one holder. A stream takes it over (`takeOver`), after which the end of
  the request no longer gives it back, and returns it in a `finally` around its whole
  run. If the stream's work cannot be started, `ChatStreamer.start` gives it back.
- Giving a slot back twice does nothing the second time. Otherwise two paths that both
  return it would free two places and the cap would grow.
- The controller gets the slot with `@RequestAttribute` and passes it to the streamer.
  A call that is not streamed does nothing with it.
- 503 with `Retry-After: 1` and the code `at_capacity`. The second is fixed, not worked
  out: the gateway does not know when a call will end.
- Refusals are logged as a count, at most every 10 seconds, by the next refusal that
  comes. The last ones of a burst are therefore counted and not logged.
- README: the 503 for callers, with the advice to add a random delay to the retry; and
  three limitations in place of "nothing caps the calls in flight": the load test's
  numbers predate the cap, the cap is one number for all projects, and a message has no
  size limit.

**Checked** (repeatable: `./mvnw test`; 356 tests, 32 of them new)
- The counter alone: the call after the last slot is refused; a slot comes back and can
  be taken again; giving back twice frees one place; 64 threads taking and giving back
  never hold more than the cap.
- The interceptor alone, called as Spring calls it, including the second pass of a
  streamed answer while the gateway is full.
- Over HTTP with a cap of 3 and a fake provider that holds its answers: the fourth call
  gets the 503 and never reaches the provider; three open streams fill the cap, and so
  do two streams and a plain call.
- The slot comes back after every ending, each tried four times with three slots: a
  provider failure, a stream no provider could start, a stream the provider cuts short,
  a caller that hangs up in the middle of a stream, and a request refused with 400, 429
  or 402.
- The order: no key gives 401 when full; a refused call does not use up its project's
  one request; a project without budget gets 503 while full and 402 afterwards; `/ping`
  and an admin endpoint answer when full.
- The streamer alone: a running stream keeps its slot when the request ends; a stream
  that never starts gives it back.
- The existing test with 250 calls in flight passes unchanged, below the cap.
- The new tests also pass on Java 21.0.13, the version of the container and of CI.
- Ten bugs put in on purpose, one at a time, each failed a test: a stream that keeps
  its slot, a stream that never starts and keeps it, a stream that does not take it
  over, a request whose end gives nothing back, the second pass of a stream counted as
  a new call, one slot too many (tried against the unit tests and against the HTTP
  tests), the cap placed after the rate limit, a second giving
  back that frees a second place, a 503 without `Retry-After`, and the end of a request
  giving back a slot that a stream holds.

**Learned**
- `afterCompletion` is the interceptor's `finally`: Spring calls it for every request
  whose `preHandle` returned true, also when a later interceptor or the controller
  threw. It is not called when the controller returns an open response; it comes later,
  on the request's second pass.
- An annotation's value must be a constant the compiler can work out.
  `SomeClass.class.getName() + ".slot"` is not one; a string literal is.
- A resource that two code paths can return needs one owner at a time, or a return
  that is safe to repeat. Here it has both.
- A test for "it does not leak" is to do the thing more often than there are places.

### Step 3: a smaller heap, and the limits as variables

**Decisions**
- `-XX:MaxRAMPercentage` goes from 75 to 60 in the Dockerfile. With 1 GB the largest
  heap is then 616 MiB where it was 768. With the 262 to 292 MiB the JVM had outside the
  heap, a full heap now fits in the container; before, it did not.
- Four settings can be set with a variable: `LLMUX_RATE_LIMIT_BURST`,
  `LLMUX_RATE_LIMIT_REQUESTS_PER_MINUTE`, `LLMUX_RATE_LIMIT_ON_REDIS_FAILURE` and
  `LLMUX_CALLS_IN_FLIGHT_MAX`.
- `compose.yaml` names them without a value. Compose then passes one on when `.env` or
  the shell sets it and leaves it out of the container otherwise, so the defaults are
  written in one place, `application.properties`.
- `application.properties` refers to each variable with a placeholder, as it already
  did for the database settings. Without that, a line in `.env` would do nothing for a
  gateway started with `./mvnw spring-boot:run`.
- A variable that is set but empty stops the gateway at startup. I left that as it is:
  the other choice was to repeat the defaults in `compose.yaml`.
- Surefire keeps the three new names out of the test JVM, like the others.

**Checked**
- `./mvnw test`: 359 tests. `SettingsFromVariablesTests` loads the real configuration
  files and reads the four settings three ways: no variable (the defaults), the names as
  lines of a properties file (what `.env` is to Spring), and the names as environment
  variables (what a container gets). With one placeholder taken out, the second fails.
- By hand, the image as the Dockerfile builds it now, on a throwaway copy of the load
  test's stack with three of the variables set for the container:
  - the largest heap of a JVM in the container is 616 MiB of the 1,024;
  - with a burst of 2, four calls of a new project get 200, 200, 429, 429;
  - with a cap of 7, 20 callers and a provider taking 1 second, the provider never had
    more than 7 calls at once.
- By hand, the real `compose.yaml` with a made-up `.env` that sets two of the four: the
  container gets those two, and the other two are not set in it.
- Not measured here: what the smaller heap does to memory and throughput under load.
  That is the rerun in the next step.

**Learned**
- Spring turns `LLMUX_RATE_LIMIT_BURST` into `llmux.rate-limit.burst` only for real
  environment variables. The same name in a properties file is just a property nobody
  asks for. The `.env` file is read as a properties file, so a variable works from there
  only if something refers to it by name.
- A container sees only the variables its compose file names. A name with no value is
  "pass it on if it is set", and an unset one does not reach the container at all.
- `MaxRAMPercentage` is a share of the container's limit, not of what is free in it.
  What the JVM needs outside the heap has to fit in the rest.

### Step 3b: the budget default as a variable

**Decisions**
- `LLMUX_BUDGET_DEFAULT_MONTHLY_USD` sets `llmux.budget.default-monthly-usd`, in the same
  way as the other four: a placeholder in `application.properties`, the name without a
  value in `compose.yaml`, a commented-out line in `.env.example`, the README table, and
  Surefire's list. Every row of the "Limits and budgets" table now has a variable.

**Checked**
- `./mvnw test`: 359 tests, the same number. `SettingsFromVariablesTests` now reads the
  budget default in its three tests as well; with the budget's placeholder taken out,
  the one for the `.env` file fails.
- By hand, the real `compose.yaml` with a made-up `.env` that sets only the budget
  variable: the container gets it, and the others are not set in it.
- Not checked in a running container. The image was not rebuilt for this step.

### Step 4: the load test with the cap, and no swap

**Decisions**
- The gateway's container in the load test has `memswap_limit` equal to `mem_limit`,
  which is how Docker is told "no swap". `run.sh` reads the container's swap limit and
  stops unless it is 0.
- After every step `run.sh` writes what the kernel has counted for the container since
  it started: the most memory in use at any moment, times its memory reached the limit,
  the most swap, kills. These only grow, so the last step's file is the whole run's.
- The step with 2,000 callers through the gateway now runs against the default cap. A
  refused caller waits `Retry-After` plus a random part of a second, as the README tells
  callers to. Answers and refusals are counted apart, and the tables for calls in flight
  count answers only.
- The comparison says by itself that the two runs differ in more than the gateway,
  because the line for the limits in `environment.txt` now says "no swap".
- `report.py` changed the calls-in-flight table of every comparison, so I regenerated
  the two older ones as well. Their numbers are the same; they gained the memory columns.

**Measured** (`loadtest/results/2026-12-30-4689f84/`, three runs, commit `4689f84`)
- 2,000 callers: the provider had 500 calls at once in every run. 250, 249 and 238
  answers a second of 250 possible. 860 to 990 refusals a second, all with `503`,
  `at_capacity` and `Retry-After`. Nothing else came back, nothing failed.
- A refusal: p50 about 1 ms; p95 39, 87 and 568 ms in the three runs.
- Memory: the most in use at any moment 898, 848 and 964 MiB of 1,024. Limit reached 0
  times, swap 0, kills 0. Up to the step before, the most was 572 to 586 MiB.
- Throughput with a provider that answers at once: the first run was 20 to 40 % faster
  than the other two from 4 callers up, control rows too. The machine, not the gateway.

**Not as expected**
- I had put the memory at 500 calls in flight well under 900 MiB: the hand measurements
  were 577 MiB at 300 calls and 873 to 888 at 1,000. The capped step used 848 to 964.
  It differs from those measurements in two ways: 1,500 more callers are connected, and
  the gateway refuses about 1,000 calls a second. I have not measured which of the two
  costs the memory, or whether it is heap or not.
- By the figures from before the change, a full heap (616 MiB) plus what the JVM had
  outside it then (262 to 292) plus the kernel's own count (5 to 34) is 883 to 942 MiB.
  One run reached 964. So the JVM used more outside the heap in this step than in the
  ones I measured by hand. Nothing limits that part.
- So the default of 500 held in this test, and its margin is smaller than I said it
  would be. Whether to keep it is open; the README lists it under Known limitations.

**Learned**
- `memswap_limit` is memory and swap added together, not swap alone. Equal to
  `mem_limit` means no swap; left out means "as much swap again".
- The kernel keeps a high-water mark for a container (`memory.peak`) and counts how
  often it had to free memory because the container was at its limit (`memory.events`,
  the line `max`). A reading in the middle of a step can miss a peak; these cannot.
- A closed-loop load test needs callers that behave. Without the wait after a `503`,
  the refused callers would send as fast as the gateway can refuse.
- A bound on the heap is not a bound on the process. `MaxRAMPercentage` limits the
  heap only.

### Step 5: what the memory at the cap is made of, and a heap of 50 %

**Measured by hand**, on a throwaway copy of the load test's stack (2 CPUs, 1 GB, no
swap), the JVM started with native memory tracking and a collection log. Each run: a
new stack, a short warm-up, 300 callers for 40 seconds, then the capped step as the
load test runs it (2,000 callers, 30 seconds of warm-up, 60 measured; run d 300
measured). The kernel's figures were read every 2 seconds and the JVM's own every 10,
with `jcmd` from a JDK mounted into the container. Not repeatable with `run.sh`.

| Run | Heap share | Heap the JVM had taken, MiB | JVM outside the heap, MiB | Process memory the JVM does not track, MiB | Kernel's count, MiB | Container, highest reading, MiB | Stopped for collection | Refusal p95, ms |
|---|---|---|---|---|---|---|---|---|
| a | 60 % | 437 | 260 | 77 | 14 | 797 | 3.8 % | 20 |
| b | 60 % | 492 | 258 | 87 | 14 | 865 | 3.8 % | 35 |
| c | 60 % | 616 | 258 | 61 | 15 | 956 | 3.3 % | 20 |
| d, 5 minutes | 60 % | 518 | 258 | 85 | 14 | 882 | 4.0 % | 19 |
| e, `MALLOC_ARENA_MAX=2` | 60 % | 609 | 260 | 63 | 15 | 955 | 3.9 % | 86 |
| f | 50 % | 512 | 258 | 88 | 14 | 880 | 4.1 % | 40 |
| g | 50 % | 512 | 260 | 63 | 15 | 857 | 4.4 % | 107 |

- Every run: 500 calls at the provider at the most, 248 to 250 answers a second, 978 to
  1,001 refusals a second, nothing answered in any other way, limit never reached.
- "JVM outside the heap" is what native memory tracking counts as committed, less the
  heap: class data 131, compiled code 61 to 63, symbols 42, what the JVM itself
  allocates 58 to 62, thread stacks 8 to 12, and smaller parts.
- "Process memory the JVM does not track" is the anonymous memory of the gateway's
  process as the kernel counts it, less everything native memory tracking counts.
- The highest reading is of the readings every 2 seconds. The kernel's own high-water
  mark was about 20 MiB above it in every run, which is the `jcmd` I started in the
  container: a second small JVM, counted against the same limit.

**Found**
- The 964 MiB of the load test's third run was a full heap. Run c has it again: heap
  616, container 956. A full heap of 616 and the other three parts are 950 to 975 MiB.
- Only the heap differs between runs. The rest was the same in every run and flat over
  the 5 minutes of run d.
- The first second of the step sets the heap's size. 2,000 callers arrive at once, a
  full collection finds 204 to 260 MiB live, and the JVM grows the heap from that. One
  time it stops at 437 MiB, another time at the maximum. After that, 128 to 158 MiB is
  live after a full collection, and the heap stays as large as it was.
- Limiting glibc's malloc arenas to 2 (run e) made no difference I can tell from the
  difference between two equal runs.
- With a heap of 50 % it was full in both runs, and the container stayed at 857 and
  880 MiB.

**Decisions** (approved before the change)
- The heap's share goes from 60 % to 50 %: 512 MiB of 1 GB. That is twice the most that
  was live at any moment in these runs (260 MiB), and it leaves about 145 to 165 MiB
  under the container's limit where 60 % left 50 to 75.
- No limit on memory outside the heap. Nothing there grew, so a limit would have
  changed nothing in these runs.
- The default cap stays at 500.
- The load test is run again in full as the next step, and that closes the phase.

**Checked**
- The image as the Dockerfile builds it now, in a container with 1 GB: the JVM
  reports `MaxRAMPercentage` 50 and a largest heap of 536,870,912 bytes, which is 512 MiB.
- Not measured here: the load test with this image. Two things the hand runs could not
  settle are left for it: the p95 of a refusal (40 and 107 ms at 50 %, 19 to 35 ms at
  60 %, 86 ms in run e) and the time stopped for collection over three full runs.

**Learned**
- The serial collector sizes the heap after a full collection from what is live at
  that moment, and it is slow to give memory back. So a short burst decides how much
  memory the JVM holds for minutes after it.
- Native memory tracking counts what the JVM asked for, not what the process holds.
  The difference here was 61 to 88 MiB.
- A tool started inside a container (`jcmd`, a shell) uses the container's memory.

### Step 5b: the load test with a heap of 50 %

**Measured** (`loadtest/results/2026-12-31-838faf9/`, three runs, commit `838faf9`;
the run before is `2026-12-30-4689f84`, with a heap of 60 %)

| The step with 2,000 callers, per run | Heap 60 % | Heap 50 % |
|---|---|---|
| Most memory in use at any moment, MiB, of 1,024 | 898, 848, 964 | 840, 844, 840 |
| Times memory reached the limit | 0, 0, 0 | 0, 0, 0 |
| Most calls at the provider at once | 500, 500, 500 | 500, 500, 500 |
| Answers a second, of 250 possible | 250, 249, 238 | 250, 245, 250 |
| Refusals a second | 985, 988, 861 | 984, 983, 999 |
| A refusal, p50, ms | 0.92, 0.87, 1.32 | 0.86, 0.90, 0.58 |
| A refusal, p95, ms | 39, 87, 568 | 45, 86, 23 |
| A refusal, p99, ms | 840, 410, 1,104 | 415, 287, 359 |
| Gateway paused for using up its CPUs | 4 %, 11 %, 20 % | 3 %, 10 %, 4 % |

- The refusal p95 was the open question from the hand runs (40 and 107 ms at 50 %).
  Over three full runs it is 45, 86 and 23 ms: the same range as the two ordinary runs
  at 60 %, and far from the 568 ms of the run in which the heap was full.
- The memory is the same in all three runs now, to within 4 MiB. With 60 % it differed
  by 116 MiB between runs, because the heap did not always grow to its maximum.
- Throughput with a provider that answers at once: the medians are the same or higher
  than with 60 %, but both tests are too unsteady to compare. In this one the third
  run did 942 and 887 requests a second at 4 and 16 callers where the first did 1,418
  and 1,472; the gateway used its 2 CPUs in both, so a CPU did less work in the third.
  One control row of the first run was at half of the others. I did not find out what
  the machine was doing.

**Decisions**
- 50 % stays. The default cap stays at 500.
- The README's limitation about memory now says what the memory is made of, that the
  figures are for 1 GB and the smallest calls, and that a full heap is untested.

### Phase 10, closed (2026-12-31)

**What the phase did**
- A cap on chat calls in flight, 500 by default, one number for the whole gateway. A
  full gateway refuses at once with 503, `Retry-After: 1` and the code `at_capacity`.
- The heap's share went from 75 % to 60 % to 50 % of the container's memory.
- The limits and the cap can be set with variables.
- The load test forbids swap for the gateway, records the container's highest memory
  and how often it reached its limit, and has a step with four times as many callers
  as the cap.

**What I learned over the whole phase**
- "Not killed" is not "within its memory". The run before this phase looked fine and
  was swapping. A test has to forbid the thing that hides the failure, and record it.
- A default chosen from a measurement is a guess until it is measured itself. 500 was
  half of a level that had fitted, and at 500 the container came within 60 MiB of its
  limit, for a reason the earlier measurement could not show: a burst of callers
  sizes the heap.
- A cap on calls bounds how many calls hold memory, not how much each holds, and not
  what the JVM keeps after a burst. The heap's maximum is the other half of the bound.
- Two hand runs cannot settle a p95. Three full runs could at least show that 50 % is
  not worse.

**Left open**
- A size limit on `message`.
- What the gateway does when its heap is full.
- The cap is one number for all projects.
- Why the machine's speed changed during the last two load tests.
- The few failed requests between k6 and the fake provider at 2,000 callers.
