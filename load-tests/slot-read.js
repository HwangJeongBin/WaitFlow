import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';

const baseUrl = __ENV.BASE_URL || 'http://host.docker.internal:8080';
const slotId = __ENV.SLOT_ID || '1';
const readVus = Number(__ENV.READ_VUS || '50');
const readDuration = __ENV.READ_DURATION || '30s';
const readSleepSeconds = Number(__ENV.READ_SLEEP_SECONDS || '1');

if (!Number.isFinite(readSleepSeconds) || readSleepSeconds < 0) {
  throw new Error('READ_SLEEP_SECONDS must be a number that is zero or greater');
}

const invalidResponses = new Rate('invalid_slot_read_responses');
const slotReadRequests = new Counter('slot_read_requests');
const slotReadDuration = new Trend('slot_read_duration', true);

export const options = {
  discardResponseBodies: true,
  scenarios: {
    slot_reads: {
      executor: 'constant-vus',
      vus: readVus,
      duration: readDuration,
      exec: 'readSlot',
    },
  },
  thresholds: {
    'http_req_failed{scenario:slot_reads}': ['rate<0.01'],
    invalid_slot_read_responses: ['rate<0.01'],
  },
  summaryTrendStats: ['avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  const response = http.get(`${baseUrl}/api/v1/slots/${slotId}`, {
    tags: { endpoint: 'get_slot', warmup: 'true' },
  });
  const available = check(response, {
    'slot cache warmup succeeded': (result) => result.status === 200,
  });
  if (!available) {
    throw new Error(`Slot lookup warmup failed with status ${response.status}`);
  }
}

export function readSlot() {
  const response = http.get(`${baseUrl}/api/v1/slots/${slotId}`, {
    tags: { endpoint: 'get_slot' },
  });
  const valid = check(response, {
    'slot lookup returns 200': (result) => result.status === 200,
  });
  slotReadRequests.add(1);
  slotReadDuration.add(response.timings.duration);
  invalidResponses.add(!valid);
  if (readSleepSeconds > 0) {
    sleep(readSleepSeconds);
  }
}
