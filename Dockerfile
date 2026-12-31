# Builds the gateway into an image. Two stages: the first has a JDK and Maven and builds
# the jar, the second has only a JRE and runs it. The JDK, Maven, the sources and the
# downloaded dependencies stay behind in the first stage.
#
#   docker build -t llmux:local .
#
# Java 21 in both stages: the version pom.xml builds for.

# ---- Stage 1: build the jar ----
FROM eclipse-temurin:21-jdk AS build
WORKDIR /build

# The Maven wrapper and pom.xml first, the sources later. Docker reuses a step's result
# while the files copied before it are unchanged, so the dependencies are downloaded
# again only when pom.xml changes, not on every change to the code.
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN ./mvnw -B -q dependency:go-offline

COPY src src
# The tests are not run here. They start PostgreSQL and Redis in Docker, and there is no
# Docker inside an image build. "./mvnw test" and the CI workflow run them.
# maven.test.skip also skips compiling them.
RUN ./mvnw -B -q package -Dmaven.test.skip=true

# Spring Boot's jar can unpack itself into layers: the libraries, which rarely change,
# and the application's own classes, which change with every commit. The copy gives the
# jar a name without a version in it, for the ENTRYPOINT below.
RUN cp target/llmux-*.jar application.jar \
	&& java -Djarmode=tools -jar application.jar extract --layers --destination extracted

# ---- Stage 2: run it ----
FROM eclipse-temurin:21-jre
WORKDIR /app

# Not root: a process that is broken into has no more rights than this user.
RUN useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin llmux
USER llmux

# One COPY per layer, from the rarely changing to the often changing. After a code
# change only the last of these is new, and it is small.
COPY --from=build /build/extracted/dependencies/ ./
COPY --from=build /build/extracted/spring-boot-loader/ ./
COPY --from=build /build/extracted/snapshot-dependencies/ ./
COPY --from=build /build/extracted/application/ ./

EXPOSE 8080

# The JVM sizes its heap from the memory it is allowed. The default is a quarter of it,
# which suits a machine shared with other programs. In a container this is the only one.
# Not more than half. Under a burst of callers the heap grows to its maximum and is not
# given back soon, so the maximum is what has to fit, next to what the gateway needs
# outside the heap. With 1 GB, 500 calls in flight and 2,000 callers, that was (DEVLOG.md,
# Phase 10, step 5): about 260 MiB that the JVM uses for its classes, its compiled code
# and its threads, 61 to 88 MiB more that belongs to the process, and about 15 MiB that
# the kernel counts for the container. With a heap of 60 % the container came within
# 60 MiB of its limit, and with 75 % it did not fit.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=50"

# The list form runs java directly, not under a shell, so that "docker stop" reaches the
# JVM and Spring can finish the requests in flight before it exits.
ENTRYPOINT ["java", "-jar", "application.jar"]
