// Redirect load test (k6). Run with: docker compose --profile loadtest run --rm k6
//   SCENARIO=hot    (default) one viral link: every request hits the same code
//   SCENARIO=spread 500 links, picked at random
// At the end it prints how the app's lookups were answered (links.lookup by source),
// read from the actuator, so you can see the in-process cache absorbing a hot key.
import http from 'k6/http';
import { check } from 'k6';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const SCENARIO = __ENV.SCENARIO || 'hot';
const RATE = Number(__ENV.RATE || 2000);          // requests per second
const DURATION = __ENV.DURATION || '30s';
const AUTH = { headers: { Authorization: 'Bearer demo-key-42', 'Content-Type': 'application/json' } };

export const options = {
  maxRedirects: 0,                                   // the 301 itself is the answer we measure
  scenarios: {
    redirects: {
      executor: 'constant-arrival-rate',
      rate: RATE, timeUnit: '1s', duration: DURATION,
      preAllocatedVUs: 100, maxVUs: 400,
    },
  },
  thresholds: { checks: ['rate>0.999'] },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

function lookups() {
  const out = {};
  for (const source of ['filter', 'local', 'redis', 'db', 'miss']) {
    const r = http.get(`${BASE}/actuator/metrics/links.lookup?tag=source:${source}`);
    out[source] = r.status === 200 ? r.json().measurements[0].value : 0;
  }
  return out;
}

export function setup() {
  const n = SCENARIO === 'spread' ? 500 : 1;
  const items = [];
  for (let i = 0; i < n; i++) items.push({ long_url: `https://shop.example.com/sale/winter?item=${i}&run=${Date.now()}` });
  const r = http.post(`${BASE}/v1/links:batch`, JSON.stringify({ links: items }), AUTH);
  const codes = r.json().results.filter((x) => x.status === 201).map((x) => x.link.code);
  if (codes.length !== n) throw new Error(`created ${codes.length} of ${n} links: ${r.body}`);
  return { codes, before: lookups() };
}

export default function (data) {
  const code = data.codes[Math.floor(Math.random() * data.codes.length)];
  const r = http.get(`${BASE}/${code}`, { tags: { name: 'GET /{code}' } });
  check(r, { '301': (res) => res.status === 301 });
}

export function teardown(data) {
  const after = lookups();
  const delta = {};
  for (const k of Object.keys(after)) delta[k] = Math.round(after[k] - data.before[k]);
  console.log(`scenario=${SCENARIO} links=${data.codes.length} lookups answered by: ${JSON.stringify(delta)}`);
}
