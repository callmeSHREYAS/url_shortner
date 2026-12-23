# Phase 5 · Application connectivity

## Implementation

The standalone `mysql` service and fixed application startup dependency were removed.
All five Spring Boot services now use the HA network and dedicated runtime credential:

| App | Primary order | Reporting order |
|---|---|---|
| app1 | router1 -> router2 -> router3 -> router4 -> router5 | Same five Routers through 6447 |
| app2 | router2 -> router3 -> router4 -> router5 -> router1 | Same cyclic order through 7557 |
| app3 | router3 -> router4 -> router5 -> router1 -> router2 | Same cyclic order through 7557 |
| app4 | router4 -> router5 -> router1 -> router2 -> router3 | Same cyclic order through 7557 |
| app5 | router5 -> router1 -> router2 -> router3 -> router4 | Same cyclic order through 7557 |

The primary HikariCP pool is capped at 10 connections and uses
`failOverReadOnly=false`. Existing JPA repositories and transactions continue
to use this primary datasource, including read-only transactions.

Reporting uses a separate lazy pool with a maximum of three connections and
minimum idle zero. It does not participate in JPA or transaction routing.
The reporting bean is a pool wrapper rather than a second Spring `DataSource`,
so reporting startup cannot replace or degrade the primary datasource.

## Verification

- Docker Compose configuration resolved all five app services on the HA
  `database` network and the existing application network.
- All five app containers started and became healthy.
- App1, app3 and app5 logs showed their app-specific 7557 multi-host URLs and
  successful primary HikariCP connections.
- An SQL-backed registration succeeded through Nginx.
- Cluster status confirmed db3 primary and db1/db2 secondary.
- Router verification passed all ten SQL endpoints. All reporting INSERT
  attempts were denied.
- App3 fallback passed: router3 was stopped, app3 was restarted, and a new
  SQL-backed registration succeeded through the fallback route. Router3 was
  then restored and became healthy.

## Open acceptance work

The implementation is complete, but the following remain for the next
acceptability run:

- Repeat preferred-Router fallback for app1, app2, app4 and app5.
- Exhaust the primary and reporting pools and verify caps under load.
- Exercise reporting 7557 loss independently under primary traffic.
- Repeat fallback after a primary election.
