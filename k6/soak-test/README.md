# Soak Test Results

Script: [`../soak.js`](../soak.js)

These results were transcribed from the user-provided terminal screenshot. The soak test was not rerun.

## Run profile

- Ramp up to 10 virtual users over 1 minute.
- Ramp up to 20 virtual users over 1 minute.
- Hold 20 virtual users for the configured soak duration (`SOAK_DURATION`, default `1h`).
- Ramp down to 0 virtual users over 1 minute.
- Default total duration: 1 hour 3 minutes, unless `SOAK_DURATION` is overridden.
- Maximum virtual users: 20.

## Results

| Metric | Result |
|---|---:|
| Iterations | 55,690 (`14.25/s`) |
| HTTP requests | 164,898 (`42.19/s`) |
| Checks | 274,979 total; 272,789 passed (99.20%), 2,190 failed (0.79%) |
| Failed HTTP requests | 1,148 of 164,898 (0.69%) |
| Request duration p95 | 56.38 ms |
| Request duration max | 2 minutes 45 seconds |
| Maximum virtual users | 20 |
| Data received / sent | 166 MB / 52 MB |

Both configured thresholds passed: failed requests stayed below 1%, and p95 request duration stayed below 1 second.

Some functional checks failed. The create HTTP 200 and short-code checks each recorded 1,082 failures; redirect status and redirect-target checks each recorded 5 failures, and the list HTTP 200 check recorded 16 failures. The two create checks can describe the same failed create requests and should not be added together as unique failures.

## Interpretation

At the configured 20-VU load, the run met the request-failure-rate and p95-latency thresholds, but it was not entirely error-free: functional checks failed, and the maximum request duration was 2 minutes 45 seconds despite the 56.38 ms p95. Investigate the long-tail requests and create-check failures in the application and proxy logs before treating this run as evidence of stable long-term behavior.

Each successful iteration creates a persistent URL record.
