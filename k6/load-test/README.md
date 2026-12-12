# Load Test Results

Script: [`../load-test.js`](../load-test.js)

## Run profile

- Ramp up to 10 virtual users over 10 seconds.
- Hold 10 virtual users for 30 seconds.
- Ramp down over 10 seconds.
- Total measured duration: 50 seconds.

## Results

| Metric | Result |
|---|---:|
| Iterations | 400 |
| HTTP requests | 1,200 (`23.71/s`) |
| Checks | 2,000 passed, 0 failed |
| Failed HTTP requests | 0 of 1,200 (0%) |
| Request duration p95 | 20.76 ms |
| Request duration max | 102.92 ms |
| Maximum virtual users | 10 |

All create, redirect, and list checks passed. Both configured thresholds passed: failed requests stayed below 1%, and p95 duration stayed below 1 second.

## Interpretation

This run shows the service handled the default 10-user workload successfully for 50 seconds. It is a short baseline, not a capacity or long-term stability test.

Each successful iteration creates a persistent URL record.
