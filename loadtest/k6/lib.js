// What the three scenario scripts share: the addresses inside the load test's network,
// the calls to the gateway's admin API, and the result file every script writes.
import http from 'k6/http';
import { fail } from 'k6';

export const GATEWAY = 'http://gateway:8080';
export const FAKE = 'http://fake-provider:9000';

// The text of every answer of the fake provider (see FakeProvider.java). A reply without
// it did not come from the fake provider.
export const MARKER = 'llmux-loadtest-fake-reply';

// The price of one fake answer for a project that has a budget: 12 input and 34 output
// tokens of claude-opus-5-6. Only a comment; nothing below depends on it.

const JSON_HEADERS = { 'Content-Type': 'application/json' };
const ADMIN_HEADERS = { 'Content-Type': 'application/json', Authorization: `Bearer ${__ENV.ADMIN_TOKEN}` };

// Limits that never refuse a request in a throughput run. The checks themselves still
// run for every request: a Redis call for the rate limit, a database query for the budget.
export const NO_LIMITS = { monthlyBudgetUsd: 99999999, rateLimitBurst: 1000000, rateLimitRequestsPerMinute: 60000000 };

// Creates a project and one API key for it, through the admin API. Without "limits" the
// project has the gateway's defaults: a burst of 10, 30 requests a minute, $5 a month.
export function createProject(name, limits) {
  const created = http.post(`${GATEWAY}/admin/projects`, JSON.stringify({ name }), { headers: ADMIN_HEADERS });
  if (created.status !== 201 && created.status !== 200) {
    fail(`could not create the project ${name}: status ${created.status}`);
  }
  const id = created.json('id');
  if (limits) {
    const set = http.put(`${GATEWAY}/admin/projects/${id}/limits`, JSON.stringify(limits), { headers: ADMIN_HEADERS });
    if (set.status !== 200) {
      fail(`could not set the limits of ${name}: status ${set.status}`);
    }
  }
  const issued = http.post(`${GATEWAY}/admin/projects/${id}/keys`, null, { headers: ADMIN_HEADERS });
  if (issued.status !== 201 && issued.status !== 200) {
    fail(`could not issue a key for ${name}: status ${issued.status}`);
  }
  return issued.json('key');
}

// One chat call through the gateway.
export function chat(key) {
  return http.post(`${GATEWAY}/v1/chat`, '{"message": "Hello"}', {
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${key}` },
  });
}

// The call the gateway itself makes for a chat request, sent straight to the fake provider.
const DIRECT_BODY = JSON.stringify({
  model: 'claude-opus-5-6',
  max_tokens: 16000,
  messages: [{ role: 'user', content: 'Hello' }],
  stream: true,
});

export function direct() {
  return http.post(`${FAKE}/v1/messages`, DIRECT_BODY, { headers: JSON_HEADERS });
}

export function fromTheFake(response) {
  return response.status === 200 && response.body.includes(MARKER);
}

// Whether the gateway refused a call because as many are in flight as it allows: 503
// as problem JSON with the code "at_capacity". The gateway has other 503s; they do not count.
export function refusedAsFull(response) {
  if (response.status !== 503) {
    return false;
  }
  try {
    return response.json('code') === 'at_capacity';
  }
  catch (notJson) {
    return false;
  }
}

// Sets how long the fake provider waits before each answer, and zeroes its counters.
export function prepareFake(delayMs) {
  const set = http.post(`${FAKE}/_fake/delay?ms=${delayMs}`);
  const reset = http.post(`${FAKE}/_fake/reset`);
  if (set.status !== 200 || reset.status !== 200) {
    fail('the fake provider did not answer; is this running inside the load test network?');
  }
}

export function fakeStats() {
  return http.get(`${FAKE}/_fake/stats`).json();
}

// The safety check of a run through the gateway: one call must come back with the fake
// provider's text. Anything else stops the run before it sends load anywhere.
export function proveTheGatewayTalksToTheFake(key) {
  const response = chat(key);
  if (!fromTheFake(response)) {
    fail(`the gateway's reply did not come from the fake provider (status ${response.status}); stopping`);
  }
}

// What handleSummary returns: one JSON file in the results folder. Only the metrics are
// kept. k6's own summary object also holds what setup() returned, and that is an API key.
export function resultFile(name, config, data) {
  const result = {
    scenario: name,
    config,
    testRunDurationMs: data.state.testRunDurationMs,
    metrics: data.metrics,
  };
  return {
    [`/results/${name}.json`]: JSON.stringify(result, null, 1) + '\n',
    stdout: `${name}: done\n`,
  };
}

export const TREND_STATS = ['min', 'med', 'avg', 'p(90)', 'p(95)', 'p(99)', 'max', 'count'];
