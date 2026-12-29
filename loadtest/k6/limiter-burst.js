// The rate limiter under a burst: many requests at the same moment at a project whose
// bucket holds 10. Exactly 10 may pass, however the requests race each other.
//
//   NAME      the name of the result file
//   REQUESTS  how many requests are sent at once
import { Counter, Gauge } from 'k6/metrics';
import * as lib from './lib.js';

const NAME = __ENV.NAME;
const REQUESTS = Number(__ENV.REQUESTS);

export const options = {
  scenarios: {
    // Every caller sends one request, and all callers start together.
    burst: { executor: 'per-vu-iterations', vus: REQUESTS, iterations: 1, maxDuration: '30s' },
  },
  summaryTrendStats: lib.TREND_STATS,
};

const allowed = new Counter('burst_allowed');
const limited = new Counter('burst_limited');
const other = new Counter('burst_other');
const noRetryAfter = new Counter('burst_limited_without_retry_after');
const fakeRequests = new Gauge('fake_requests');

export function setup() {
  lib.prepareFake(0);
  // A new project with the default limits: its bucket is full and nobody has used it.
  // No trial call here, because that would take one of the 10.
  return { key: lib.createProject(NAME) };
}

export default function (data) {
  const response = lib.chat(data.key);
  const passed = lib.fromTheFake(response);
  const refused = !passed && response.status === 429;
  // Every counter gets a 0 or a 1, so that one that stays at zero is in the result file too.
  allowed.add(passed ? 1 : 0);
  limited.add(refused ? 1 : 0);
  other.add((passed || refused) ? 0 : 1);
  noRetryAfter.add((refused && !response.headers['Retry-After']) ? 1 : 0);
}

export function teardown() {
  fakeRequests.add(lib.fakeStats().requests);
}

export function handleSummary(data) {
  return lib.resultFile(NAME, { requestsAtOnce: REQUESTS, bucket: 10 }, data);
}
