# Authentication

The API uses short-lived HS256 bearer access tokens and rotating opaque refresh
tokens. The access token is returned in JSON and is not stored by the server.
The refresh token is stored server-side only as a SHA-256 hash and is delivered
to the browser in an HttpOnly, SameSite=Strict cookie scoped to
`/api/v1/auth`.

## Configuration and startup

Set `JWT_SECRET` to at least 32 UTF-8 bytes before starting any application
instance. All instances must use the same value so they can validate one
another's access tokens. Never commit the secret. `.env.example` lists the
variables used by Docker Compose; copy it to `.env` and replace the placeholders.

`AUTH_COOKIE_SECURE` defaults to `false` for local HTTP development. Set it to
`true` when the browser connects over HTTPS.

To optionally bootstrap an administrator, set both `ADMIN_EMAIL` and
`ADMIN_PASSWORD`. The password must satisfy the same 8-72 UTF-8 byte limit as
registration. Startup creates the account only when no administrator exists.
No administrator password is provided by default.

Expired refresh-token records are purged daily once they have been expired for
more than the configured seven-day retention period.

## Request sequence

1. The browser registers with email, display name, and password. The API
   validates the request, normalizes the email, hashes the password, and saves
   the user.
2. The browser logs in. The API checks the password, creates a new refresh-token
   family, stores only its token hash, and returns a short-lived access token
   plus an HttpOnly refresh cookie.
3. The browser sends the access token as a bearer token for protected requests.
   The API validates it without a database lookup.
4. When it expires, the browser posts the cookie to `/refresh`. The API revokes
   that token and issues a replacement in the same family.
5. Replaying a revoked refresh token revokes its entire family and returns 401.
   The user must log in again to start a new family.
6. `/logout` revokes the cookie's family and clears the cookie; `/logout-all`
   revokes all refresh sessions for the authenticated user.

## Register

Registration creates a `USER` account but does not sign it in:

```sh
curl -i http://localhost:8081/api/v1/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"email":"you@example.com","displayName":"Your Name","password":"a-long-password"}'
```

## Login and call a protected API

Login returns an access token and stores the refresh cookie in `cookies.txt`:

```sh
ACCESS_TOKEN=$(curl -sS -c cookies.txt \
  -H 'Content-Type: application/json' \
  -d '{"email":"you@example.com","password":"a-long-password"}' \
  http://localhost:8081/api/v1/auth/login | jq -r '.accessToken')

curl -i -H "Authorization: Bearer $ACCESS_TOKEN" \
  http://localhost:8081/api/v1/auth/me
```

Protected URL-management requests use the same `Authorization` header. The
redirect route remains public.

## Refresh and rotation

When an access token expires, send the refresh cookie. The server revokes that
refresh token and returns a replacement cookie and access token. Keep the cookie
jar so curl sends and updates the cookie:

```sh
ACCESS_TOKEN=$(curl -sS -c cookies.txt -b cookies.txt \
  -X POST http://localhost:8081/api/v1/auth/refresh | jq -r '.accessToken')
```

The browser frontend performs this refresh automatically when it first loads
and retries a protected request once after a 401. It keeps the access token in
memory only.

## Reuse detection

Each successful refresh invalidates the previously presented refresh token. If
an already-revoked token is presented again, the server treats it as possible
token theft, revokes every token in that login's family, and returns 401. Log in
again to create a new family. Do not retain or replay old cookie values.

## Logout

Logout revokes the family associated with the current refresh cookie and clears
that cookie:

```sh
curl -i -c cookies.txt -b cookies.txt \
  -X POST http://localhost:8081/api/v1/auth/logout
```

To revoke every login for the current user, call the authenticated endpoint:

```sh
curl -i -X POST http://localhost:8081/api/v1/auth/logout-all \
  -H "Authorization: Bearer $ACCESS_TOKEN" \
  -b cookies.txt -c cookies.txt
```

Access tokens are stateless and remain valid until their short expiry; logout
revokes refresh capability, not already-issued access tokens.
