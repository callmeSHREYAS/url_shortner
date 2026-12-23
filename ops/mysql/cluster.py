"""Run inside the mysqlsh service. Never promote a minority or clone a member."""
import fcntl
import json
import os
import sys
import time
from pathlib import Path

from mysqlsh import mysql
# MySQL Shell injects dba and shell into the script's global namespace.

HOSTS = ('db1', 'db2', 'db3')
NAME = 'linksCluster'
RECORD = Path('/state/members.json')


def address(host):
    return dict(host=host, port=3306, user='root',
                password=os.environ['MYSQL_ROOT_PASSWORD'], **{'connect-timeout': 3000})


def scalar(session, sql, *args):
    row = session.run_sql(sql, list(args)).fetch_one()
    return row[0] if row else None


def inspect_member(session):
    row = session.run_sql("""
        SELECT @@server_uuid, @@global.gtid_executed, @@global.gtid_purged,
               @@global.super_read_only, @@hostname,
               (SELECT member_state FROM performance_schema.replication_group_members
                WHERE member_id=@@server_uuid),
               (SELECT member_role FROM performance_schema.replication_group_members
                WHERE member_id=@@server_uuid)
    """).fetch_one()
    return dict(zip(('uuid', 'gtid', 'purged', 'readonly', 'hostname', 'state', 'role'), row))


def require(condition, reason):
    if not condition:
        raise RuntimeError(reason)


def remember(data):
    temp = RECORD.with_suffix('.tmp')
    temp.write_text(json.dumps(data, sort_keys=True))
    temp.replace(RECORD)


def initialize(sessions, members):
    # DB-01 — Only allow brand-new, empty volumes. A missing marker after
    # partial setup is never permission to bootstrap a second replication group.
    ids = {h: m['uuid'] for h, m in members.items()}
    require(len(set(ids.values())) == 3, 'Duplicate member identity')
    for host, session in sessions.items():
        count = scalar(session, """SELECT COUNT(*) FROM information_schema.schemata
            WHERE schema_name NOT IN ('mysql','information_schema','sys','performance_schema')""")
        require(not count and not members[host]['gtid'] and not members[host]['state'],
                'Nonempty or configured member requires review: ' + host)
        result = dba.check_instance_configuration(address(host))
        require(result['status'] == 'ok', 'Invalid configuration: ' + host)
    shell.connect(address('db1'))
    cluster = dba.create_cluster(NAME, {'gtidSetIsComplete': True,
                                        'consistency': 'BEFORE_ON_PRIMARY_FAILOVER'})
    for host in HOSTS[1:]:
        cluster.add_instance(address(host), {'recoveryMethod': 'incremental'})
    require(scalar(sessions['db1'], """SELECT COUNT(*) FROM
        performance_schema.replication_group_members WHERE member_state='ONLINE'""") == 3,
        'Incomplete first setup')
    remember(dict(ids=ids, group=scalar(sessions['db1'], 'SELECT @@group_replication_group_name')))
    print('Created linksCluster with three ONLINE members')


def select_seed(sessions, members):
    # An otherwise current seed can have purged transactions needed by a
    # peer. Refuse that case before AdminAPI can select a clone donor.
    for host in HOSTS:
        seed = members[host]
        if all(scalar(sessions[host],
                      'SELECT GTID_SUBSET(?, ?) AND GTID_SUBSET(?, ?)',
                      peer['gtid'], seed['gtid'], seed['purged'], peer['gtid'])
               for peer in members.values()):
            return host
    return None


def test_selection(sessions):
    # T21 — Exercise MySQL GTID comparisons without injecting divergent data
    # into the real cluster. Only SELECT statements run in this test.
    prefix = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa:'
    def histories(*ranges):
        return {host: dict(gtid=prefix + r, purged='') for host, r in zip(HOSTS, ranges)}
    require(select_seed(sessions, histories('1-3', '1-3', '1-3')) == 'db1', 'Tie failed')
    require(select_seed(sessions, histories('1-3', '1-4', '1-2')) == 'db2', 'Latest failed')
    require(select_seed(sessions, histories('1-2', '2-3', '2')) is None, 'Divergence accepted')
    gap = histories('1-2', '1-4', '1-2')
    gap['db2']['purged'] = prefix + '1-3'
    require(select_seed(sessions, gap) is None, 'Missing log history accepted')
    print('PASS equivalent, latest, divergent and purged GTID histories')


def verify_identity(sessions, members, record):
    # HA-06 — A reused DNS name does not establish that a volume still
    # belongs to this cluster. Check both the server and replication group.
    for host, s in sessions.items():
        require(record['ids'][host] == members[host]['uuid'], 'Changed server identity: ' + host)
        require(record['group'] == scalar(s, 'SELECT @@group_replication_group_name'),
                'Unexpected cluster identity: ' + host)


def verify_topology(sessions, members):
    # DB-01/02 — Check effective settings and every member's view. During a
    # partition, each node can report itself ONLINE while peers are unreachable.
    writers = [h for h, m in members.items() if m['role'] == 'PRIMARY']
    require(len(writers) == 1, 'Expected one primary')
    for number, host in enumerate(HOSTS, 1):
        session = sessions[host]
        require(scalar(session, """SELECT @@server_id=? AND @@report_host=?
            AND @@global.gtid_mode='ON' AND @@global.enforce_gtid_consistency='ON'
            AND @@global.binlog_format='ROW' AND @@global.log_bin AND @@global.log_replica_updates
            AND @@global.group_replication_single_primary_mode
            AND @@global.read_only=? AND @@global.super_read_only=?""",
            number, host, int(host != writers[0]), int(host != writers[0])),
            'Unexpected replication settings or write access: ' + host)
        rows = session.run_sql("""SELECT member_host, member_id, member_role
            FROM performance_schema.replication_group_members WHERE member_state='ONLINE'""").fetch_all()
        expected = {(h, m['uuid'], 'PRIMARY' if h == writers[0] else 'SECONDARY')
                    for h, m in members.items()}
        require({tuple(row) for row in rows} == expected, 'Membership disagreement on ' + host)
    print('PASS settings, identities and three matching ONLINE views. Primary:', writers[0])


def recover(sessions, members):
    active = [h for h, m in members.items() if m['state'] == 'ONLINE']
    if not active:
        require(all(m['state'] == 'OFFLINE' for m in members.values()),
                'Wait for all known members to be OFFLINE')
        seed = select_seed(sessions, members)
        require(seed, 'Divergent or incomplete histories require manual recovery')
        shell.connect(address(seed))
        dba.reboot_cluster_from_complete_outage(NAME, {'dryRun': True})
        dba.reboot_cluster_from_complete_outage(NAME)
        return
    # HA-07/08 — Leave the elected writer in place. Only a connected majority
    # may rejoin a known member and only using retained incremental history.
    primary = [h for h in active if members[h]['role'] == 'PRIMARY']
    require(len(active) >= 2 and len(primary) == 1, 'No unambiguous majority')
    writer = sessions[primary[0]]
    require(scalar(writer, """SELECT COUNT(*) FROM performance_schema.replication_group_members
        WHERE member_state='ONLINE'""") >= 2, 'Primary has no majority')
    for host, member in members.items():
        if member['state'] != 'OFFLINE':
            continue
        require(scalar(writer, """SELECT GTID_SUBSET(?, @@global.gtid_executed)
                 AND GTID_SUBSET(@@global.gtid_purged, ?)""", member['gtid'], member['gtid']),
                'Divergent or unavailable incremental history: ' + host)
        shell.connect(address(primary[0]))
        dba.get_cluster(NAME).rejoin_instance(address(host), {'recoveryMethod': 'incremental'})


def run(action):
    sessions = {}
    try:
        for host in HOSTS:
            try:
                sessions[host] = mysql.get_session(address(host))
            except Exception:
                print(host, 'unreachable')
        members = {h: inspect_member(s) for h, s in sessions.items()}
        if action != 'watch':
            print(json.dumps(members, sort_keys=True), flush=True)
        if action == 'status':
            return
        require(len(members) == 3, 'Wait until all three known nodes are reachable')
        require(all(h == m['hostname'] for h, m in members.items()), 'Unexpected DNS identity')
        if action == 'test-selection':
            test_selection(sessions)
            return
        if not RECORD.exists():
            require(action == 'init', 'Missing topology record, manual verification required')
            initialize(sessions, members)
        else:
            record = json.loads(RECORD.read_text())
            verify_identity(sessions, members, record)
            if action == 'init':
                print('Existing topology retained. Use recover for outage recovery.')
            elif action == 'verify':
                verify_topology(sessions, members)
            else:
                recover(sessions, members)
    finally:
        for session in sessions.values():
            session.close()
        if shell.get_session():
            shell.disconnect()


action = sys.argv[1] if len(sys.argv) > 1 else 'status'
require(action in ('init', 'status', 'verify', 'recover', 'watch', 'test-selection'), 'Unknown cluster operation')
while True:
    try:
        # All administrative containers share this volume. Group Replication
        # itself remains responsible for elections if the watcher is unavailable.
        with open('/state/operation.lock', 'a') as lock:
            if action not in ('status', 'verify', 'test-selection'):
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            run(action)
    except Exception as exc:
        if action != 'watch':
            raise
        print('Recovery deferred:', exc, flush=True)
    if action != 'watch':
        break
    time.sleep(10)
