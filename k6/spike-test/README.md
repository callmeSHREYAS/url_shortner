# Spike Test Results

Script: [`../spike.js`](../spike.js)

## Run profile

- Ramp from 0 to 10 VUs over 30 seconds.
- Spike from 10 to 100 VUs over 10 seconds.
- Hold 100 VUs for 1 minute.
- Ramp back to 10 VUs over 10 seconds, hold for 30 seconds, then ramp down.
- Total duration: 2 minutes 30 seconds.

## Results

| Metric | Result |
|---|---:|
| Iterations | 7,414 (`49.24/s`) |
| HTTP requests | 22,242 (`147.73/s`) |
| Checks | 37,070 passed, 0 failed |
| Failed HTTP requests | 0 of 22,242 (0%) |
| Request duration p95 | 28.47 ms |
| Request duration max | 124.19 ms |
| Maximum virtual users | 100 |

All create, redirect, and list checks passed. Both configured thresholds passed.

## Interpretation

During this run, the service handled the sudden increase to 100 VUs and the return to 10 VUs without recorded request failures. The result is evidence of recovery for this particular short run, not a guarantee of behavior under other traffic patterns or environments.

Each successful iteration creates a persistent URL record.
