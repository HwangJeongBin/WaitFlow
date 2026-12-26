import http from 'k6/http';
import exec from 'k6/execution';
import { check, sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';

const baseUrl = __ENV.BASE_URL || 'http://host.docker.internal:8080';
const slotId = __ENV.SLOT_ID || '1';
const normalVus = Number(__ENV.NORMAL_VUS || '50');
const spikeVus = Number(__ENV.SPIKE_VUS || '100');
const userIdBase = Number(__ENV.USER_ID_BASE || '1000');
const demoUserPassword = __ENV.WAITFLOW_DEMO_USER_PASSWORD || '';
const expectSingleWinner = (__ENV.EXPECT_SINGLE_WINNER || 'true') === 'true';

if (spikeVus < 1 || spikeVus > 500) {
  throw new Error('SPIKE_VUS must be between 1 and 500');
}
if (!demoUserPassword) {
  throw new Error('WAITFLOW_DEMO_USER_PASSWORD is required to sign in load test users');
}

const invalidReadResponses = new Rate('invalid_slot_read_responses');
const slotReadRequests = new Counter('slot_read_requests');
const slotReadDuration = new Trend('slot_read_duration', true);
const reservationRequests = new Counter('reservation_requests');
const reservationDuration = new Trend('reservation_duration', true);
const successfulReservations = new Counter('successful_reservations');
const reservationConflicts = new Counter('reservation_conflicts');
const unexpectedReservationResponses = new Counter(
  'unexpected_reservation_responses',
);

const reservationSuccessThreshold = expectSingleWinner ? 'count==1' : 'count>=1';

export const options = {
  discardResponseBodies: true,
  setupTimeout: '5m',
  scenarios: {
    slot_reads: {
      executor: 'ramping-vus',
      startVUs: 0,
      stages: [
        { duration: '5s', target: normalVus },
        { duration: '10s', target: normalVus },
        { duration: '3s', target: normalVus },
        { duration: '10s', target: 10 },
        { duration: '5s', target: 0 },
      ],
      gracefulRampDown: '3s',
      exec: 'readSlot',
    },
    reservation_spike: {
      executor: 'per-vu-iterations',
      vus: spikeVus,
      iterations: 1,
      startTime: '15s',
      maxDuration: '3s',
      exec: 'reserveSlot',
    },
  },
  thresholds: {
    'http_req_failed{scenario:slot_reads}': ['rate<0.01'],
    'http_req_failed{scenario:reservation_spike}': ['rate<0.01'],
    invalid_slot_read_responses: ['rate<0.01'],
    successful_reservations: [reservationSuccessThreshold],
    unexpected_reservation_responses: ['count==0'],
  },
  summaryTrendStats: ['avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  const response = http.get(`${baseUrl}/api/v1/slots/${slotId}`, {
    tags: { endpoint: 'get_slot', warmup: 'true' },
    responseType: 'text',
  });
  const available = check(response, {
    'target slot is available': (result) =>
      result.status === 200 && JSON.parse(result.body).available === true,
  });
  if (!available) {
    throw new Error(
      `Target slot must be reset before the spike test; status=${response.status}`,
    );
  }

  const sessions = [];
  for (let index = 0; index < spikeVus; index += 1) {
    sessions.push(signIn(`user${userIdBase + index}`));
  }
  return { sessions };
}

function signIn(username) {
  const jar = new http.CookieJar();
  const params = { jar, tags: { endpoint: 'sign_in', warmup: 'true' } };
  http.get(`${baseUrl}/api/v1/auth/csrf`, params);
  const response = http.post(
    `${baseUrl}/api/v1/auth/login`,
    JSON.stringify({ username, password: demoUserPassword }),
    {
      ...params,
      headers: {
        'Content-Type': 'application/json',
        'X-XSRF-TOKEN': cookieValue(jar, 'XSRF-TOKEN'),
      },
    },
  );
  if (response.status !== 200) {
    throw new Error(`Load test user ${username} could not sign in; status=${response.status}`);
  }
  // 로그인하면 세션 ID와 CSRF 토큰이 모두 바뀌므로 응답 뒤의 값을 쓴다.
  return {
    session: cookieValue(jar, 'WAITFLOW_SESSION'),
    csrfToken: cookieValue(jar, 'XSRF-TOKEN'),
  };
}

function cookieValue(jar, name) {
  const values = jar.cookiesForURL(`${baseUrl}/`)[name];
  return values && values.length > 0 ? values[0] : '';
}

export function readSlot() {
  const response = http.get(`${baseUrl}/api/v1/slots/${slotId}`, {
    tags: { endpoint: 'get_slot', phase: 'normal' },
  });
  const valid = check(response, {
    'slot lookup returns 200': (result) => result.status === 200,
  });
  slotReadRequests.add(1);
  slotReadDuration.add(response.timings.duration);
  invalidReadResponses.add(!valid);
  sleep(1);
}

export function reserveSlot(data) {
  const { session, csrfToken } = data.sessions[exec.scenario.iterationInTest];
  const response = http.post(
    `${baseUrl}/api/v1/slots/${slotId}/reservations`,
    null,
    {
      headers: { 'X-XSRF-TOKEN': csrfToken },
      cookies: { WAITFLOW_SESSION: session, 'XSRF-TOKEN': csrfToken },
      tags: { endpoint: 'create_reservation', phase: 'spike' },
      responseCallback: http.expectedStatuses(201, 409),
    },
  );

  const succeeded = response.status === 201;
  const conflicted = response.status === 409;
  const expected = succeeded || conflicted;

  reservationRequests.add(1);
  reservationDuration.add(response.timings.duration);
  successfulReservations.add(succeeded ? 1 : 0);
  reservationConflicts.add(conflicted ? 1 : 0);
  unexpectedReservationResponses.add(expected ? 0 : 1);

  check(response, {
    'reservation returns 201 or 409': () => expected,
  });
}
