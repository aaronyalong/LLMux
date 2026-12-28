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
