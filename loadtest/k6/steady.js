// A fixed number of callers, each sending the next request as soon as the last one is
// answered ("closed loop"). Used for latency, throughput and calls in flight.
//
//   NAME       the name of the result file
//   TARGET     "gateway": POST /v1/chat on the gateway; "direct": straight to the fake provider
//   VUS        how many callers
//   DELAY_MS   how long the fake provider waits before each answer
//   WARMUP_S   seconds of load that are thrown away, so that the JVM's compiler has done its work
//   MEASURE_S  seconds of load that are measured
import { check } from 'k6';
import exec from 'k6/execution';
import { Gauge, Trend } from 'k6/metrics';
import * as lib from './lib.js';

const NAME = __ENV.NAME;
const TARGET = __ENV.TARGET;
const VUS = Number(__ENV.VUS);
const DELAY_MS = Number(__ENV.DELAY_MS || 0);
const WARMUP_S = Number(__ENV.WARMUP_S);
const MEASURE_S = Number(__ENV.MEASURE_S);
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
  check(response, { 'answered by the fake provider': lib.fromTheFake });
  if (exec.scenario.name === 'measure') {
    const sinceStartMs = Date.now() - exec.scenario.startTime;
    ((sinceStartMs < MEASURE_S * 500) ? firstHalf : secondHalf).add(response.timings.duration);
  }
}

export function teardown() {
  const stats = lib.fakeStats();
  fakeRequests.add(stats.requests);
  fakeMaxInFlight.add(stats.maxInFlight);
}

export function handleSummary(data) {
  const config = { target: TARGET, callers: VUS, fakeDelayMs: DELAY_MS, warmupSeconds: WARMUP_S, measuredSeconds: MEASURE_S };
  return lib.resultFile(NAME, config, data);
}
