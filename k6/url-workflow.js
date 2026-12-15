import http from 'k6/http';
import { check, sleep } from 'k6';

const baseUrl = (__ENV.BASE_URL || 'http://localhost:8081').replace(/\/+$/, '');
const targetUrl = __ENV.TARGET_URL || 'https://example.com/k6-load-test';
const email = __ENV.K6_EMAIL || 'k6_tester@gmail.com';
const password = __ENV.K6_PASSWORD || '12345678';
const displayName = 'k6_tester';
const tokenRefreshMarginMs = 30_000;
let currentSession;

export const thresholds = {
  http_req_failed: ['rate<0.01'],
  http_req_duration: ['p(95)<1000'],
};

export function setupLoadTest() {
  const registerResponse = http.post(
    `${baseUrl}/api/v1/auth/register`,
    JSON.stringify({ email, displayName, password }),
    {
      headers: { 'Content-Type': 'application/json' },
      responseCallback: http.expectedStatuses(201, 409),
      tags: { name: 'register-test-account' },
    },
  );

  if (registerResponse.status !== 201) {
    const alreadyRegistered = registerResponse.status === 409
      && registerResponse.json('message') === 'An account with this email already exists';
    if (!alreadyRegistered) {
      throw new Error(
        `Could not create the load-test account (HTTP ${registerResponse.status}): ${registerResponse.body}`,
      );
    }
  }

  return login();
}

export function runUrlWorkflow(session) {
  if (!currentSession) {
    if (!session || !session.accessToken || !session.tokenExpiresAt) {
      throw new Error('The load-test session was not initialized');
    }
    currentSession = session;
  }

  if (Date.now() + tokenRefreshMarginMs >= currentSession.tokenExpiresAt) {
    currentSession = login();
  }

  const createResponse = http.post(
    `${baseUrl}/api/v1/url`,
    JSON.stringify({
      name: `k6-${__VU}-${__ITER}`,
      url: targetUrl,
    }),
    {
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${currentSession.accessToken}`,
      },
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
    headers: { Authorization: `Bearer ${currentSession.accessToken}` },
    tags: { name: 'list-urls' },
  });

  check(listResponse, {
    'list returns HTTP 200': (response) => response.status === 200,
  });

  sleep(1);
}

function login() {
  const response = http.post(
    `${baseUrl}/api/v1/auth/login`,
    JSON.stringify({ email, password }),
    {
      headers: { 'Content-Type': 'application/json' },
      tags: { name: 'login-test-account' },
    },
  );

  if (response.status !== 200) {
    throw new Error(`Could not sign in the load-test account (HTTP ${response.status}): ${response.body}`);
  }

  const auth = response.json();
  if (!auth.accessToken || !auth.expiresInSeconds) {
    throw new Error('Sign-in did not return an access token and expiry');
  }

  return {
    accessToken: auth.accessToken,
    tokenExpiresAt: Date.now() + auth.expiresInSeconds * 1000,
  };
}
