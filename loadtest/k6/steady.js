// A fixed number of callers, each sending the next request as soon as the last one is
// answered ("closed loop"). Used for latency, throughput and calls in flight.
//
//   NAME       the name of the result file
//   TARGET     "gateway": POST /v1/chat on the gateway; "direct": straight to the fake provider
//   VUS        how many callers
//   DELAY_MS   how long the fake provider waits before each answer
//   WARMUP_S   seconds of load that are thrown away, so that the JVM's compiler has done its work
//   MEASURE_S  seconds of load that are measured
//   WHEN_FULL  "wait" for a step with more callers than the gateway takes calls at once.
//              A caller that is refused with 503 because the gateway is full then waits
//              as long as Retry-After says plus a random part of a second, which is what
//              the README tells callers to do, and sends again. Answers and refusals
//              are counted apart. Left out, a refusal is a failed request like any other.
//   CAP        with WHEN_FULL: how many calls the gateway takes at once. Only written
//              to the result file, as what the provider's count is expected to be.
import { check, sleep } from 'k6';
import exec from 'k6/execution';
import { Counter, Gauge, Trend } from 'k6/metrics';
import * as lib from './lib.js';

const NAME = __ENV.NAME;
const TARGET = __ENV.TARGET;
const VUS = Number(__ENV.VUS);
const DELAY_MS = Number(__ENV.DELAY_MS || 0);
const WARMUP_S = Number(__ENV.WARMUP_S);
const MEASURE_S = Number(__ENV.MEASURE_S);
const WAIT_WHEN_FULL = __ENV.WHEN_FULL === 'wait';
const CAP = Number(__ENV.CAP || 0);
// Long enough for the last warm-up requests to finish before measuring starts.
const GAP_S = 5;

export const options = {
  scenarios: {
    warmup: { executor: 'constant-vus', vus: VUS, duration: `${WARMUP_S}s`, gracefulStop: `${GAP_S}s`, exec: 'call' },
    measure: {
      executor: 'constant-vus',
      vus: VUS,
      duration: `${MEASURE_S}s`,
      startTime: `${WARMUP_S + GAP_S}s`,
      gracefulStop: '30s',
      exec: 'call',
    },
  },
  // These "thresholds" can never fail. Naming a metric with a tag here is how k6 is
  // told to report that slice of it: only the requests of the measured part.
  thresholds: {
    'http_req_duration{scenario:measure}': ['max>=0'],
    'http_reqs{scenario:measure}': ['count>=0'],
    'checks{scenario:measure}': ['rate>=0'],
  },
  summaryTrendStats: lib.TREND_STATS,
};

// The measured part cut in two, to see whether requests get slower while it runs.
const firstHalf = new Trend('measure_first_half_duration', true);
const secondHalf = new Trend('measure_second_half_duration', true);
const fakeRequests = new Gauge('fake_requests');
const fakeMaxInFlight = new Gauge('fake_max_in_flight');
// Only for a step whose callers wait when the gateway is full, and only of its measured
// part. In such a step k6's own request counts and times mix answers with refusals.
const full = WAIT_WHEN_FULL ? {
  answered: new Counter('full_answered'),
  refused: new Counter('full_refused'),
  noRetryAfter: new Counter('full_refused_without_retry_after'),
  other: new Counter('full_other'),
  answeredDuration: new Trend('full_answered_duration', true),
  refusedDuration: new Trend('full_refused_duration', true),
} : null;

export function setup() {
  lib.prepareFake(DELAY_MS);
  if (TARGET !== 'gateway') {
    return {};
  }
  const key = lib.createProject(NAME, lib.NO_LIMITS);
  lib.proveTheGatewayTalksToTheFake(key);
  return { key };
}

export function call(data) {
  const response = (TARGET === 'gateway') ? lib.chat(data.key) : lib.direct();
  if (WAIT_WHEN_FULL) {
    answeredOrRefused(response);
    return;
  }
  check(response, { 'answered by the fake provider': lib.fromTheFake });
  if (exec.scenario.name === 'measure') {
    const sinceStartMs = Date.now() - exec.scenario.startTime;
    ((sinceStartMs < MEASURE_S * 500) ? firstHalf : secondHalf).add(response.timings.duration);
  }
}

// One call of a step in which the gateway is expected to be full most of the time.
function answeredOrRefused(response) {
  const answered = lib.fromTheFake(response);
  const refused = !answered && lib.refusedAsFull(response);
  const retryAfter = response.headers['Retry-After'];
  check(response, { 'answered by the fake provider, or refused because the gateway is full': () => answered || refused });
  if (exec.scenario.name === 'measure') {
    // Every counter gets a 0 or a 1, so that one that stays at zero is in the result file too.
    full.answered.add(answered ? 1 : 0);
    full.refused.add(refused ? 1 : 0);
    full.noRetryAfter.add((refused && !retryAfter) ? 1 : 0);
    full.other.add((answered || refused) ? 0 : 1);
    if (answered) {
      const sinceStartMs = Date.now() - exec.scenario.startTime;
      ((sinceStartMs < MEASURE_S * 500) ? firstHalf : secondHalf).add(response.timings.duration);
      full.answeredDuration.add(response.timings.duration);
    }
    else if (refused) {
      full.refusedDuration.add(response.timings.duration);
    }
  }
  if (!answered) {
    // Retry-After is a whole number of seconds. Without the header, a second: a caller
    // must never come straight back.
    sleep((Number(retryAfter) || 1) + Math.random());
  }
}

export function teardown() {
  const stats = lib.fakeStats();
  fakeRequests.add(stats.requests);
  fakeMaxInFlight.add(stats.maxInFlight);
}

export function handleSummary(data) {
  const config = { target: TARGET, callers: VUS, fakeDelayMs: DELAY_MS, warmupSeconds: WARMUP_S, measuredSeconds: MEASURE_S };
  if (WAIT_WHEN_FULL) {
    config.whenFull = 'wait';
    config.cap = CAP;
  }
  return lib.resultFile(NAME, config, data);
}
