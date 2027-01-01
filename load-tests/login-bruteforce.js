// 비밀번호 반복 대입과 정상 로그인을 같은 조건으로 보내고, 시도/비밀번호 확인/차단 횟수를 센다.
// 접속 IP를 나누기 위해 measure-login-limit.py가 SCENARIO마다 k6 Container를 따로 띄운다.
import http from 'k6/http';
import exec from 'k6/execution';
import encoding from 'k6/encoding';
import { Counter, Trend } from 'k6/metrics';

const scenario = __ENV.SCENARIO;
const proxyUrl = __ENV.PROXY_URL || 'http://frontend';
const backendUrl = __ENV.BACKEND_URL || 'http://backend:8080';
const password = __ENV.WAITFLOW_DEMO_USER_PASSWORD || '';
const attempts = Number(__ENV.ATTEMPTS || '300');
const rate = Number(__ENV.RATE || '10');

const attack = {
  executor: 'constant-arrival-rate',
  rate,
  timeUnit: '1s',
  duration: `${attempts / rate}s`,
  preAllocatedVUs: 50,
  maxVUs: 200,
};
const executors = {
  // 한 IP에서 한 계정에 계속 다른 비밀번호를 넣는다.
  'single-account': attack,
  // 한 IP에서 계정마다 비밀번호를 한 번씩 넣는다.
  spraying: attack,
  // 매번 다른 X-Forwarded-For를 붙이고 nginx 경유와 Backend 직접 접속을 번갈아 쓴다.
  'spoofed-ip': attack,
  // 운영자 HTTP Basic 인증에 계속 다른 비밀번호를 넣는다.
  admin: attack,
  // 50개 요청을 한꺼번에 보낸다.
  burst: { executor: 'per-vu-iterations', vus: 50, iterations: 1, maxDuration: '30s' },
  // 한 IP에서 사용자 100명이 맞는 비밀번호로 로그인한다. 첫 사용자는 두 번 틀린 뒤 성공한다.
  normal: { executor: 'shared-iterations', vus: 1, iterations: 100, maxDuration: '60s' },
};

if (!executors[scenario]) throw new Error(`Unknown SCENARIO: ${scenario}`);
if (!password) throw new Error('WAITFLOW_DEMO_USER_PASSWORD is required');

const attemptCount = new Counter('attempts');
const statusCounts = {
  200: new Counter('status_200'),
  401: new Counter('status_401'),
  429: new Counter('status_429'),
  other: new Counter('status_other'),
};
const duration = new Trend('login_duration', true);

export const options = {
  scenarios: { [scenario]: executors[scenario] },
  summaryTrendStats: ['med', 'p(95)', 'max'],
};

function csrfToken(baseUrl, jar) {
  http.get(`${baseUrl}/api/v1/auth/csrf`, { jar });
  return jar.cookiesForURL(`${baseUrl}/`)['XSRF-TOKEN'][0];
}

export function setup() {
  return { token: csrfToken(proxyUrl, new http.CookieJar()) };
}

function login(baseUrl, token, username, secret, headers = {}) {
  record(http.post(
    `${baseUrl}/api/v1/auth/login`,
    JSON.stringify({ username, password: secret }),
    {
      jar: new http.CookieJar(),
      cookies: { 'XSRF-TOKEN': token },
      headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': token, ...headers },
    },
  ));
}

function record(response) {
  attemptCount.add(1);
  (statusCounts[response.status] || statusCounts.other).add(1);
  duration.add(response.timings.duration);
}

export default function ({ token }) {
  const index = exec.scenario.iterationInTest;
  const wrong = `wrong-password-${index}`;
  if (scenario === 'single-account') login(proxyUrl, token, 'user1', wrong);
  if (scenario === 'spraying') login(proxyUrl, token, `user${1000 + index}`, 'wrong-password');
  if (scenario === 'burst') login(proxyUrl, token, 'user3', wrong);
  if (scenario === 'spoofed-ip') {
    const fakeIp = `203.0.${Math.floor(index / 250)}.${(index % 250) + 1}`;
    login(index % 2 ? backendUrl : proxyUrl, token, 'user2', wrong, { 'X-Forwarded-For': fakeIp });
  }
  if (scenario === 'admin') {
    record(http.get(`${proxyUrl}/api/v1/admin/session`, {
      headers: { Authorization: `Basic ${encoding.b64encode(`admin:${wrong}`)}` },
    }));
  }
  if (scenario === 'normal') {
    // user1은 같은 시각 다른 IP에서 공격받는 계정이다.
    const username = index === 0 ? 'user1' : `user${1000 + index}`;
    if (index === 0) {
      login(proxyUrl, token, username, 'typo-1');
      login(proxyUrl, token, username, 'typo-2');
    }
    login(proxyUrl, token, username, password);
  }
}

export function handleSummary(data) {
  const count = (name) => (data.metrics[name] ? data.metrics[name].values.count : 0);
  return {
    stdout: JSON.stringify({
      attempts: count('attempts'),
      succeeded: count('status_200'),
      passwordRejected: count('status_401'),
      blocked: count('status_429'),
      other: count('status_other'),
      durationMs: data.metrics.login_duration.values,
    }),
  };
}
