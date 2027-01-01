// 조회와 예약을 정해진 속도로 함께 보내고, 예약이 얼마나 느려지는지 잰다.
// 조회와 예약은 같은 일정들을 고른다. 예약이 성공할 때마다 그 일정의 Cache가 지워진다.
import http from 'k6/http';
import exec from 'k6/execution';
import { Counter, Trend } from 'k6/metrics';

const baseUrl = __ENV.BASE_URL || 'http://backend:8080';
const password = __ENV.WAITFLOW_DEMO_USER_PASSWORD || '';
const readRate = Number(__ENV.READ_RATE);
const reserveRate = Number(__ENV.RESERVE_RATE);
const warmupSeconds = Number(__ENV.WARMUP_SECONDS);
const measureSeconds = Number(__ENV.MEASURE_SECONDS);
const slotIdBase = Number(__ENV.SLOT_ID_BASE);
const slotCount = Number(__ENV.SLOT_COUNT);
const userIdBase = Number(__ENV.USER_ID_BASE);
const userCount = Number(__ENV.USER_COUNT);

if (!password) throw new Error('WAITFLOW_DEMO_USER_PASSWORD is required');
if (reserveRate * (warmupSeconds + measureSeconds) + 2 > slotCount * userCount) {
  throw new Error('예약할 사용자와 일정 조합이 부족하다');
}

const metrics = {};
for (const kind of ['read', 'reserve']) {
  metrics[kind] = {
    ok: new Counter(`${kind}_ok`),
    failed: new Counter(`${kind}_failed`),
    duration: new Trend(`${kind}_duration`, true),
  };
}

function constantRate(rate, startSeconds, seconds, execName, env) {
  return {
    executor: 'constant-arrival-rate',
    rate,
    timeUnit: '1s',
    startTime: `${startSeconds}s`,
    duration: `${seconds}s`,
    preAllocatedVUs: execName === 'read' ? 100 : 50,
    maxVUs: execName === 'read' ? 400 : 200,
    gracefulStop: '10s',
    exec: execName,
    env,
  };
}

export const options = {
  setupTimeout: '3m',
  scenarios: {
    warmup_reads: constantRate(readRate, 0, warmupSeconds, 'read', { MEASURED: '' }),
    warmup_reservations: constantRate(reserveRate, 0, warmupSeconds, 'reserve', { MEASURED: '' }),
    reads: constantRate(readRate, warmupSeconds, measureSeconds, 'read', { MEASURED: '1' }),
    reservations: constantRate(reserveRate, warmupSeconds, measureSeconds, 'reserve', { MEASURED: '1' }),
  },
  summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max', 'count'],
};

function cookie(jar, name) {
  return (jar.cookiesForURL(`${baseUrl}/`)[name] || [''])[0];
}

export function setup() {
  const sessions = [];
  for (let index = 0; index < userCount; index += 1) {
    const jar = new http.CookieJar();
    http.get(`${baseUrl}/api/v1/auth/csrf`, { jar });
    const response = http.post(
      `${baseUrl}/api/v1/auth/login`,
      JSON.stringify({ username: `user${userIdBase + index}`, password }),
      { jar, headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': cookie(jar, 'XSRF-TOKEN') } },
    );
    if (response.status !== 200) throw new Error(`로그인 실패: ${response.status}`);
    sessions.push({ session: cookie(jar, 'WAITFLOW_SESSION'), csrf: cookie(jar, 'XSRF-TOKEN') });
  }
  return { sessions };
}

function record(kind, response, expectedStatus) {
  if (!__ENV.MEASURED) return;
  metrics[kind][response.status === expectedStatus ? 'ok' : 'failed'].add(1);
  metrics[kind].duration.add(response.timings.duration);
}

export function read() {
  const slotId = slotIdBase + (exec.scenario.iterationInTest % slotCount);
  record('read', http.get(`${baseUrl}/api/v1/slots/${slotId}`), 200);
}

export function reserve({ sessions }) {
  // 본 측정은 준비 운동에서 쓴 조합 다음부터 써서 같은 사용자가 같은 일정을 두 번 예약하지 않는다.
  const used = __ENV.MEASURED ? reserveRate * warmupSeconds + 1 : 0;
  const index = used + exec.scenario.iterationInTest;
  const slotId = slotIdBase + (index % slotCount);
  const { session, csrf } = sessions[Math.floor(index / slotCount)];
  record('reserve', http.post(`${baseUrl}/api/v1/slots/${slotId}/reservations`, null, {
    headers: { 'X-XSRF-TOKEN': csrf },
    cookies: { WAITFLOW_SESSION: session, 'XSRF-TOKEN': csrf },
  }), 201);
}

export function handleSummary(data) {
  const value = (name, key) => (data.metrics[name] ? data.metrics[name].values[key] : 0);
  const result = {};
  for (const kind of ['read', 'reserve']) {
    result[kind] = {
      ok: value(`${kind}_ok`, 'count'),
      failed: value(`${kind}_failed`, 'count'),
      durationMs: data.metrics[`${kind}_duration`] ? data.metrics[`${kind}_duration`].values : null,
    };
  }
  // 준비 운동까지 포함한 값이다. 0이 아니면 k6가 정한 속도로 보내지 못했다는 뜻이다.
  result.droppedIterations = value('dropped_iterations', 'count');
  return { stdout: JSON.stringify(result) };
}
