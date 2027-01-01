import http from 'k6/http';
import exec from 'k6/execution';
import { sleep } from 'k6';
import { Trend } from 'k6/metrics';

// Backend 2대 환경에서 로그인 유지와 중단 중 실패를 센다. measure-ha.py가 실행하고 결과를 해석한다.
// 요청마다 op(작업), outcome(결과), code(오류 코드)를 붙여 k6 JSON 출력으로 남긴다.

const baseUrl = __ENV.BASE_URL || 'http://frontend';
const password = __ENV.WAITFLOW_DEMO_USER_PASSWORD;
const slotIds = (__ENV.SLOT_IDS || '').split(',').filter(Boolean);
const duration = __ENV.DURATION || '55s';
const operation = new Trend('operation', true);

if (!password) throw new Error('WAITFLOW_DEMO_USER_PASSWORD is required');

const rate = (name, perSecond, vus) => ({
  executor: 'constant-arrival-rate', exec: name, rate: perSecond, timeUnit: '1s', duration,
  preAllocatedVUs: vus, maxVUs: 150,
});
const scenarios = {
  // 한 번 로그인한 사용자가 로그인 상태를 40번 확인한다.
  session: { session: { executor: 'per-vu-iterations', exec: 'keepSession', vus: 1, iterations: 1 } },
  // 조회, 로그인 유지, 새 로그인, 직접 예약, 점유 후 확정을 함께 보낸다.
  traffic: {
    browse: rate('browse', 30, 10),
    me: rate('me', 20, 10),
    login: rate('newLogin', 2, 5),
    booking: rate('booking', 10, 20),
    hold: rate('hold', 3, 10),
  },
};
export const options = {
  scenarios: scenarios[__ENV.SCENARIO || 'traffic'],
  // 로그인 Cookie를 VU가 끝날 때까지 유지한다.
  noCookiesReset: true,
};

function call(op, method, path, body, token, jar) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers['X-XSRF-TOKEN'] = token;
  const params = { headers, timeout: '15s', tags: { name: op } };
  if (jar) params.jar = jar;
  const response = http.request(method, `${baseUrl}${path}`, body ? JSON.stringify(body) : null, params);
  let code = '';
  if (response.status >= 400) {
    try { code = response.json('code') || ''; } catch { code = 'NOT_JSON'; }
  }
  let outcome = 'ok';
  if (response.status === 0) outcome = 'no_response';
  else if (response.status >= 500) outcome = 'server_error';
  else if (response.status === 401) outcome = 'unauthorized';
  else if (response.status === 429) outcome = 'limited';
  else if (response.status >= 400) outcome = 'business';
  operation.add(response.timings.duration, { op, outcome, code: String(code), http: String(response.status) });
  return response;
}

function login(op, username, jar) {
  const store = jar || http.cookieJar();
  let response = call('csrf', 'GET', '/api/v1/auth/csrf', null, null, jar);
  if (response.status === 0 || response.status >= 300) return null;
  const token = () => (store.cookiesForURL(`${baseUrl}/`)['XSRF-TOKEN'] || [])[0];
  response = call(op, 'POST', '/api/v1/auth/login', { username, password }, token(), jar);
  return response.status < 300 ? token() : null;
}

let token = null;
function ensureLogin() {
  // VU마다 다른 사용자다. 401이 나와도 다시 로그인하지 않아 로그인이 풀린 횟수가 그대로 드러난다.
  if (!token) token = login('login', `user${1000 + exec.vu.idInTest}`);
  return token;
}
const randomSlot = () => slotIds[Math.floor(Math.random() * slotIds.length)];

export function keepSession() {
  if (!ensureLogin()) throw new Error('로그인 실패');
  for (let count = 0; count < 40; count += 1) call('me', 'GET', '/api/v1/user/session');
}

export function browse() {
  call('slots', 'GET', '/api/v1/slots');
}

export function me() {
  if (ensureLogin()) call('me', 'GET', '/api/v1/user/session');
}

export function newLogin() {
  login('login', `user${2000 + Math.floor(Math.random() * 500)}`, new http.CookieJar());
}

// Idempotency-Key 없이 보내 nginx가 같은 예약을 두 번 보내면 드러나게 한다.
export function booking() {
  if (!ensureLogin()) return;
  const response = call('reserve', 'POST', `/api/v1/slots/${randomSlot()}/reservations`, null, token);
  if (response.status !== 201) return;
  sleep(1);
  call('cancel', 'DELETE', `/api/v1/reservations/${response.json('reservationId')}`, null, token);
}

export function hold() {
  if (!ensureLogin()) return;
  const held = call('hold', 'POST', `/api/v1/slots/${randomSlot()}/holds`, null, token);
  if (held.status >= 300 || held.status === 0) return;
  const confirmed = call('confirm', 'POST', `/api/v1/holds/${held.json('holdId')}/confirm`, null, token);
  if (confirmed.status >= 300 || confirmed.status === 0) return;
  sleep(1);
  call('cancel', 'DELETE', `/api/v1/reservations/${confirmed.json('reservationId')}`, null, token);
}
