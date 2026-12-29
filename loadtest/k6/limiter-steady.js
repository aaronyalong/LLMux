// The rate limiter under steady pressure. One project is sent requests at a fixed rate,
// well above its limit, whether or not earlier ones were answered ("open loop"). A second
// project sends slowly at the same time and must not be affected by the first.
//
//   NAME        the name of the result file
//   DURATION_S  how long both projects send
//   RATE        requests per second for the first project
import { Counter, Gauge, Trend } from 'k6/metrics';
import * as lib from './lib.js';

const NAME = __ENV.NAME;
const DURATION_S = Number(__ENV.DURATION_S);
const RATE = Number(__ENV.RATE);

export const options = {
  scenarios: {
    hammer: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: `${DURATION_S}s`,
      preAllocatedVUs: 20,
      maxVUs: 50,
      exec: 'hammer',
    },
    // One request every 3 seconds: below the refill rate of one every 2 seconds.
    neighbour: {
      executor: 'constant-arrival-rate',
      rate: 1,
      timeUnit: '3s',
      duration: `${DURATION_S}s`,
      preAllocatedVUs: 5,
      exec: 'neighbour',
    },
  },
  summaryTrendStats: lib.TREND_STATS,
};

const hammerAllowed = new Counter('hammer_allowed');
const hammerLimited = new Counter('hammer_limited');
const hammerOther = new Counter('hammer_other');
const noRetryAfter = new Counter('hammer_limited_without_retry_after');
const neighbourAllowed = new Counter('neighbour_allowed');
const neighbourRefused = new Counter('neighbour_refused');
const allowedDuration = new Trend('allowed_duration', true);
const limitedDuration = new Trend('limited_duration', true);
const fakeRequests = new Gauge('fake_requests');

export function setup() {
  lib.prepareFake(0);
  // Two new projects with the default limits: a burst of 10, then 30 a minute.
  return { hammerKey: lib.createProject(`${NAME}-hammer`), neighbourKey: lib.createProject(`${NAME}-neighbour`) };
}

export function hammer(data) {
  const response = lib.chat(data.hammerKey);
  const passed = lib.fromTheFake(response);
  const refused = !passed && response.status === 429;
  // Every counter gets a 0 or a 1, so that one that stays at zero is in the result file too.
  hammerAllowed.add(passed ? 1 : 0);
  hammerLimited.add(refused ? 1 : 0);
  hammerOther.add((passed || refused) ? 0 : 1);
  noRetryAfter.add((refused && !response.headers['Retry-After']) ? 1 : 0);
  if (passed) {
    allowedDuration.add(response.timings.duration);
  }
  else if (refused) {
    limitedDuration.add(response.timings.duration);
  }
}

export function neighbour(data) {
  const passed = lib.fromTheFake(lib.chat(data.neighbourKey));
  neighbourAllowed.add(passed ? 1 : 0);
  neighbourRefused.add(passed ? 0 : 1);
}

export function teardown() {
  fakeRequests.add(lib.fakeStats().requests);
}

export function handleSummary(data) {
  const config = { seconds: DURATION_S, requestsPerSecond: RATE, bucket: 10, refillPerMinute: 30, neighbourEverySeconds: 3 };
  return lib.resultFile(NAME, config, data);
}
