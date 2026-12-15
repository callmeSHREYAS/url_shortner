# k6 Test Reports

All scenarios use the shared [`url-workflow.js`](./url-workflow.js) setup. Before each test, it creates the permanent `k6_tester@gmail.com` account using `K6_PASSWORD` (default `12345678`), or signs in when the account already exists. Set `K6_EMAIL` and `K6_PASSWORD` to use another account. The test scripts sign in again when their access token is about to expire, which supports long-running runs such as the soak test.

Each test has a separate report with its run configuration, results, and interpretation:

- [Load test](./load-test/README.md) — default 10-VU load run.
- [Spike test](./spike-test/README.md) — ramp to 100 VUs and recovery.
- [Stress test](./stress-test/README.md) — supplied 20-to-200-VU run; not rerun.

The reports describe individual runs and are not guarantees of production capacity.
