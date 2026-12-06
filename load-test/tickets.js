// k6 load test for printing-service's POST /tickets.
//
// Run (from the repo root, with the stack up via `docker compose up --build -d`):
//   docker compose --profile loadtest run --rm k6
//
// A 409 Conflict is a normal business outcome (the machine is out of
// toner/paper until resupply-service refills it), so both 200 and 409 count
// as successful responses; anything else (5xx, timeouts) is an error.
import http from 'k6/http';
import { check } from 'k6';
import { Counter, Trend } from 'k6/metrics';
import { textSummary } from 'https://jslib.k6.io/k6-summary/0.1.0/index.js';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8081';
const TYPES = ['ECONOMY', 'BUSINESS', 'FIRST_CLASS', 'VIP_PREMIUM'];

const printed = new Counter('tickets_printed');
const rejected = new Counter('tickets_rejected_409');
const printedLatency = new Trend('latency_printed_200', true);
const rejectedLatency = new Trend('latency_rejected_409', true);

http.setResponseCallback(http.expectedStatuses(200, 409));

export const options = {
  scenarios: {
    tickets: {
      executor: 'ramping-vus',
      startVUs: 0,
      stages: [
        { duration: '15s', target: Number(__ENV.VUS || 50) }, // ramp up
        { duration: __ENV.DURATION || '60s', target: Number(__ENV.VUS || 50) }, // steady state
        { duration: '5s', target: 0 }, // ramp down
      ],
      gracefulRampDown: '5s',
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'], // <1% of requests outside 200/409
    http_req_duration: ['p(95)<250'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export default function () {
  const type = TYPES[Math.floor(Math.random() * TYPES.length)];
  const res = http.post(`${BASE_URL}/tickets?type=${type}`, null, { tags: { name: 'POST /tickets' } });

  check(res, { 'status is 200 or 409': (r) => r.status === 200 || r.status === 409 });
  if (res.status === 200) {
    printed.add(1);
    printedLatency.add(res.timings.duration);
  } else if (res.status === 409) {
    rejected.add(1);
    rejectedLatency.add(res.timings.duration);
  }
}

export function handleSummary(data) {
  const outDir = __ENV.RESULTS_DIR || '/scripts/results';
  return {
    stdout: textSummary(data, { indent: ' ', enableColors: false }),
    [`${outDir}/summary.json`]: JSON.stringify(data, null, 2),
    [`${outDir}/summary.txt`]: textSummary(data, { indent: ' ', enableColors: false }),
  };
}
