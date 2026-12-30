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
  `401`, `402`, `429` and so on. Once the stream has started the status is already `200`, so a
  later failure can only be told as an `error` event. Its `status` field is the status
  the failure would have had.
- Retries and fallback happen only until the first text has been sent. After that a
  failure ends the stream with an `error` event. The gateway does not start over with
  another provider, because the caller already holds part of the first answer.
- Only the reply is streamed, not the model's reasoning, so there can be a pause before
  the first `delta`.
- One stream is one request for the rate limit. Its usage is logged when it ends.
- When the caller closes the connection, the gateway stops the provider call. It
  notices this when it next has text to send.

Without `"stream": true` nothing changes: the reply is one JSON object.

## Limits and budgets

| Setting | Default | Property |
|---|---|---|
| Burst of requests per project | 10 | `llmux.rate-limit.burst` |
| Refill rate per project | 30 per minute | `llmux.rate-limit.requests-per-minute` |
| Monthly budget per project | $5.00 | `llmux.budget.default-monthly-usd` |

A project can be given its own values with `PUT /admin/projects/{id}/limits`.

Over the rate limit, a request gets `429` with a `Retry-After` header. Over the budget,
it gets `402`. The budget month is the calendar month in UTC.

The cost of a call is its token counts multiplied by the prices under
`llmux.pricing.models` in `application.properties`. A model that has no price there is
charged at the highest price in the table.

A call answered by a provider under `llmux.pricing.free-providers` costs $0. It is
still logged with its tokens, and it still counts against the rate limit. A project
that is over its budget gets `402` for every chat call. It is not served by the free
provider instead.

## Load test

`loadtest/` holds a load test that one command repeats. It never calls a real provider.

```bash
./loadtest/run.sh           # three full runs, about an hour; rewrites the table below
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
  its next request as soon as the last one is answered.
- Every run starts with an empty database and an empty Redis, and creates its projects
  and keys through the admin endpoints. Each step is 30 seconds of load that is thrown
  away, then 60 seconds that are measured.
- The containers have CPU limits, so that the test does not measure how many cores this
  laptop has: 2 CPUs for the gateway, 2 for PostgreSQL, 1 for Redis, 4 each for the fake
  provider and k6.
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
Measured 2026-12-30 on AMD Ryzen 7 PRO 8840U w/ Radeon 780M Graphics, 16 logical CPUs, 30 GiB, with everything on that one machine. Commit 9fb5545, sources unchanged since that commit. The gateway's container had 2 CPUs and 1 GB. 3 runs from an empty database; each number is from 60 seconds of load after 30 seconds of warm-up. A cell shows the median of the runs, with the lowest and highest run in brackets.

**Latency and throughput.** The fake provider answers at once. Each caller sends its next request as soon as the last one is answered.

| Callers | Path | Requests/s | p50 ms | p95 ms | p99 ms |
|---|---|---|---|---|---|
| 1 | straight to the fake provider | 5,765 (5,725 to 5,854) | 0.09 (0.09 to 0.09) | 0.15 (0.15 to 0.16) | 0.20 (0.20 to 0.20) |
| 1 | through the gateway | 283 (280 to 288) | 3.24 (3.19 to 3.29) | 4.78 (4.69 to 4.81) | 5.60 (5.47 to 5.66) |
| 4 | straight to the fake provider | 17,669 (17,599 to 18,040) | 0.13 (0.12 to 0.13) | 0.21 (0.20 to 0.21) | 0.31 (0.30 to 0.31) |
| 4 | through the gateway | 1,016 (999 to 1,035) | 3.03 (2.99 to 3.06) | 6.15 (6.09 to 6.21) | 19.49 (17.30 to 19.89) |
| 16 | straight to the fake provider | 24,626 (24,311 to 24,636) | 0.45 (0.45 to 0.46) | 1.32 (1.32 to 1.33) | 2.02 (2.01 to 2.04) |
| 16 | through the gateway | 887 (877 to 901) | 8.28 (8.21 to 8.36) | 63.21 (62.66 to 63.74) | 74.10 (73.45 to 74.76) |
| 64 | straight to the fake provider | 22,704 (22,499 to 22,997) | 1.96 (1.93 to 1.97) | 7.50 (7.43 to 7.62) | 11.16 (11.10 to 11.40) |
| 64 | through the gateway | 850 (845 to 875) | 83.20 (81.77 to 83.62) | 110.84 (108.10 to 111.65) | 166.60 (161.23 to 167.90) |

**What the gateway adds to one request**: the row "through the gateway" minus the row "straight to the fake provider", worked out for each run.

| Callers | p50 ms | p95 ms | p99 ms |
|---|---|---|---|
| 1 | 3.15 (3.10 to 3.20) | 4.63 (4.54 to 4.65) | 5.40 (5.27 to 5.46) |
| 16 | 7.82 (7.76 to 7.91) | 61.88 (61.34 to 62.42) | 72.08 (71.42 to 72.75) |

**Where throughput stops.** How much of their 2 CPUs each the gateway and the database used in the middle half of the measured time, from the kernel's accounting for their containers. "Paused" is the share of 100 ms periods in which a container was stopped because it had used up its 2 CPUs. Each step uses a new project, whose usage log starts empty and grows with every request; the two p50 columns split the measured time in half.

| Callers | Requests/s | Gateway CPUs | Gateway paused | Database CPUs | Database paused | p50 ms, first half | p50 ms, second half | Failed requests, per run |
|---|---|---|---|---|---|---|---|---|
| 1 | 283 (280 to 288) | 0.90 (0.88 to 0.92) | 0 (0 to 0) % | 0.21 (0.21 to 0.21) | 0 (0 to 0) % | 3.64 (3.54 to 3.68) | 2.95 (2.92 to 3.02) | 0, 0, 0 |
| 4 | 1,016 (999 to 1,035) | 2.00 (2.00 to 2.00) | 100 (100 to 100) % | 0.80 (0.80 to 0.80) | 0 (0 to 0) % | 3.04 (3.01 to 3.07) | 3.02 (2.97 to 3.04) | 0, 0, 0 |
| 16 | 887 (877 to 901) | 2.00 (2.00 to 2.00) | 100 (100 to 100) % | 1.03 (1.03 to 1.03) | 0 (0 to 0) % | 8.22 (8.19 to 8.42) | 8.29 (8.22 to 8.33) | 0, 0, 0 |
| 64 | 850 (845 to 875) | 2.00 (2.00 to 2.00) | 100 (99 to 100) % | 0.98 (0.98 to 0.99) | 0 (0 to 0) % | 83.47 (81.77 to 83.68) | 82.92 (81.77 to 83.53) | 0, 0, 0 |

**Calls in flight.** The fake provider takes 2 seconds to answer and 300 callers wait at the same time.

| Path | Requests/s | p50 ms | p95 ms | Most calls at the provider at once, per run | Failed requests, per run |
|---|---|---|---|---|---|
| straight to the fake provider | 150 (150 to 150) | 2,000 (2,000 to 2,000) | 2,003 (2,003 to 2,004) | 300, 300, 300 | 0, 0, 0 |
| through the gateway | 102 (102 to 102) | 2,413 (2,316 to 2,541) | 3,968 (3,962 to 3,999) | 200, 200, 200 | 0, 0, 0 |

**Rate limiter.** A new project each time, with the default limits: a bucket of 10 requests, refilled at 30 a minute. These are counts, so every run is shown.

| Check | Expected | Counted, per run |
|---|---|---|
| 50 requests at the same moment: answered | 10 | 10, 10, 10 |
| refused with 429 | 40 | 40, 40, 40 |
| answered in any other way | 0 | 0, 0, 0 |
| requests that reached the provider | 10 | 10, 10, 10 |
| 5 requests a second for 60 s: sent | 300, give or take 1 | 301, 301, 300 |
| answered | 40, give or take 1 | 40, 40, 39 |
| refused with 429 | the rest | 261, 261, 261 |
| answered in any other way | 0 | 0, 0, 0 |
| 429 answers without a Retry-After header | 0 | 0, 0, 0 |
| requests k6 could not send on time | 0 | 0, 0, 0 |
| a second project sending every 3 s meanwhile: answered | all | 21, 21, 20 |
| that second project: refused | 0 | 0, 0, 0 |
| requests that reached the provider, both projects | the two "answered" rows added | 61, 61, 59 |

Time to answer a refused request (429): p50 2.13 (2.09 to 2.38) ms, p95 2.67 (2.66 to 3.72) ms.

Source: the files in `loadtest/results/2026-12-30-9fb5545/`.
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

<!-- loadtest-comparison:start (written by loadtest/report.py; do not edit by hand) -->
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
<!-- loadtest-comparison:end -->

### What this run shows

This is my reading of the run of 2026-12-30 (commit `9fb5545`), next to the run before
it.

- **The rate limiter holds under load.** In every run the counts are the expected ones.
  A refused request never reaches the provider, a second project is not affected by the
  one being refused, and every `429` carries `Retry-After`.
- **One caller at a time, the gateway adds about 3 milliseconds** (the first row of
  "What the gateway adds"). In that time it checks the key, the rate limit and the
  budget, and writes the usage row and the total.
- **From 4 callers up, the gateway answers about three times as many requests per
  second as before** (the first before/after table). The machine itself was somewhat
  slower during the second run: the control rows, which do not pass through the
  gateway, are lower.
- **Requests no longer get slower as a project's usage log grows.** The second half of
  each measured minute is as fast as the first. Before, at 16 callers, it took over five
  times as long.
- **The gateway's own CPUs are now what stops throughput, not the database.** From 4
  callers up the gateway uses all of its 2 CPUs, and the database about half of its
  own. Before, it was the other way round. More callers than 4 bring no more requests
  per second, only longer waits.
- **The waits at 16 and 64 callers are shaped by the gateway container's CPU limit.**
  Once the container has used its share of a 100 ms period it is stopped until the next
  one, and requests wait with it. A gateway with more CPUs would give other numbers;
  this test does not measure that.
- **At most 200 calls are in flight at once.** With a provider that takes 2 seconds and
  300 callers, the provider never held more than 200 calls. That is Tomcat's default
  number of request threads; the other callers wait for a free one. The running total
  did not change this. The gateway has since been switched to virtual threads, which
  removes this limit; see the note under "Known limitations".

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

**The calls-in-flight numbers of the load test are older than the gateway.** In the run
under [Load test](#load-test) at most 200 calls were in flight at once, because a call
that is not streamed held one of Tomcat's 200 request threads while the provider
worked. The gateway now gives every request a virtual thread
(`spring.threads.virtual.enabled`), and a test holds 250 calls at a provider at once.
The load test has not been rerun since, so the numbers above do not show what that
changed.

**Nothing caps the calls in flight.** With the 200 threads gone, how many calls can wait
for a provider at once is bounded by the gateway's memory and CPUs, not by a setting.
Enough callers at the same moment can therefore use up the memory the gateway has. A
project's rate limit and budget still apply to each request. A configurable cap on calls
in flight is planned as the next phase.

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
