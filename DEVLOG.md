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
