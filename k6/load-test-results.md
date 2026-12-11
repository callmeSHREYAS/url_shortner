# k6 Load Test Results

Results transcribed from the provided k6 output.

## Thresholds

| Metric | Threshold | Result | Status |
|---|---:|---:|---|
| `http_req_duration` p95 | `< 1000 ms` | `34.58 ms` | Passed |
| `http_req_failed` rate | `< 1%` | `41.09%` | Failed |

## Checks

| Check | Result |
|---|---|
| Create returns HTTP 200 | 97 passed / 203 failed |
| Create returns a short code | 97 passed / 203 failed |
| Redirect returns HTTP 302 | Passed |
| Redirect points to the original URL | Passed |
| List returns HTTP 200 | Passed |

| Summary | Result |
|---|---:|
| Total checks | 891 (`28.712357/s`) |
| Checks succeeded | 485 (`54.43%`) |
| Checks failed | 406 (`45.56%`) |

## HTTP

| Metric | Result |
|---|---|
| `http_req_duration` | avg `18.27 ms`, min `5.17 ms`, med `16.56 ms`, max `149.44 ms`, p90 `26.85 ms`, p95 `34.58 ms` |
| `http_req_duration` (`expected_response:true`) | avg `15.77 ms`, min `5.17 ms`, med `14.53 ms`, max `60.03 ms`, p90 `26.5 ms`, p95 `30.81 ms` |
| `http_req_failed` | `41.09%` (`203 / 494`) |
| `http_reqs` | `494` (`15.919085/s`) |

## Execution

| Metric | Result |
|---|---|
| Test duration | `31.0 s` |
| Iterations | `300` (`9.66746/s`) |
| Iteration duration | avg `1.03 s`, min `1.01 s`, med `1.02 s`, max `1.14 s`, p90 `1.05 s`, p95 `1.06 s` |
| VUs | current `3`, min `3`, max `10` |
| `vus_max` | `10` |

## Network

| Metric | Result |
|---|---|
| Data received | `224 kB` (`7.2 kB/s`) |
| Data sent | `72 kB` (`2.3 kB/s`) |

The run completed `300` iterations with `0` interrupted iterations. The create checks failed for `203` requests, causing the failed-request threshold to fail.

## What This Run Indicates

- The test completed `300` iterations at about `9.67` iterations per second, reaching a maximum of `10` virtual users.
- URL creation is the main reliability issue in this run: `97` of `300` create attempts passed, while `203` failed. The two failed create checks apply to the same requests, so they represent `203` failed requests, not `406`.
- Redirect and list checks passed for the requests that successfully created a short URL.
- The p95 latency target passed, but that does not make the run healthy: the overall request-failure rate was `41.09%`, above the `<1%` threshold. Fast failures can still result in a low latency measurement.
- The original k6 screenshot did not show failed create response details; the app logs and database inspection were needed to identify the cause.

This is one run at the displayed load level; it does not establish a general capacity limit for the service.

## Root Cause Identified from App Logs

The five application containers report MySQL error `1062` / SQLState `23000`: duplicate values for the unique key `urls.uk_urls_short_code`. For example, an insert for `0000Q2U` collided with the existing row's `0000q2U` (id `259`).

The short-code generator uses Base62 digits with both uppercase and lowercase letters, so codes are intended to be case-sensitive. The live MySQL `short_code` column uses the `utf8mb4_0900_ai_ci` collation, which is case-insensitive (`ci`). As a result, codes differing only by letter case compare equal under the unique index and collide. The 203 rejected inserts match the 203 failed requests in the k6 output.

The application now uses Flyway migration `V2` to change `short_code` to the case-sensitive `utf8mb4_0900_as_cs` collation while preserving its unique index. Existing JPA-created databases are baselined at migration `V1`, so the migration also applies on the next application startup.
