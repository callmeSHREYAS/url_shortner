import http from 'k6/http';
import { check, sleep } from 'k6';

const baseUrl = (__ENV.BASE_URL || 'http://localhost:8081').replace(/\/+$/, '');
const targetUrl = __ENV.TARGET_URL || 'https://example.com/k6-load-test';
const peakVus = Number(__ENV.K6_VUS || 10);
const duration = __ENV.K6_DURATION || '30s';

export const options = {
  stages: [
    { duration: '10s', target: peakVus },
    { duration, target: peakVus },
    { duration: '10s', target: 0 },
  ],
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<1000'],
  },
};

export default function () {
  const createResponse = http.post(
    `${baseUrl}/api/v1/url`,
    JSON.stringify({
      name: `k6-${__VU}-${__ITER}`,
      url: targetUrl,
    }),
    {
      headers: { 'Content-Type': 'application/json' },
      tags: { name: 'create-url' },
    },
  );

  const created = check(createResponse, {
    'create returns HTTP 200': (response) => response.status === 200,
    'create returns a short code': (response) =>
      response.status === 200 && typeof response.json('shortCode') === 'string',
  });

  if (!created) {
    console.error(
      `Create failed (VU=${__VU}, iteration=${__ITER}, status=${createResponse.status}): ${createResponse.body}`,
    );
    sleep(1);
    return;
  }

  const shortCode = createResponse.json('shortCode');
  const redirectResponse = http.get(`${baseUrl}/${shortCode}`, {
    redirects: 0,
    tags: { name: 'redirect' },
  });

  check(redirectResponse, {
    'redirect returns HTTP 302': (response) => response.status === 302,
    'redirect points to the original URL': (response) =>
      response.headers.Location === targetUrl,
  });

  const listResponse = http.get(`${baseUrl}/api/v1/url?page=0&size=10`, {
    tags: { name: 'list-urls' },
  });

  check(listResponse, {
    'list returns HTTP 200': (response) => response.status === 200,
  });

  sleep(1);
}
