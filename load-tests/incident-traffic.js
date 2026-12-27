// 정상 버전과 장애 버전에 똑같이 주는 부하. 경보 유지 시간을 넘도록 몇 분간 예약과 조회를 계속한다.
import http from 'k6/http';
import exec from 'k6/execution';
import { Counter, Trend } from 'k6/metrics';

const baseUrl = __ENV.BASE_URL || 'http://host.docker.internal:8080';
const password = __ENV.WAITFLOW_DEMO_USER_PASSWORD || '';
const duration = __ENV.DURATION || '6m';
const reservationRate = Number(__ENV.RESERVATION_RATE || '10');
const readRate = Number(__ENV.READ_RATE || '10');
const users = 100;
const userIdBase = 1000;

if (!password) {
  throw new Error('WAITFLOW_DEMO_USER_PASSWORD is required to sign in load test users');
}

const reservationDuration = new Trend('reservation_duration', true);
const readDuration = new Trend('slot_read_duration', true);
const responses = {};
for (const kind of ['reservation', 'read']) {
  for (const result of ['ok', 'conflict', 'server_error', 'other']) {
    responses[`${kind}_${result}`] = new Counter(`${kind}_${result}`);
  }
}

function scenario(rate, name) {
  return {
    executor: 'constant-arrival-rate',
    rate,
    timeUnit: '1s',
    duration,
    preAllocatedVUs: 50,
    maxVUs: 400,
    exec: name,
  };
}

export const options = {
  setupTimeout: '3m',
  scenarios: {
    reservations: scenario(reservationRate, 'reserve'),
    reads: scenario(readRate, 'read'),
  },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max', 'count'],
};

export function setup() {
  const slotIds = JSON.parse(http.get(`${baseUrl}/api/v1/slots`).body)
    .filter((slot) => slot.serviceName === 'Incident Load')
    .map((slot) => slot.slotId);
  if (slotIds.length === 0) {
    throw new Error('Run prepare-incident.sql first');
  }
  const sessions = [];
  for (let index = 0; index < users; index += 1) {
    sessions.push(signIn(`user${userIdBase + index}`));
  }
  return { slotIds, sessions };
}

function signIn(username) {
  const jar = new http.CookieJar();
  http.get(`${baseUrl}/api/v1/auth/csrf`, { jar });
  const response = http.post(
    `${baseUrl}/api/v1/auth/login`,
    JSON.stringify({ username, password }),
    {
      jar,
      headers: {
        'Content-Type': 'application/json',
        'X-XSRF-TOKEN': cookieValue(jar, 'XSRF-TOKEN'),
      },
    },
  );
  if (response.status !== 200) {
    throw new Error(`Load test user ${username} could not sign in; status=${response.status}`);
  }
  return {
    session: cookieValue(jar, 'WAITFLOW_SESSION'),
    csrfToken: cookieValue(jar, 'XSRF-TOKEN'),
  };
}

function cookieValue(jar, name) {
  const values = jar.cookiesForURL(`${baseUrl}/`)[name];
  return values && values.length > 0 ? values[0] : '';
}

export function reserve({ slotIds, sessions }) {
  // (사용자, 슬롯) 조합이 겹치지 않게 돌려서 중복 예약 409를 피한다.
  const index = exec.scenario.iterationInTest;
  const { session, csrfToken } = sessions[index % users];
  const slotId = slotIds[(index + Math.floor(index / users)) % slotIds.length];
  const response = http.post(`${baseUrl}/api/v1/slots/${slotId}/reservations`, null, {
    headers: { 'X-XSRF-TOKEN': csrfToken },
    cookies: { WAITFLOW_SESSION: session, 'XSRF-TOKEN': csrfToken },
    tags: { name: 'reserve' },
  });
  reservationDuration.add(response.timings.duration);
  record('reservation', response.status, 201);
}

export function read({ slotIds }) {
  const slotId = slotIds[exec.scenario.iterationInTest % slotIds.length];
  const response = http.get(`${baseUrl}/api/v1/slots/${slotId}`, { tags: { name: 'read' } });
  readDuration.add(response.timings.duration);
  record('read', response.status, 200);
}

let firstErrorLogged = false;

function record(kind, status, expected) {
  let result = 'other';
  if (status === expected) result = 'ok';
  else if (status === 409) result = 'conflict';
  else if (status >= 500) result = 'server_error';
  // 첫 오류 시각을 찾는 데 쓴다. VU마다 처음 한 번만 남긴다.
  if (result === 'server_error' && !firstErrorLogged) {
    firstErrorLogged = true;
    console.log(`first_error ${new Date().toISOString()} ${kind} ${status}`);
  }
  responses[`${kind}_${result}`].add(1);
}
