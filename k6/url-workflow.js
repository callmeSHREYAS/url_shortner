import http from 'k6/http';
import { check, sleep } from 'k6';

const baseUrl = (__ENV.BASE_URL || 'http://localhost:8081').replace(/\/+$/, '');
const targetUrl = __ENV.TARGET_URL || 'https://example.com/k6-load-test';
let sessionInitialized = false;

export const thresholds = {
  http_req_failed: ['rate<0.01'],
  http_req_duration: ['p(95)<1000'],
};

export function setupLoadTest() {
  const email = `k6-${Date.now()}-${Math.floor(Math.random() * 1_000_000)}@example.test`;
  const response = http.post(
    `${baseUrl}/api/v1/auth/signup`,
    JSON.stringify({
      displayName: 'k6 Load Test',
      email,
      password: 'K6Run-Only-NotARealSecret-123!',
    }),
    { headers: { 'Content-Type': 'application/json' } },
  );

  if (response.status !== 201) {
    throw new Error(`Could not create the load-test account (HTTP ${response.status})`);
  }

  const cookies = response.cookies || {};
  const cookieNames = Object.keys(cookies);
  const sessionCookie = cookieNames.length > 0 && cookies[cookieNames[0]].length > 0
    ? cookies[cookieNames[0]][0]
    : null;
  if (!sessionCookie) {
    throw new Error('Signup did not return a session cookie for the load test');
  }

  return {
    cookieName: cookieNames[0],
    cookieValue: sessionCookie.value,
  };
}

export function runUrlWorkflow(session) {
  if (!sessionInitialized) {
    if (!session || !session.cookieName || !session.cookieValue) {
      throw new Error('The load-test session was not initialized');
    }
    http.cookieJar().set(baseUrl, session.cookieName, session.cookieValue);
    sessionInitialized = true;
  }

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
