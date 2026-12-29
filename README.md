# LLMux

A small LLM gateway built with Spring Boot. It sits between my own projects and LLM
providers, so that each project calls one place with its own API key and the gateway
takes care of the rest.

This is a personal learning project and a work in progress.

## What it does today

- Forwards `POST /v1/chat` to the Claude API and returns the reply.
- Falls back to a second provider, a local Ollama model, when Claude fails. The reply
  says which provider and model answered.
- Issues an API key per project. Keys are stored as SHA-256 hashes, shown once when
  issued, and can be revoked.
- Requires a valid key on every chat request (`Authorization: Bearer <key>`).
- Limits each project's request rate with a token bucket kept in Redis.
- Limits each project's spending with a monthly budget in US dollars.
- Logs every answered call: project, key, model, tokens, cost and duration.
- Has admin endpoints, behind an admin token, to create projects, issue and revoke
  keys, and set a project's budget and rate limit.

Not built yet: streaming responses, CI, and a load test.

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
never call the real Claude API or a real Ollama.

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
| Ollama address | `http://localhost:11434` | `llmux.ollama.base-url` |
| Ollama model | `qwen3.5:9b` | `llmux.ollama.model` |
| Ollama model reasons before answering | `false` | `llmux.ollama.think` |
| Providers that cost nothing | `ollama` | `llmux.pricing.free-providers` |

`llmux.ollama.think=true` makes the local model reason before it answers, which takes
longer. The reasoning is not part of the reply. Only a model that supports thinking
accepts `true`; with any other model Ollama rejects every request with a `400`.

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

## Known limitations

**Usage can be under-counted.** The usage row is written after the provider has
answered. If that write fails, for example because the database went down while the
call was in flight, the caller still gets the reply, and the token counts and cost go
to the error log (`Usage not saved: ...`) instead of the usage log. That call is then
missing from the project's spending and does not count against its budget. There is no
retry. The gap is limited to calls that were already in flight when the database
failed: a new request cannot start without the database, because checking its key
needs it.

**The budget is a soft cap.** It is checked before the provider is called, when the
cost of the new call is not known yet. A project can go over its budget by the cost of
the calls that were in flight when it reached it.

**Costs are estimates.** They are worked out from list prices and from the usage of
the attempt that produced the reply. When a refused request is answered by a fallback
model, an earlier attempt the provider may also have billed is not counted. Cache,
batch and other special prices are not modelled. The provider's invoice is what was
really charged.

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
