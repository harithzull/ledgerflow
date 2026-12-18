import http from 'k6/http';
import { check, sleep } from 'k6';

export const options = {
  scenarios: {
    bidirectional_transfers: {
      executor: 'ramping-vus',
      startVUs: 2,
      stages: [
        { duration: '10s', target: 15 },
        { duration: '20s', target: 30 },
        { duration: '10s', target: 0 },
      ],
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<150'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

export function setup() {
  const res = http.get(`${BASE_URL}/api/v1/accounts`);
  const accounts = res.json();
  const dealer = accounts.find((a) => a.code === 'MERCHANT-PERODUA-DEALER');
  const retail = accounts.find((a) => a.code === 'MERCHANT-KL-RETAIL');
  const fees = accounts.find((a) => a.code === 'FEE-REVENUE-MYR');
  return { dealerId: dealer.id, retailId: retail.id, feeId: fees.id };
}

export default function (data) {
  const forward = __ITER % 2 === 0;
  const key = `k6-vu${__VU}-iter${__ITER}`;

  const payload = JSON.stringify({
    sourceAccountId: forward ? data.dealerId : data.retailId,
    destinationAccountId: forward ? data.retailId : data.dealerId,
    amountMinor: 500, // RM 5.00
    feeMinor: 10,     // RM 0.10
    feeAccountId: data.feeId,
    currency: 'MYR',
    description: `k6 load test transfer ${key}`,
  });

  const params = {
    headers: {
      'Content-Type': 'application/json',
      'Idempotency-Key': key,
    },
  };

  // Primary request
  const first = http.post(`${BASE_URL}/api/v1/transfers`, payload, params);
  check(first, {
    'transfer created (201)': (r) => r.status === 201,
  });

  // Every 5th iteration, fire an immediate duplicate network retry with the SAME Idempotency-Key
  if (__ITER % 5 === 0) {
    const retry = http.post(`${BASE_URL}/api/v1/transfers`, payload, params);
    check(retry, {
      'duplicate retry safely replayed (200)': (r) => r.status === 200,
      'replay header set': (r) => r.headers['X-Idempotency-Replayed'] === 'true',
    });
  }

  sleep(0.05);
}

export function teardown() {
  const audit = http.get(`${BASE_URL}/api/v1/audit/trial-balance`).json();
  check(audit, {
    'POST-LOAD TRIAL BALANCE IS STRICTLY BALANCED': (a) => a.balanced === true,
    'POST-LOAD DRIFT IS ZERO': (a) => a.trialBalanceDriftMinor === 0 && a.accountingEquationDriftMinor === 0,
  });
}
