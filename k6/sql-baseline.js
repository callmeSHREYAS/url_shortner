import http from 'k6/http';
import { check, sleep } from 'k6';

// SQL-01 — Record the observable URL and session contract before changing
// routing. Log only response shape and timings, never credentials or cookies.
export const options = {
  iterations: 1,
  thresholds: { checks: ['rate==1'], iterations: ['count==1'] },
};
const base = 'http://nginx:8081';

function request(name, method, path, status, data, token) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = 'Bearer ' + token;
  const res = http.request(method, base + path, data ? JSON.stringify(data) : null, {
    headers, redirects: 0, tags: { name }, responseCallback: http.expectedStatuses(status),
  });
  const fields = res.headers['Content-Type']?.includes('json') && res.body
    ? Object.keys(res.json()).sort() : [];
  console.log(JSON.stringify({ name, status: res.status, fields, ms: res.timings.duration }));
  if (!check(res, { [name]: r => r.status === status })) throw new Error(name);
  return res;
}

export default function () {
  const run = String(Date.now());
  function account(prefix) {
    const email = prefix + run + '@example.com';
    const password = 'LabOnly!' + run;
    request('register', 'POST', '/api/v1/auth/register', 201, { email, password, displayName: prefix });
    return request('login', 'POST', '/api/v1/auth/login', 200, { email, password }).json('accessToken');
  }
  const other = account('other');
  account('owner');
  const token = request('rotate', 'POST', '/api/v1/auth/refresh', 200).json('accessToken');
  request('profile', 'GET', '/api/v1/auth/me', 200, null, token);
  const urls = '/api/v1/url';
  const alias = 'Case' + run;
  const url = 'https://example.com/' + run;
  function create(customAlias, status, expiresAt) {
    return request('create ' + status, 'POST', urls, status,
      { name: 'baseline', url, customAlias, expiresAt }, token);
  }
  create(alias, 200);
  create(alias, 409);
  create(alias.toLowerCase(), 200);
  const rows = request('list', 'GET', urls, 200, null, token).json('content');
  const id = rows.find(row => row.shortCode === alias).id;
  request('ownership', 'GET', urls + '/id/' + id, 404, null, other);
  // This alias has never been resolved. Restore clears Redis, making the first
  // lookup a SQL miss at both cache levels without flushing unrelated keys.
  request('delete', 'DELETE', urls + '/delete/' + id, 200, null, token);
  request('deleted', 'GET', '/' + alias, 404);
  request('restore', 'POST', urls + '/restore/' + id, 200, null, token);
  for (const name of ['cold', 'warm']) {
    const res = request(name, 'GET', '/' + alias, 302);
    check(res, { 'original destination': r => r.headers.Location === url });
  }
  create('Exp' + run, 200, new Date(Date.now() + 3000).toISOString());
  sleep(4);
  request('expiry', 'GET', '/Exp' + run, 404);
  request('logout', 'POST', '/api/v1/auth/logout', 204, null, token);
}
