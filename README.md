# LLMux

[![CI](https://github.com/aaronyalong/LLMux/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/aaronyalong/LLMux/actions/workflows/ci.yml)

A small LLM gateway built with Spring Boot. It sits between my own projects and LLM
providers, so that each project calls one place with its own API key and the gateway
takes care of the rest.

This is a personal learning project and a work in progress.

## What it does today

- Forwards `POST /v1/chat` to the Claude API and returns the reply.
- Falls back to a second provider, a local Ollama model, when Claude fails. The reply
  says which provider and model answered.
- Streams the reply as server-sent events when the request asks for it.
- Issues an API key per project. Keys are stored as SHA-256 hashes, shown once when
  issued, and can be revoked.
- Requires a valid key on every chat request (`Authorization: Bearer <key>`).
- Limits each project's request rate with a token bucket kept in Redis.
- Limits each project's spending with a monthly budget in US dollars.
- Works on at most a set number of chat calls at the same time, and refuses the rest
  with `503` until one ends.
- Logs every answered call: project, key, model, tokens, cost and duration.
- Has admin endpoints, behind an admin token, to create projects, issue and revoke
  keys, and set a project's budget and rate limit.

There is a load test with measured numbers: see [Load test](#load-test).

## Running it locally

You need Java 21 or later and Docker.

```
cp .env.example .env        # then fill in the values; .env is ignored by git
docker compose up -d        # PostgreSQL and Redis
./mvnw spring-boot:run
```

The fallback provider is optional. To use it, install [Ollama](https://ollama.com) and
pull the configured model (`ollama pull qwen3.5:9b`). To run without it, set
`llmux.providers=claude`.

`./mvnw test` runs the tests. They start their own PostgreSQL and Redis in Docker and
never call the real Claude API or a real Ollama. They do not read `.env`, and settings
exported in your shell (`ANTHROPIC_API_KEY`, `SERVER_PORT`, `LLMUX_...`, `SPRING_...`)
are kept out of the tests that Maven runs.

Every push and pull request also runs them on GitHub Actions, on Java 21, and builds
the Docker image and starts it once (`.github/workflows/ci.yml`). The workflow uses no
secrets.

## Running it in Docker

The same `compose.yaml` can also build and run the gateway itself, next to PostgreSQL
and Redis. This needs only Docker, not Java:

```
cp .env.example .env                           # then fill in the values
docker compose --profile app up -d --build     # the gateway is on http://localhost:8080
docker compose --profile app down              # stop all three; the database is kept
```

- Without `--profile app`, the file starts PostgreSQL and Redis only, as above.
- The image is built by the `Dockerfile`. The tests do not run during the build.
- The secrets are passed in from `.env` when the container starts. None is in the image.
- The gateway's port is published on this machine only (`127.0.0.1:8080`).

**The fallback is off in the container.** It runs with `llmux.providers=claude`,
because `localhost` in a container is the container itself and an Ollama on the host
normally accepts connections from the host only. To turn the fallback on:

1. Make Ollama listen for other machines: set `OLLAMA_HOST=0.0.0.0` for the Ollama
   server and restart it. It then accepts connections on every network interface of
   the machine, so do this only behind a firewall.
2. Add `LLMUX_PROVIDERS=claude,ollama` to `.env` and start the stack again.

The container reaches the host's Ollama at `http://host.docker.internal:11434`.

## Providers and fallback

`llmux.providers=claude,ollama` lists the providers in the order they are tried. The
first one answers unless it fails. A caller cannot choose a provider. The reply shows
who answered:

```json
{"reply": "...", "provider": "ollama", "model": "qwen3.5:9b", "stopReason": "end_turn",
 "usage": {"inputTokens": 11, "outputTokens": 18}}
```

The gateway falls back when the provider is the problem, not when the request is:

| What the provider did | Tried again | Next provider asked |
|---|---|---|
| Rate limited (429), overloaded (529), server error, could not be reached | yes, twice | yes |
| No key configured, or key or model rejected | no | yes, and an error is logged each time |
| Rejected the request (400), request too large (413) | no | no |
| Refused to answer | no | no |
| Took too long to answer | no | no |

- A refused request is never sent to another model, because that would route around the
  refusal.
- When every provider fails, the caller gets the error of the first one.

`stopReason` uses the same words whichever provider answered:

| `stopReason` | Meaning | Claude's word | Ollama's word |
|---|---|---|---|
| `end_turn` | The model finished its answer. | `end_turn`, `stop_sequence` | `stop` |
| `max_tokens` | The answer was cut off at a length limit. | `max_tokens`, `model_context_window_exceeded` | `length` |
| `other` | Any other reason. The provider's word is in the gateway's log. | anything else | anything else |

A refusal is not a stop reason here. It is an error: `422` with the code
`provider_refused`.

| Setting | Default | Property |
|---|---|---|
| Providers, in order | `claude,ollama` | `llmux.providers` |
| Waits before each retry | 0.5 s, then 1 s | `llmux.retry-delays` |
| Most time one Claude answer may take | 10 minutes | `llmux.claude.read-timeout` |
| Most time one Ollama answer may take | 5 minutes | `llmux.ollama.read-timeout` |
| Ollama address | `http://localhost:11434` | `llmux.ollama.base-url` |
| Ollama model | `qwen3.5:9b` | `llmux.ollama.model` |
| Ollama model reasons before answering | `false` | `llmux.ollama.think` |
| Providers that cost nothing | `ollama` | `llmux.pricing.free-providers` |

`llmux.ollama.think=true` makes the local model reason before it answers, which takes
longer. The reasoning is not part of the reply. Only a model that supports thinking
accepts `true`; with any other model Ollama rejects every request with a `400`.

## Streaming

Add `"stream": true` to the request and the reply arrives piece by piece, as
[server-sent events](https://html.spec.whatwg.org/multipage/server-sent-events.html):

```
curl -N http://localhost:8080/v1/chat \
  -H "Authorization: Bearer $LLMUX_KEY" -H "Content-Type: application/json" \
  -d '{"message": "Hello", "stream": true}'
```

```
event:delta
data: {"text":"Hi from "}

event:delta
data: {"text":"Claude"}

event:done
data: {"provider":"claude","model":"claude-opus-5-6","stopReason":"end_turn","usage":{"inputTokens":12,"outputTokens":34}}
```

| Event | Data | When |
|---|---|---|
| `delta` | `{"text": "..."}` | Each piece of the reply, in order. The reply is all of them joined. |
| `done` | `provider`, `model`, `stopReason`, `usage` | Once, last, when the answer is complete. |
| `error` | The same JSON an HTTP error has: `status`, `title`, `detail`, `code` | Once, last, when the answer failed. |

- A stream ends with one `done` or one `error`. A stream that ends with neither was cut
  off, and the text received so far is not a complete answer.
- A request that fails before the stream starts gets an ordinary HTTP error: `400`,
  `401`, `402`, `429`, `503` and so on. Once the stream has started the status is already `200`, so a
  later failure can only be told as an `error` event. Its `status` field is the status
  the failure would have had.
- Retries and fallback happen only until the first text has been sent. After that a
  failure ends the stream with an `error` event. The gateway does not start over with
  another provider, because the caller already holds part of the first answer.
- Only the reply is streamed, not the model's reasoning, so there can be a pause before
  the first `delta`.
- One stream is one request for the rate limit. Its usage is logged when it ends.
- One stream is one call in flight for as long as it is open (see
  [Limits and budgets](#limits-and-budgets)).
- When the caller closes the connection, the gateway stops the provider call. It
  notices this when it next has text to send.

Without `"stream": true` nothing changes: the reply is one JSON object.

## Limits and budgets

| Setting | Default | Property | Variable |
|---|---|---|---|
| Burst of requests per project | 10 | `llmux.rate-limit.burst` | `LLMUX_RATE_LIMIT_BURST` |
| Refill rate per project | 30 per minute | `llmux.rate-limit.requests-per-minute` | `LLMUX_RATE_LIMIT_REQUESTS_PER_MINUTE` |
| When Redis cannot be reached | `allow` | `llmux.rate-limit.on-redis-failure` | `LLMUX_RATE_LIMIT_ON_REDIS_FAILURE` |
| Monthly budget per project | $5.00 | `llmux.budget.default-monthly-usd` | `LLMUX_BUDGET_DEFAULT_MONTHLY_USD` |
| Chat calls in flight, all projects together | 500 | `llmux.calls-in-flight.max` | `LLMUX_CALLS_IN_FLIGHT_MAX` |

A project can be given its own burst, refill rate and budget with
`PUT /admin/projects/{id}/limits`. The other two are for the whole gateway.

Each of these can be changed with its variable, without touching `application.properties`:

- Put the variable in `.env`, as `.env.example` shows. Both ways of running the gateway
  read it: `./mvnw spring-boot:run` directly, and `docker compose --profile app`, which
  passes these variables on to the container.
- Or set it in the environment the gateway starts in.
- Leave a variable out to get the default. One that is set but empty, or set to a value
  that is not allowed, stops the gateway at startup with an error that names the setting.

Over the rate limit, a request gets `429` with a `Retry-After` header. Over the budget,
it gets `402`. The budget month is the calendar month in UTC.

The cost of a call is its token counts multiplied by the prices under
`llmux.pricing.models` in `application.properties`. A model that has no price there is
charged at the highest price in the table.

A call answered by a provider under `llmux.pricing.free-providers` costs $0. It is
still logged with its tokens, and it still counts against the rate limit. A project
that is over its budget gets `402` for every chat call. It is not served by the free
provider instead.

**When the gateway is full.** A chat call is in flight from the moment the gateway
accepts it until its answer is complete, and a streamed call until its stream ends. When
as many are in flight as `llmux.calls-in-flight.max` allows, the next one is refused at
once. Nothing waits in a queue.

```
HTTP/1.1 503
Retry-After: 1
Content-Type: application/problem+json

{"status": 503, "code": "at_capacity", "detail": "The gateway is handling as many calls as it is set to. Try again shortly.", ...}
```

- The gateway has other `503`s, with other codes. This one is `at_capacity`.
- **Add a random delay before you retry.** `Retry-After` is the same second for every
  caller, because the gateway cannot know when a call will end. Callers that all wait
  exactly that long come back at the same moment and are refused together again. Wait
  the second plus a random part of another one.
- A caller that asked for a stream gets this as an HTTP error too, not as an event.
- The refused call does not count against its project's rate limit.
- The key is checked first, the free slot second, the rate limit and the budget after
  that. So a caller without a valid key gets `401` also when the gateway is full. A
  project that is over its rate limit or its budget gets `503` while the gateway is
  full, and `429` or `402` once it is not.
- `/ping` and the admin endpoints are not counted and are never refused for this.
- The setting must be 1 or more, or the gateway does not start.
- While the gateway is refusing calls it logs a warning with their count, at most every
  10 seconds.

## Load test

`loadtest/` holds a load test that one command repeats. It never calls a real provider.

```bash
./loadtest/run.sh           # three full runs, about 70 minutes; rewrites the table below
./loadtest/run.sh --quick   # three minutes, to check that the test itself works
```

It needs Docker with the compose plugin, and `python3` for the report.

How it works:

- `run.sh` builds the gateway's image from the files as they are and starts it next to
  PostgreSQL, Redis and a fake provider (`loadtest/FakeProvider.java`), each in its own
  container. The fake provider answers like the Claude API, always with the same short
  message of 12 input and 34 output tokens, after a delay the test sets.
- The gateway is given a made-up Claude key and the fake provider's address, and the
  containers are on a Docker network with no way out. `run.sh` stops if the gateway can
  reach the internet, and every scenario first checks that the answer it gets is the
  fake provider's.
- The load comes from [k6](https://k6.io) 2.4.0, also in a container. Each caller sends
  its next request as soon as the last one is answered. One step is different: 2,000
  callers at a gateway that takes 500 calls at once. There a caller that is refused with
  `503` waits as long as `Retry-After` says plus a random part of a second, which is
  what [Limits and budgets](#limits-and-budgets) tells callers to do.
- Every run starts with an empty database and an empty Redis, and creates its projects
  and keys through the admin endpoints. Each step is 30 seconds of load that is thrown
  away, then 60 seconds that are measured.
- The containers have CPU limits, so that the test does not measure how many cores this
  laptop has: 2 CPUs for the gateway, 2 for PostgreSQL, 1 for Redis, 4 each for the fake
  provider and k6.
- The gateway's container has 1 GB of memory and no swap. Docker would otherwise let it
  swap out as much again, and a gateway that needs more than 1 GB would be slowed down
  instead of stopped. `run.sh` stops if the container could swap. After every step it
  reads what the kernel has counted for the container: the most memory in use at any
  moment, how often its memory reached the limit, and how often it was killed for it.
- `loadtest/report.py` writes the tables from the files k6 wrote. No number below was
  typed by hand. Given two result folders it also writes them side by side (see
  "Before and after the running total").

How to read the numbers:

- The rate limiter's counts are exact and should come out the same on any machine.
- The times and the requests per second belong to this machine, with everything on one
  host and the gateway held to 2 CPUs. The comparison between the two paths is the
  useful part, not the absolute values.
- The fake provider answers almost at once (the rows "straight to the fake provider").
  A real model takes seconds, so what the gateway adds is small next to a real call.
- Streaming is not measured: k6 waits for the whole answer.

### Results

<!-- loadtest-results:start (written by loadtest/report.py; do not edit by hand) -->
Measured 2026-12-31 on AMD Ryzen 7 PRO 8840U w/ Radeon 780M Graphics, 16 logical CPUs, 30 GiB, with everything on that one machine. Commit 838faf9, sources unchanged since that commit. The gateway's container had 2 CPUs, 1 GB and no swap. 3 runs from an empty database; each number is from 60 seconds of load after 30 seconds of warm-up. A cell shows the median of the runs, with the lowest and highest run in brackets.

**Latency and throughput.** The fake provider answers at once. Each caller sends its next request as soon as the last one is answered.

| Callers | Path | Requests/s | p50 ms | p95 ms | p99 ms |
|---|---|---|---|---|---|
| 1 | straight to the fake provider | 5,614 (3,193 to 5,819) | 0.10 (0.10 to 0.11) | 0.18 (0.17 to 0.92) | 0.23 (0.23 to 1.91) |
| 1 | through the gateway | 315 (187 to 327) | 2.99 (2.91 to 4.71) | 4.50 (4.20 to 8.48) | 6.17 (6.07 to 10.64) |
| 4 | straight to the fake provider | 32,666 (17,598 to 32,837) | 0.07 (0.07 to 0.11) | 0.12 (0.12 to 0.31) | 0.17 (0.17 to 0.76) |
| 4 | through the gateway | 1,239 (942 to 1,418) | 1.93 (1.69 to 2.80) | 4.28 (4.20 to 5.89) | 22.81 (18.40 to 29.73) |
| 16 | straight to the fake provider | 44,819 (40,636 to 51,038) | 0.21 (0.21 to 0.25) | 0.63 (0.62 to 0.81) | 0.99 (0.94 to 1.91) |
| 16 | through the gateway | 1,236 (887 to 1,472) | 7.48 (6.59 to 9.65) | 48.77 (37.05 to 57.57) | 61.21 (51.67 to 69.67) |
| 64 | straight to the fake provider | 46,777 (40,380 to 47,587) | 0.97 (0.94 to 1.07) | 3.53 (3.52 to 4.34) | 5.57 (5.48 to 7.20) |
| 64 | through the gateway | 1,335 (1,261 to 1,474) | 43.54 (39.03 to 46.56) | 87.96 (78.67 to 96.43) | 110.04 (100.52 to 122.27) |

**What the gateway adds to one request**: the row "through the gateway" minus the row "straight to the fake provider", worked out for each run.

| Callers | p50 ms | p95 ms | p99 ms |
|---|---|---|---|
| 1 | 2.89 (2.80 to 4.61) | 4.32 (3.28 to 8.31) | 5.94 (4.16 to 10.41) |
| 16 | 7.27 (6.34 to 9.44) | 48.15 (36.23 to 56.95) | 60.28 (49.76 to 68.68) |

**Where throughput stops.** How much of their 2 CPUs each the gateway and the database used in the middle half of the measured time, from the kernel's accounting for their containers. "Paused" is the share of 100 ms periods in which a container was stopped because it had used up its 2 CPUs. Each step uses a new project, whose usage log starts empty and grows with every request; the two p50 columns split the measured time in half.

| Callers | Requests/s | Gateway CPUs | Gateway paused | Database CPUs | Database paused | p50 ms, first half | p50 ms, second half | Failed requests, per run |
|---|---|---|---|---|---|---|---|---|
| 1 | 315 (187 to 327) | 0.97 (0.94 to 1.28) | 1 (0 to 3) % | 0.21 (0.21 to 0.22) | 0 (0 to 0) % | 2.99 (2.79 to 5.66) | 3.08 (2.87 to 4.09) | 0, 0, 0 |
| 4 | 1,239 (942 to 1,418) | 1.96 (1.92 to 2.00) | 95 (89 to 100) % | 0.71 (0.69 to 0.72) | 0 (0 to 0) % | 1.94 (1.91 to 2.83) | 1.95 (1.68 to 2.77) | 0, 0, 0 |
| 16 | 1,236 (887 to 1,472) | 2.00 (2.00 to 2.00) | 100 (100 to 100) % | 1.01 (1.00 to 1.02) | 0 (0 to 0) % | 7.44 (6.74 to 9.68) | 7.52 (6.45 to 9.61) | 0, 0, 0 |
| 64 | 1,335 (1,261 to 1,474) | 1.98 (1.98 to 2.00) | 96 (96 to 100) % | 0.98 (0.90 to 0.99) | 0 (0 to 0) % | 44.19 (38.23 to 46.64) | 40.87 (39.96 to 49.61) | 0, 0, 0 |

**Calls in flight.** The fake provider takes 2 seconds to answer and all callers wait at the same time. "Paused" is as in the table above. "Gateway memory" is what the kernel counted for the gateway's container in the middle of the measured time. It includes memory the JVM took earlier in the run and has kept. In a row that says "callers wait when it is full" there are more callers than the gateway takes calls at once. A caller that is refused with `503` because the gateway is full waits as long as `Retry-After` says plus a random part of a second, then sends again. "Answered/s" and the two times count only the calls that were answered.

| Callers | Path | Answered/s | p50 ms | p95 ms | Refused with 503, per second | Most calls at the provider at once, per run | Gateway CPUs | Gateway paused | Gateway memory, MiB | Failed requests, per run |
|---|---|---|---|---|---|---|---|---|---|---|
| 300 | straight to the fake provider | 150 (150 to 150) | 2,000 (2,000 to 2,000) | 2,005 (2,004 to 2,006) | - | 300, 300, 300 | - | - | - | 0, 0, 0 |
| 300 | through the gateway | 150 (150 to 150) | 2,018 (2,015 to 2,032) | 2,183 (2,122 to 2,190) | - | 300, 300, 300 | 0.42 (0.26 to 0.46) | 2 (0 to 3) % | 567 (565 to 580) | 0, 0, 0 |
| 2,000 | straight to the fake provider | 1,000 (1,000 to 1,000) | 2,000 (2,000 to 2,000) | 2,024 (2,008 to 2,026) | - | 2,000, 2,000, 2,000 | - | - | - | 6, 0, 0 |
| 2,000 | through the gateway, callers wait when it is full | 250 (245 to 250) | 2,017 (2,010 to 2,023) | 2,272 (2,128 to 2,338) | 984 (983 to 999) | 500, 500, 500 | 0.92 (0.82 to 0.97) | 4 (3 to 10) % | 839 (839 to 843) | 0, 0, 0 |

The gateway's container may use 1,024 MiB of memory and no swap. What the kernel had counted for it by the end of each run, over all the steps:

| Reading | Per run |
|---|---|
| the most memory it had in use at any moment, MiB | 840, 844, 840 |
| times its memory reached the limit | 0, 0, 0 |
| the most swap it had in use at any moment, MiB | 0, 0, 0 |
| times the kernel killed the gateway for going over the limit | 0, 0, 0 |

**When the gateway is full.** The step with 2,000 callers through the gateway, which takes 500 calls at once. The counts are of the 60 measured seconds, except the provider's, which is of the whole step. These are counts, so every run is shown.

| Check | Expected | Counted, per run |
|---|---|---|
| calls answered | 15,000 at most: 500 every 2 seconds | 14,981, 14,684, 15,000 |
| calls refused with 503 and the code `at_capacity` | the rest | 59,050, 58,994, 59,939 |
| refusals without a Retry-After header | 0 | 0, 0, 0 |
| answered in any other way | 0 | 0, 0, 0 |
| most calls at the provider at once | 500 | 500, 500, 500 |

Time to answer a refused call (503): p50 0.86 (0.58 to 0.90) ms, p95 44.98 (22.94 to 85.91) ms.

**Rate limiter.** A new project each time, with the default limits: a bucket of 10 requests, refilled at 30 a minute. These are counts, so every run is shown.

| Check | Expected | Counted, per run |
|---|---|---|
| 50 requests at the same moment: answered | 10 | 10, 10, 10 |
| refused with 429 | 40 | 40, 40, 40 |
| answered in any other way | 0 | 0, 0, 0 |
| requests that reached the provider | 10 | 10, 10, 10 |
| 5 requests a second for 60 s: sent | 300, give or take 1 | 301, 301, 301 |
| answered | 40, give or take 1 | 40, 40, 40 |
| refused with 429 | the rest | 261, 261, 261 |
| answered in any other way | 0 | 0, 0, 0 |
| 429 answers without a Retry-After header | 0 | 0, 0, 0 |
| requests k6 could not send on time | 0 | 0, 0, 0 |
| a second project sending every 3 s meanwhile: answered | all | 20, 21, 20 |
| that second project: refused | 0 | 0, 0, 0 |
| requests that reached the provider, both projects | the two "answered" rows added | 60, 61, 60 |

Time to answer a refused request (429): p50 3.79 (2.71 to 3.83) ms, p95 4.44 (3.47 to 4.63) ms.

Source: the files in `loadtest/results/2026-12-31-838faf9/`.
<!-- loadtest-results:end -->

### Before and after the running total

The first run of this test (commit `c3b891e`) found that the budget check stopped
throughput: on every request it added up the project's usage rows for the month. The
gateway now keeps a running total per project and month, updated in the transaction that
writes each usage row, and the check reads that one row. Nothing else in the gateway's
code changed between the two commits, and the test is the same. The tables are made
from the two result folders, from `loadtest/`:

```bash
python3 report.py results/2026-12-30-9fb5545 --before results/2026-12-29-c3b891e --readme ../README.md
```

<!-- loadtest-comparison:start 2026-12-29-c3b891e to 2026-12-30-9fb5545 (written by loadtest/report.py; do not edit by hand) -->
**Before**: `loadtest/results/2026-12-29-c3b891e/` (commit c3b891e, sources unchanged since that commit, measured 2026-12-29, 3 runs). **After**: `loadtest/results/2026-12-30-9fb5545/` (commit 9fb5545, sources unchanged since that commit, measured 2026-12-30, 3 runs). Both were measured on the same machine with the same kernel, Docker, Java, container limits and images. A cell shows the median of the runs, with the lowest and highest run in brackets.

**Through the gateway.** The fake provider answers at once.

| Callers | Requests/s before | Requests/s after | p50 ms before | p50 ms after | p99 ms before | p99 ms after |
|---|---|---|---|---|---|---|
| 1 | 202 (202 to 203) | 283 (280 to 288) | 4.68 (4.67 to 4.68) | 3.24 (3.19 to 3.29) | 7.09 (6.93 to 7.24) | 5.60 (5.47 to 5.66) |
| 4 | 345 (341 to 346) | 1,016 (999 to 1,035) | 8.24 (8.16 to 8.25) | 3.03 (2.99 to 3.06) | 46.25 (45.33 to 46.41) | 19.49 (17.30 to 19.89) |
| 16 | 312 (311 to 312) | 887 (877 to 901) | 80.33 (80.11 to 80.87) | 8.28 (8.21 to 8.36) | 98.17 (97.74 to 98.19) | 74.10 (73.45 to 74.76) |
| 64 | 285 (283 to 289) | 850 (845 to 875) | 204.06 (203.62 to 204.98) | 83.20 (81.77 to 83.62) | 483.96 (475.17 to 490.79) | 166.60 (161.23 to 167.90) |

**The same steps from the containers' side.** CPUs used of the 2 each container has, in the middle half of the measured time. The last two columns are the p50 of the second half of the measured time divided by the p50 of the first half: 1.0 means that requests did not get slower while the project's usage log grew.

| Callers | Gateway CPUs before | Gateway CPUs after | Database CPUs before | Database CPUs after | Second half / first half before | Second half / first half after |
|---|---|---|---|---|---|---|
| 1 | 0.64 (0.63 to 0.64) | 0.90 (0.88 to 0.92) | 0.46 (0.46 to 0.46) | 0.21 (0.21 to 0.21) | 1.1 (1.1 to 1.1) | 0.8 (0.8 to 0.8) |
| 4 | 0.66 (0.66 to 0.67) | 2.00 (2.00 to 2.00) | 2.00 (2.00 to 2.00) | 0.80 (0.80 to 0.80) | 1.3 (1.2 to 1.3) | 1.0 (1.0 to 1.0) |
| 16 | 0.64 (0.63 to 0.64) | 2.00 (2.00 to 2.00) | 2.00 (2.00 to 2.00) | 1.03 (1.03 to 1.03) | 5.7 (5.7 to 5.9) | 1.0 (1.0 to 1.0) |
| 64 | 0.61 (0.60 to 0.62) | 2.00 (2.00 to 2.00) | 2.00 (2.00 to 2.00) | 0.98 (0.98 to 0.99) | 1.4 (1.4 to 1.4) | 1.0 (1.0 to 1.0) |

**Control: straight to the fake provider.** These requests do not pass through the gateway, so a difference here comes from the machine or the moment, not from the gateway.

| Callers | Requests/s before | Requests/s after | p50 ms before | p50 ms after |
|---|---|---|---|---|
| 1 | 6,421 (6,415 to 6,459) | 5,765 (5,725 to 5,854) | 0.08 (0.08 to 0.08) | 0.09 (0.09 to 0.09) |
| 4 | 19,637 (19,540 to 19,756) | 17,669 (17,599 to 18,040) | 0.12 (0.11 to 0.12) | 0.13 (0.12 to 0.13) |
| 16 | 28,279 (28,261 to 28,603) | 24,626 (24,311 to 24,636) | 0.39 (0.39 to 0.39) | 0.45 (0.45 to 0.46) |
| 64 | 26,784 (25,531 to 27,029) | 22,704 (22,499 to 22,997) | 1.68 (1.65 to 1.76) | 1.96 (1.93 to 1.97) |

**Calls in flight.** The fake provider takes 2 seconds to answer and all callers wait at the same time. "Gateway memory" is what the kernel counted for the gateway's container in the middle of the measured time. The counts are shown for every run.

| Callers | Answered/s before | Answered/s after | p50 ms before | p50 ms after | Most calls at the provider at once before | Most calls at the provider at once after | Gateway memory, MiB before | Gateway memory, MiB after |
|---|---|---|---|---|---|---|---|---|
| 300 | 102 (102 to 102) | 102 (102 to 102) | 2,345 (2,325 to 2,347) | 2,413 (2,316 to 2,541) | 200, 200, 200 | 200, 200, 200 | not recorded | not recorded |
<!-- loadtest-comparison:end 2026-12-29-c3b891e to 2026-12-30-9fb5545 -->

### Before and after virtual threads

In the run of commit `9fb5545`, a call that is not streamed held one of
Tomcat's 200 request threads while the provider worked, so at most 200 calls were in
flight at once. Since commit `92a3e6d` the gateway gives every request a virtual thread
(`spring.threads.virtual.enabled=true`). That one line is all that changed in the
gateway's code between the two commits. The test gained one step, calls in flight with
2,000 callers, which the run before does not have. From `loadtest/`:

```bash
python3 report.py results/2026-12-30-92a3e6d --before results/2026-12-30-9fb5545 --readme ../README.md
```

<!-- loadtest-comparison:start 2026-12-30-9fb5545 to 2026-12-30-92a3e6d (written by loadtest/report.py; do not edit by hand) -->
**Before**: `loadtest/results/2026-12-30-9fb5545/` (commit 9fb5545, sources unchanged since that commit, measured 2026-12-30, 3 runs). **After**: `loadtest/results/2026-12-30-92a3e6d/` (commit 92a3e6d, sources unchanged since that commit, measured 2026-12-30, 3 runs). Both were measured on the same machine with the same kernel, Docker, Java, container limits and images. A cell shows the median of the runs, with the lowest and highest run in brackets.

**Through the gateway.** The fake provider answers at once.

| Callers | Requests/s before | Requests/s after | p50 ms before | p50 ms after | p99 ms before | p99 ms after |
|---|---|---|---|---|---|---|
| 1 | 283 (280 to 288) | 411 (405 to 415) | 3.24 (3.19 to 3.29) | 2.19 (2.15 to 2.23) | 5.60 (5.47 to 5.66) | 4.10 (4.05 to 4.37) |
| 4 | 1,016 (999 to 1,035) | 1,261 (1,254 to 1,264) | 3.03 (2.99 to 3.06) | 2.27 (2.26 to 2.27) | 19.49 (17.30 to 19.89) | 22.79 (22.32 to 22.98) |
| 16 | 887 (877 to 901) | 1,135 (1,126 to 1,142) | 8.28 (8.21 to 8.36) | 8.00 (7.98 to 8.01) | 74.10 (73.45 to 74.76) | 59.72 (58.87 to 60.19) |
| 64 | 850 (845 to 875) | 1,136 (1,128 to 1,139) | 83.20 (81.77 to 83.62) | 59.71 (59.50 to 60.17) | 166.60 (161.23 to 167.90) | 110.44 (109.98 to 112.13) |

**The same steps from the containers' side.** CPUs used of the 2 each container has, in the middle half of the measured time. The last two columns are the p50 of the second half of the measured time divided by the p50 of the first half: 1.0 means that requests did not get slower while the project's usage log grew.

| Callers | Gateway CPUs before | Gateway CPUs after | Database CPUs before | Database CPUs after | Second half / first half before | Second half / first half after |
|---|---|---|---|---|---|---|
| 1 | 0.90 (0.88 to 0.92) | 0.91 (0.86 to 0.93) | 0.21 (0.21 to 0.21) | 0.21 (0.21 to 0.21) | 0.8 (0.8 to 0.8) | 0.8 (0.8 to 0.8) |
| 4 | 2.00 (2.00 to 2.00) | 1.97 (1.97 to 1.97) | 0.80 (0.80 to 0.80) | 0.72 (0.72 to 0.73) | 1.0 (1.0 to 1.0) | 1.0 (1.0 to 1.0) |
| 16 | 2.00 (2.00 to 2.00) | 2.00 (2.00 to 2.00) | 1.03 (1.03 to 1.03) | 1.02 (1.02 to 1.03) | 1.0 (1.0 to 1.0) | 1.0 (1.0 to 1.0) |
| 64 | 2.00 (2.00 to 2.00) | 2.00 (2.00 to 2.00) | 0.98 (0.98 to 0.99) | 1.02 (1.01 to 1.02) | 1.0 (1.0 to 1.0) | 1.0 (1.0 to 1.0) |

**Control: straight to the fake provider.** These requests do not pass through the gateway, so a difference here comes from the machine or the moment, not from the gateway.

| Callers | Requests/s before | Requests/s after | p50 ms before | p50 ms after |
|---|---|---|---|---|
| 1 | 5,765 (5,725 to 5,854) | 7,141 (7,071 to 7,304) | 0.09 (0.09 to 0.09) | 0.07 (0.07 to 0.07) |
| 4 | 17,669 (17,599 to 18,040) | 22,842 (22,555 to 23,475) | 0.13 (0.12 to 0.13) | 0.10 (0.10 to 0.10) |
| 16 | 24,626 (24,311 to 24,636) | 33,629 (33,602 to 33,944) | 0.45 (0.45 to 0.46) | 0.32 (0.32 to 0.33) |
| 64 | 22,704 (22,499 to 22,997) | 32,122 (31,517 to 32,609) | 1.96 (1.93 to 1.97) | 1.40 (1.37 to 1.43) |

**Calls in flight.** The fake provider takes 2 seconds to answer and all callers wait at the same time. "Gateway memory" is what the kernel counted for the gateway's container in the middle of the measured time. The counts are shown for every run.

| Callers | Answered/s before | Answered/s after | p50 ms before | p50 ms after | Most calls at the provider at once before | Most calls at the provider at once after | Gateway memory, MiB before | Gateway memory, MiB after |
|---|---|---|---|---|---|---|---|---|
| 300 | 102 (102 to 102) | 150 (150 to 150) | 2,413 (2,316 to 2,541) | 2,017 (2,016 to 2,025) | 200, 200, 200 | 300, 300, 300 | not recorded | 579 (571 to 581) |
| 2,000 | not measured | 816 (812 to 820) | not measured | 2,446 (2,429 to 2,465) | not measured | 2,000, 2,000, 2,000 | not measured | 1,021 (1,018 to 1,021) |
<!-- loadtest-comparison:end 2026-12-30-9fb5545 to 2026-12-30-92a3e6d -->

### Before and after the cap on calls in flight

In the run of commit `92a3e6d`, the gateway took every call it was sent. With 2,000
callers it held 2,000 calls at once, and that needed more memory than its container
had. Three things changed in the gateway between that commit and `4689f84`:

- It takes at most 500 chat calls at once (`llmux.calls-in-flight.max`) and refuses the
  next one with `503`.
- The JVM's heap may take 60 % of the container's memory, where it took 75 %.
- The limits can be set with variables. That does not change what the gateway does.

The test changed too, which is why the comparison says that the two differ in more than
the gateway:

- The gateway's container may not swap. Before, Docker let it, and the run did not
  record whether it did.
- In the step with 2,000 callers, a caller that is refused waits as `Retry-After` says
  plus a random part of a second, and sends again. Before, no caller was ever refused.
- The run records the most memory the container had in use, how often its memory
  reached the limit, and swap.

From `loadtest/`:

```bash
python3 report.py results/2026-12-30-4689f84 --before results/2026-12-30-92a3e6d --readme ../README.md
```

<!-- loadtest-comparison:start 2026-12-30-92a3e6d to 2026-12-30-4689f84 (written by loadtest/report.py; do not edit by hand) -->
**Before**: `loadtest/results/2026-12-30-92a3e6d/` (commit 92a3e6d, sources unchanged since that commit, measured 2026-12-30, 3 runs). **After**: `loadtest/results/2026-12-30-4689f84/` (commit 4689f84, sources unchanged since that commit, measured 2026-12-30, 3 runs). The two differ in more than the gateway: limits (gateway 2 CPUs and 1 GB; postgres 2 CPUs; redis 1 CPU; fake provider 4 CPUs; k6 4 CPUs before, gateway 2 CPUs, 1 GB and no swap; postgres 2 CPUs; redis 1 CPU; fake provider 4 CPUs; k6 4 CPUs after). A cell shows the median of the runs, with the lowest and highest run in brackets.

**Through the gateway.** The fake provider answers at once.

| Callers | Requests/s before | Requests/s after | p50 ms before | p50 ms after | p99 ms before | p99 ms after |
|---|---|---|---|---|---|---|
| 1 | 411 (405 to 415) | 301 (280 to 317) | 2.19 (2.15 to 2.23) | 3.15 (2.87 to 3.31) | 4.10 (4.05 to 4.37) | 5.59 (5.51 to 5.84) |
| 4 | 1,261 (1,254 to 1,264) | 1,218 (1,181 to 1,665) | 2.27 (2.26 to 2.27) | 2.34 (1.69 to 2.46) | 22.79 (22.32 to 22.98) | 21.25 (20.64 to 22.38) |
| 16 | 1,135 (1,126 to 1,142) | 1,155 (1,093 to 1,388) | 8.00 (7.98 to 8.01) | 7.99 (6.87 to 8.41) | 59.72 (58.87 to 60.19) | 59.09 (52.87 to 61.82) |
| 64 | 1,136 (1,128 to 1,139) | 1,103 (1,094 to 1,397) | 59.71 (59.50 to 60.17) | 60.18 (42.33 to 61.63) | 110.44 (109.98 to 112.13) | 119.75 (99.51 to 129.47) |

**The same steps from the containers' side.** CPUs used of the 2 each container has, in the middle half of the measured time. The last two columns are the p50 of the second half of the measured time divided by the p50 of the first half: 1.0 means that requests did not get slower while the project's usage log grew.

| Callers | Gateway CPUs before | Gateway CPUs after | Database CPUs before | Database CPUs after | Second half / first half before | Second half / first half after |
|---|---|---|---|---|---|---|
| 1 | 0.91 (0.86 to 0.93) | 0.93 (0.93 to 0.95) | 0.21 (0.21 to 0.21) | 0.20 (0.20 to 0.21) | 0.8 (0.8 to 0.8) | 0.8 (0.8 to 1.0) |
| 4 | 1.97 (1.97 to 1.97) | 2.00 (1.96 to 2.00) | 0.72 (0.72 to 0.73) | 0.72 (0.71 to 0.73) | 1.0 (1.0 to 1.0) | 0.9 (0.8 to 1.0) |
| 16 | 2.00 (2.00 to 2.00) | 1.98 (1.97 to 2.00) | 1.02 (1.02 to 1.03) | 1.00 (0.99 to 1.02) | 1.0 (1.0 to 1.0) | 1.0 (0.9 to 1.0) |
| 64 | 2.00 (2.00 to 2.00) | 2.00 (1.98 to 2.00) | 1.02 (1.01 to 1.02) | 1.00 (0.99 to 1.01) | 1.0 (1.0 to 1.0) | 1.0 (0.9 to 1.0) |

**Control: straight to the fake provider.** These requests do not pass through the gateway, so a difference here comes from the machine or the moment, not from the gateway.

| Callers | Requests/s before | Requests/s after | p50 ms before | p50 ms after |
|---|---|---|---|---|
| 1 | 7,141 (7,071 to 7,304) | 5,904 (5,475 to 6,212) | 0.07 (0.07 to 0.07) | 0.10 (0.08 to 0.11) |
| 4 | 22,842 (22,555 to 23,475) | 28,173 (20,497 to 31,028) | 0.10 (0.10 to 0.10) | 0.08 (0.07 to 0.11) |
| 16 | 33,629 (33,602 to 33,944) | 36,478 (31,074 to 51,187) | 0.32 (0.32 to 0.33) | 0.29 (0.21 to 0.35) |
| 64 | 32,122 (31,517 to 32,609) | 29,806 (27,945 to 47,763) | 1.40 (1.37 to 1.43) | 1.48 (0.94 to 1.59) |

**Calls in flight.** The fake provider takes 2 seconds to answer and all callers wait at the same time. "Gateway memory" is what the kernel counted for the gateway's container in the middle of the measured time. The counts are shown for every run. Where a cell says "callers wait", there were more callers than the gateway took calls at once. A caller that is refused with `503` because the gateway is full waits as long as `Retry-After` says plus a random part of a second, then sends again. "Answered/s" and the p50 count only the calls that were answered there.

| Callers | Answered/s before | Answered/s after | p50 ms before | p50 ms after | Most calls at the provider at once before | Most calls at the provider at once after | Gateway memory, MiB before | Gateway memory, MiB after |
|---|---|---|---|---|---|---|---|---|
| 300 | 150 (150 to 150) | 150 (150 to 150) | 2,017 (2,016 to 2,025) | 2,018 (2,015 to 2,020) | 300, 300, 300 | 300, 300, 300 | 579 (571 to 581) | 571 (568 to 584) |
| 2,000 | 816 (812 to 820) | 249 (238 to 250), callers wait | 2,446 (2,429 to 2,465) | 2,012 (2,007 to 2,052) | 2,000, 2,000, 2,000 | 500, 500, 500 | 1,021 (1,018 to 1,021) | 844 (829 to 947) |

**Refusals after**, in the step with 2,000 callers: 985 (861 to 988) calls a second were refused with `503`. A refusal took p50 0.92 (0.87 to 1.32) ms, p95 87.18 (38.74 to 567.63) ms. Refusals without a `Retry-After` header, per run: 0, 0, 0. Calls answered in any other way, per run: 0, 0, 0.

**The memory of the gateway's container over a whole run**, as the kernel had counted it by the end of each run.

| Reading | Before | After |
|---|---|---|
| what it could use besides its 1 GB | not recorded | no swap |
| the most memory it had in use at any moment, MiB, per run | not recorded | 898, 848, 964 |
| times its memory reached the limit, per run | not recorded | 0, 0, 0 |
| the most swap it had in use at any moment, MiB, per run | not recorded | 0, 0, 0 |
| times the kernel killed the gateway for going over the limit, per run | 0, 0, 0 | 0, 0, 0 |
<!-- loadtest-comparison:end 2026-12-30-92a3e6d to 2026-12-30-4689f84 -->

### Before and after the smaller heap

In the run of commit `4689f84`, the gateway's memory came within 60 MiB
of its container's limit in one of three runs. A measurement by hand showed why: the
JVM's heap had grown to its maximum, 60 % of the container's memory, and the gateway
needs about 350 MiB besides (`DEVLOG.md`, Phase 10, step 5). The heap may now take 50 %.
That one line in the Dockerfile is all that changed in the gateway between the two
commits, and the test is the same. From `loadtest/`:

```bash
python3 report.py results/2026-12-31-838faf9 --before results/2026-12-30-4689f84 --readme ../README.md
```

<!-- loadtest-comparison:start 2026-12-30-4689f84 to 2026-12-31-838faf9 (written by loadtest/report.py; do not edit by hand) -->
**Before**: `loadtest/results/2026-12-30-4689f84/` (commit 4689f84, sources unchanged since that commit, measured 2026-12-30, 3 runs). **After**: `loadtest/results/2026-12-31-838faf9/` (commit 838faf9, sources unchanged since that commit, measured 2026-12-31, 3 runs). Both were measured on the same machine with the same kernel, Docker, Java, container limits and images. A cell shows the median of the runs, with the lowest and highest run in brackets.

**Through the gateway.** The fake provider answers at once.

| Callers | Requests/s before | Requests/s after | p50 ms before | p50 ms after | p99 ms before | p99 ms after |
|---|---|---|---|---|---|---|
| 1 | 301 (280 to 317) | 315 (187 to 327) | 3.15 (2.87 to 3.31) | 2.99 (2.91 to 4.71) | 5.59 (5.51 to 5.84) | 6.17 (6.07 to 10.64) |
| 4 | 1,218 (1,181 to 1,665) | 1,239 (942 to 1,418) | 2.34 (1.69 to 2.46) | 1.93 (1.69 to 2.80) | 21.25 (20.64 to 22.38) | 22.81 (18.40 to 29.73) |
| 16 | 1,155 (1,093 to 1,388) | 1,236 (887 to 1,472) | 7.99 (6.87 to 8.41) | 7.48 (6.59 to 9.65) | 59.09 (52.87 to 61.82) | 61.21 (51.67 to 69.67) |
| 64 | 1,103 (1,094 to 1,397) | 1,335 (1,261 to 1,474) | 60.18 (42.33 to 61.63) | 43.54 (39.03 to 46.56) | 119.75 (99.51 to 129.47) | 110.04 (100.52 to 122.27) |

**The same steps from the containers' side.** CPUs used of the 2 each container has, in the middle half of the measured time. The last two columns are the p50 of the second half of the measured time divided by the p50 of the first half: 1.0 means that requests did not get slower while the project's usage log grew.

| Callers | Gateway CPUs before | Gateway CPUs after | Database CPUs before | Database CPUs after | Second half / first half before | Second half / first half after |
|---|---|---|---|---|---|---|
| 1 | 0.93 (0.93 to 0.95) | 0.97 (0.94 to 1.28) | 0.20 (0.20 to 0.21) | 0.21 (0.21 to 0.22) | 0.8 (0.8 to 1.0) | 1.0 (0.7 to 1.1) |
| 4 | 2.00 (1.96 to 2.00) | 1.96 (1.92 to 2.00) | 0.72 (0.71 to 0.73) | 0.71 (0.69 to 0.72) | 0.9 (0.8 to 1.0) | 1.0 (0.9 to 1.0) |
| 16 | 1.98 (1.97 to 2.00) | 2.00 (2.00 to 2.00) | 1.00 (0.99 to 1.02) | 1.01 (1.00 to 1.02) | 1.0 (0.9 to 1.0) | 1.0 (1.0 to 1.0) |
| 64 | 2.00 (1.98 to 2.00) | 1.98 (1.98 to 2.00) | 1.00 (0.99 to 1.01) | 0.98 (0.90 to 0.99) | 1.0 (0.9 to 1.0) | 1.0 (0.9 to 1.1) |

**Control: straight to the fake provider.** These requests do not pass through the gateway, so a difference here comes from the machine or the moment, not from the gateway.

| Callers | Requests/s before | Requests/s after | p50 ms before | p50 ms after |
|---|---|---|---|---|
| 1 | 5,904 (5,475 to 6,212) | 5,614 (3,193 to 5,819) | 0.10 (0.08 to 0.11) | 0.10 (0.10 to 0.11) |
| 4 | 28,173 (20,497 to 31,028) | 32,666 (17,598 to 32,837) | 0.08 (0.07 to 0.11) | 0.07 (0.07 to 0.11) |
| 16 | 36,478 (31,074 to 51,187) | 44,819 (40,636 to 51,038) | 0.29 (0.21 to 0.35) | 0.21 (0.21 to 0.25) |
| 64 | 29,806 (27,945 to 47,763) | 46,777 (40,380 to 47,587) | 1.48 (0.94 to 1.59) | 0.97 (0.94 to 1.07) |

**Calls in flight.** The fake provider takes 2 seconds to answer and all callers wait at the same time. "Gateway memory" is what the kernel counted for the gateway's container in the middle of the measured time. The counts are shown for every run. Where a cell says "callers wait", there were more callers than the gateway took calls at once. A caller that is refused with `503` because the gateway is full waits as long as `Retry-After` says plus a random part of a second, then sends again. "Answered/s" and the p50 count only the calls that were answered there.

| Callers | Answered/s before | Answered/s after | p50 ms before | p50 ms after | Most calls at the provider at once before | Most calls at the provider at once after | Gateway memory, MiB before | Gateway memory, MiB after |
|---|---|---|---|---|---|---|---|---|
| 300 | 150 (150 to 150) | 150 (150 to 150) | 2,018 (2,015 to 2,020) | 2,018 (2,015 to 2,032) | 300, 300, 300 | 300, 300, 300 | 571 (568 to 584) | 567 (565 to 580) |
| 2,000 | 249 (238 to 250), callers wait | 250 (245 to 250), callers wait | 2,012 (2,007 to 2,052) | 2,017 (2,010 to 2,023) | 500, 500, 500 | 500, 500, 500 | 844 (829 to 947) | 839 (839 to 843) |

**Refusals before**, in the step with 2,000 callers: 985 (861 to 988) calls a second were refused with `503`. A refusal took p50 0.92 (0.87 to 1.32) ms, p95 87.18 (38.74 to 567.63) ms. Refusals without a `Retry-After` header, per run: 0, 0, 0. Calls answered in any other way, per run: 0, 0, 0.

**Refusals after**, in the step with 2,000 callers: 984 (983 to 999) calls a second were refused with `503`. A refusal took p50 0.86 (0.58 to 0.90) ms, p95 44.98 (22.94 to 85.91) ms. Refusals without a `Retry-After` header, per run: 0, 0, 0. Calls answered in any other way, per run: 0, 0, 0.

**The memory of the gateway's container over a whole run**, as the kernel had counted it by the end of each run.

| Reading | Before | After |
|---|---|---|
| what it could use besides its 1 GB | no swap | no swap |
| the most memory it had in use at any moment, MiB, per run | 898, 848, 964 | 840, 844, 840 |
| times its memory reached the limit, per run | 0, 0, 0 | 0, 0, 0 |
| the most swap it had in use at any moment, MiB, per run | 0, 0, 0 | 0, 0, 0 |
| times the kernel killed the gateway for going over the limit, per run | 0, 0, 0 | 0, 0, 0 |
<!-- loadtest-comparison:end 2026-12-30-4689f84 to 2026-12-31-838faf9 -->

### What this run shows

This is my reading of the run of 2026-12-31 at commit `838faf9`, next to the run before
it.

- **The cap holds.** With 2,000 callers the provider had 500 calls at once in every
  run, never more. Every call that was not answered was refused with `503`, the code
  `at_capacity` and a `Retry-After` header. No call was answered in any other way and
  none failed.
- **A full gateway still passes on what its 500 slots allow.** 500 calls of 2 seconds
  each are 250 a second at the most. The three runs answered 250, 245 and 250 a second.
- **A refusal usually takes a millisecond, but not always.** The gateway refused 980 to
  1,000 calls a second in that step. Half of them were answered in under 1 ms. The
  slowest twentieth took 45, 86 and 23 ms or more in the three runs, and the slowest
  hundredth 0.3 to 0.4 seconds or more (`full_refused_duration` in the result files).
  With the larger heap of the run before, the slowest twentieth took 39, 87 and 568 ms.
- **The gateway now stays well within its memory.** The most its container had in use
  at any moment was 840, 844 and 840 MiB in the three runs, of 1,024. In the run before
  it was 898, 848 and 964 MiB. The container could not swap, its memory never reached
  the limit, and it was not killed. All of the peak is from the step with 2,000 callers;
  up to the step before it, the most was 568 to 584 MiB.
- **The smaller heap cost nothing that this test can show.** With 2,000 callers the
  gateway answered as many calls as before, and refusals were not slower. With 300
  callers nothing changed: 150 answers a second, as many as the provider gives.
- **The throughput figures are not steady enough to compare the two heaps.** With a
  provider that answers at once, the median of the three runs is the same or higher
  than in the run before. But the runs of this test differ from each other by more than
  that: with 4 and 16 callers the third run did 942 and 887 requests a second where the
  first did 1,418 and 1,472, and in the first run the control rows with 1 and 4 callers were at
  about half of the other two runs. The run before was as unsteady. The machine changed speed during both
  tests; I do not know why. The earlier tests (`92a3e6d` and before) were steady to
  within a few percent.
- **One caller at a time, the gateway adds about 3 milliseconds** (the first row of
  "What the gateway adds"). In that time it checks the key, the free slot, the rate
  limit and the budget, and writes the usage row and the total.
- **The rate limiter holds under load.** In every run the counts are the expected ones.
  A refused request never reaches the provider, a second project is not affected by the
  one being refused, and every `429` carries `Retry-After`.
- **The gateway's own CPUs are what stops throughput, not the database**, as in the runs
  before. From 4 callers up the gateway uses its 2 CPUs and the database about half of
  its own, and more callers bring no more requests per second, only longer waits.
- **Requests do not get slower as a project's usage log grows.** The second half of
  each measured minute is about as fast as the first.
- **A few requests straight to the fake provider failed at 2,000 callers**: 6 of 60,000
  in one run, none in the other two. The gateway is not on that path; the failure is
  between k6 and the fake provider, and I have not found its cause. Through the gateway
  no request failed in any step.

## Known limitations

**Usage can be under-counted.** The usage row is written after the provider has
answered. If that write fails, for example because the database went down while the
call was in flight, the caller still gets the reply, and the token counts and cost go
to the error log (`Usage not saved: ...`) instead of the usage log. That call is then
missing from the project's spending and does not count against its budget. There is no
retry. The gap is limited to calls that were already in flight when the database
failed: a new request cannot start without the database, because checking its key
needs it.

**An interrupted stream is logged with less than it cost.** When a stream is cut
short, because the provider failed after some text or because the caller hung up, its
usage row is marked `interrupted` and holds the token counts the provider had reported
by then. Claude reports the input count at the start of an answer and the output count
at its end, so the row has the right input count and an output count that is too low. Ollama reports both counts at the end, so the row has zero tokens. The provider
bills for what it produced, so these rows under-count spending. They can be found with
`WHERE interrupted`.

**A hang-up is noticed late.** The gateway learns that a streaming caller has gone only
when it tries to send the next piece of text. While the model is still reasoning there
is nothing to send, and the provider call goes on. A caller that hangs up on a request
without `"stream": true` is not noticed at all, and the call runs to its end.

**The calls of one project are written one at a time.** Every finished call adds its
cost to the one row that holds its project's total for the month, and the database lets
one transaction at a time change a row. When two calls of a project finish together, the
second waits until the first has committed. In the load test, where up to 64 callers
share one project, this is not what stops throughput: the gateway uses up its 2 CPUs
while the database uses about half of its own (see [Load test](#load-test)). It still
costs something, and more when the gateway has more CPUs. The load test cannot show how
much, because all its callers share one project. I measured it once by hand; the numbers
are in `DEVLOG.md` (Phase 8, step 3) and `run.sh` does not repeat them.

**The running total is only as right as the gateway's own writes.** It is added to when
the gateway writes a usage row, and by nothing else. A usage row changed or deleted by
hand in the database leaves the total as it was, and nothing recomputes it.

**The memory figures are for 1 GB and the smallest calls there are.** In the load
test's step with 2,000 callers, the gateway holds 500 calls in flight and refuses about
1,000 a second. Its container then had up to 840 to 844 MiB in use, of 1,024 (see
[Load test](#load-test)). The load test does not record what that memory is. A
measurement by hand did (`DEVLOG.md`, Phase 10, step 5):

- The JVM's heap, which may take half of the container's memory: 512 MiB of 1 GB. A
  burst of callers makes it grow to that, and it is not given back soon.
- About 350 MiB besides the heap (335 to 360 MiB measured). That is about 260 MiB that
  the JVM uses for its classes, its compiled code and its threads, 61 to 88 MiB more
  that belongs to the process, and about 15 MiB that the kernel counts for the
  container. It was the same for a larger and a smaller heap.

What follows from that:

- A container with much less than 1 GB leaves little for the heap after those 350 MiB.
- Larger calls need more heap. With the test's calls, a full collection never left
  more than 260 MiB in use, so there is room. What the gateway does when its heap is full
  has not been tested. Until a message has a size limit (below), a gateway with large
  calls should have a lower `LLMUX_CALLS_IN_FLIGHT_MAX`.
- A tool that is run inside the container counts against the same 1 GB. A `jcmd` took
  about 20 MiB while it ran.

**Outside the load test, the gateway's container may swap.** `compose.yaml` gives the
gateway 1 GB and does not forbid swap, so on a machine with swap Docker lets the
container swap out as much again. A gateway that needs more than 1 GB is then slowed
down, not stopped. Only the load test's own stack forbids swap.

**The cap on calls in flight is one number for all projects.** A project whose rate
limit lets it start enough calls can hold every slot, and the other projects are then
refused with `503` until some of its calls end. There is no share per project.

**A message has no size limit.** The cap bounds how many calls are in flight, not how
much memory they hold. A call holds its message and its answer in memory until it is
over, and the gateway accepts a `message` of any length. The default of 500 comes from
measurements with the smallest calls there are (the message is "Hello", the answer is
short), so 500 calls with long messages can need more memory than the gateway has. A
size limit is a later step.

**The limit of HTTP/2 on calls to the Claude API is untested.** The gateway's HTTP
client speaks HTTP/2 when the server offers it, and then sends all its calls over one
connection, as many at once as the server allows. Past that number the client of Java
21, which the Docker image runs, fails a call instead of opening a second connection;
the gateway would treat that as the provider being unavailable, retry, and fall back. I
know this from reading the client's code, not from a test: the load test's fake provider
speaks HTTP/1.1, and no test here calls the real API. I do not know what number the
Claude API allows.

**The budget is a soft cap.** It is checked before the provider is called, when the
cost of the new call is not known yet. A project can go over its budget by the cost of
the calls that were in flight when it reached it.

**Costs are estimates.** They are worked out from list prices and from the usage of
the attempt that produced the reply. When a refused request is answered by a fallback
model, an earlier attempt the provider may also have billed is not counted. Neither is
an attempt that failed before any of its text reached the caller. Cache, batch and
other special prices are not modelled. The provider's invoice is what was really
charged.

**There is no circuit breaker.** The gateway does not remember that a provider is
down. During an outage, every request tries the failing provider first, with both
retries, before it falls back. With the default settings that adds the two waits
(1.5 seconds in total) to every request, plus up to the connect timeout (5 seconds for
Claude) for each of the three attempts when the provider cannot be reached at all.

**A fallback answer comes from a different model.** The local model is much smaller
than the primary one, so the quality of an answer can drop without an error. Check
the `provider` field of the reply if that matters to the caller.

**Rate limits depend on Redis.** By default, when Redis cannot be reached, requests
are let through and an error is logged, so only the budget limits spending during a
Redis outage. Set `llmux.rate-limit.on-redis-failure=deny` to refuse chat requests
instead.
