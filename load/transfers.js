// k6 load test for the ledger. run through load/run.sh, or directly:
//   k6 run -e BASE=http://localhost:8080 -e MODE=spread load/transfers.js
//
// MODE=spread  transfers between random customers, the normal case
// MODE=hot     everyone pays one merchant, the worst case for row locks
// SHARDS=16    give that merchant 16 balance shards
//
// 10% of requests are retries of an earlier key, like a client that timed out.
// every acknowledged transfer id is logged so chaos.sh can check it survived.
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const BASE = __ENV.BASE || 'http://localhost:8080';
const KEY = __ENV.KEY; // tenant api key, run.sh and chaos.sh make one
const MODE = __ENV.MODE || 'spread';
const RATE = parseInt(__ENV.RATE || '300');
const DURATION = __ENV.DURATION || '60s';
const ACCOUNTS = 50;
const LOG_ACKS = __ENV.LOG_ACKS === '1';

const refused = new Counter('transfers_refused');
const replayed = new Counter('transfers_replayed');

export const options = {
  scenarios: {
    transfers: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: 50,
      maxVUs: 400,
    },
  },
  thresholds: {
    // a 5xx or a timeout is a failure. 422 (not enough money) is the ledger working
    'http_req_failed{expected:false}': ['rate<0.01'],
  },
  summaryTrendStats: ['avg', 'p(50)', 'p(90)', 'p(99)', 'max'],
};

const json = { headers: { 'Content-Type': 'application/json', 'Authorization': `Bearer ${KEY}` } };

function post(path, body, key) {
  const params = { headers: { 'Content-Type': 'application/json', 'Authorization': `Bearer ${KEY}`, 'Idempotency-Key': key },
                   timeout: '10s',
                   responseCallback: http.expectedStatuses(200, 201, 422) };
  return http.post(`${BASE}${path}`, JSON.stringify(body), params);
}

export function setup() {
  const open = (name, type, shards = 0) =>
    http.post(`${BASE}/accounts`, JSON.stringify({ name, currency: 'USD', type, shards }), json).json('id');
  const bank = open('load bank', 'SYSTEM');
  const merchant = open('merchant', 'CUSTOMER', parseInt(__ENV.SHARDS || '0'));
  const customers = [];
  for (let i = 0; i < ACCOUNTS; i++) {
    const id = open(`customer ${i}`, 'CUSTOMER');
    post('/transfers', { from: bank, to: id, amount: 10_000_000, currency: 'USD' }, `fund-${id}`);
    customers.push(id);
  }
  return { customers, merchant, run: Date.now() };
}

const recent = [];

export default function (data) {
  const c = data.customers;
  let key, body;
  if (recent.length > 0 && Math.random() < 0.1) {
    ({ key, body } = recent[Math.floor(Math.random() * recent.length)]);
  } else {
    const from = c[Math.floor(Math.random() * c.length)];
    let to = MODE === 'hot' ? data.merchant : c[Math.floor(Math.random() * c.length)];
    if (to === from) to = data.merchant;
    body = { from, to, amount: 1 + Math.floor(Math.random() * 5_000), currency: 'USD' };
    key = `${data.run}-${__VU}-${__ITER}`;
    recent.push({ key, body });
    if (recent.length > 200) recent.shift();
  }

  const res = post('/transfers', body, key);
  check(res, { 'answered': (r) => r.status === 201 || r.status === 422 });
  if (res.status === 422) refused.add(1);
  if (res.headers['Idempotent-Replayed'] === 'true') replayed.add(1);
  if (LOG_ACKS && res.status === 201) console.log(`ACK ${res.json('id')}`);
}
