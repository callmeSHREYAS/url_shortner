# Stress Test Results

Script: [`../stress.js`](../stress.js)

These results were transcribed from the user-provided terminal screenshot. The stress test was not rerun.

## Run profile

- Gradually increased load through 20, 50, 100, and 200 VUs.
- Script default: 2 minutes at each stage, followed by a 1-minute ramp down.
- Total runtime: 9 minutes 29.9 seconds.
- Reached a maximum of 200 VUs.

## Results

| Metric | Result |
|---|---:|
| Iterations | 17,284 (`30.33/s`) |
| HTTP requests | 47,889 (`84.03/s`) |
| Checks | 80,494 total; 76,380 passed (94.88%), 4,114 failed (5.11%) |
| Failed HTTP requests | 2,088 of 47,889 (4.36%) |
| Request duration p95 | 236.28 ms |
| Request duration max | 59.99 seconds |
| Maximum virtual users | 200 |
| Interrupted iterations | 105 |

Create checks passed 15,302 times and failed 2,003 times. Redirect and list checks also had failures (23 redirect-status failures, 23 redirect-target failures, and 62 list failures).

## Interpretation

The p95 latency target passed, but the run did **not** meet the overall reliability target: 4.36% of HTTP requests failed versus the configured limit of less than 1%. The 59.99-second maximum request duration and the screenshot's `status=0` create error indicate requests that did not receive a normal HTTP response, consistent with a timeout or connection-level failure. The screenshot alone cannot identify whether the bottleneck was the load generator, Nginx, an app instance, or a backend dependency.

This run shows that errors appeared at or before the 200-VU stage; it does not establish a precise maximum sustainable capacity. Correlate timestamps with Nginx and app-container logs before attributing the failures to a specific component.

Each successful iteration creates a persistent URL record.
