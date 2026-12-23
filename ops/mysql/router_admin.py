"""One-shot account provisioning and endpoint checks for the isolated HA lab."""
import configparser
import fcntl
import json
import os
import secrets
import sys
from pathlib import Path

from mysqlsh import mysql

ROUTERS = tuple('router' + str(i) for i in range(1, 6))
STATE = Path('/state')
REPORT = Path('/reporting/password')


def connect(host, user, password, port=3306):
    return mysql.get_session({'host': host, 'port': port, 'user': user,
                              'password': password, 'connect-timeout': 2500})


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def find_writer():
    # RT-02 — Discover the elected writer from the saved group, including
    # when the original bootstrap server is down. Never provision a minority.
    record = json.loads((STATE / 'members.json').read_text())
    for host, uuid in record['ids'].items():
        try:
            session = connect(host, 'root', os.environ['MYSQL_ROOT_PASSWORD'])
        except Exception:
            print(host, 'unavailable for admin discovery')
            continue
        row = session.run_sql("""SELECT @@server_uuid, @@group_replication_group_name,
            @@super_read_only, (SELECT COUNT(*) FROM performance_schema.replication_group_members
            WHERE member_state='ONLINE')""").fetch_one()
        require(row[0] == uuid and row[1] == record['group'], 'Unexpected cluster identity')
        if not row[2] and row[3] >= 2:
            return session
        session.close()
    raise RuntimeError('No writable majority')


def credential(path, owner=0):
    # Persist before CREATE USER so a retry can finish after interruption.
    # Never rotate an existing login or print a password during provisioning.
    if not path.exists():
        tmp = path.with_suffix('.tmp')
        tmp.write_text(secrets.token_hex(32))
        tmp.chmod(0o600)
        os.chown(tmp, owner, owner)
        tmp.replace(path)
    return path.read_text()


def prepare(session):
    host = session.run_sql('SELECT @@hostname').fetch_one()[0]
    require(session.run_sql("""SELECT COUNT(*) FROM performance_schema.replication_group_members
        WHERE member_state='ONLINE'""").fetch_one()[0] == 3, 'Provision with all members ONLINE')
    shell.connect({'host': host, 'port': 3306, 'user': 'root',
                   'password': os.environ['MYSQL_ROOT_PASSWORD']})
    cluster = dba.get_cluster('linksCluster')
    for name in ROUTERS:
        directory = Path('/routers') / name
        os.chown(directory, 999, 999)
        directory.chmod(0o700)
        user = 'ha_' + name
        password = credential(directory / 'metadata.password', 999)
        if not session.run_sql('SELECT 1 FROM mysql.user WHERE user=? AND host=?',
                               [user, '%']).fetch_one():
            cluster.setup_router_account(user + '@%', {'password': password})
        # A separate unprivileged login can verify the listener's backend
        # flags without access to cluster administration or application data.
        probe = credential(directory / 'probe.password', 999)
        session.run_sql("CREATE USER IF NOT EXISTS ?@'%' IDENTIFIED BY ?", ['probe_' + name, probe])
    session.run_sql("CREATE USER IF NOT EXISTS 'ha_report'@'%' IDENTIFIED BY ?", [credential(REPORT)])
    session.run_sql("GRANT SELECT ON url_db.* TO 'ha_report'@'%'")
    # T1 — Exercise privilege denial against a real table on the writable
    # primary without creating objects in Flyway's application schema.
    session.run_sql('CREATE DATABASE IF NOT EXISTS ha_drill')
    session.run_sql('CREATE TABLE IF NOT EXISTS ha_drill.router_probe (id INT PRIMARY KEY) ENGINE=InnoDB')
    print('Router metadata, health and reporting logins provisioned')


def check_config(name, registration, members, group):
    base = Path('/routers') / name / 'instance'
    config = configparser.ConfigParser(interpolation=None)
    config.read(base / 'mysqlrouter.conf')
    metadata = config['metadata_cache:bootstrap']
    require(metadata['user'] == 'ha_' + name and int(metadata['router_id']) == registration,
            name + ' identity mismatch')
    routes = [config[s] for s in config.sections() if s.startswith('routing:')]
    require(len(routes) == 2, name + ' unexpected listener count')
    for port, role, strategy in [('6446', 'PRIMARY', 'first-available'),
                                 ('6447', 'SECONDARY', 'round-robin')]:
        require(any(r['bind_port'] == port and r['routing_strategy'] == strategy and
                    r['destinations'] == 'metadata-cache://linksCluster/?role=' + role
                    for r in routes), name + ' incorrect configuration on ' + port)
    state = json.loads((base / 'data/state.json').read_text())['metadata-cache']
    require(state['group-replication-id'] == group, name + ' wrong replication group')
    known = {h for h in members if 'mysql://' + h + ':3306' in state['cluster-metadata-servers']}
    require(known == members, name + ' missing active metadata servers')
    require((base / 'data/keyring').stat().st_size > 0, name + ' empty keyring')
    return (base / 'mysqlrouter.key').read_bytes()


def probe(name, port):
    # T1 — Test the same SELECT-only account through both listeners. Prove
    # INSERT is denied on 6446 so secondary read-only mode cannot mask a grant.
    connection = connect(name, 'ha_report', REPORT.read_text(), port)
    try:
        host, ro, strict = connection.run_sql(
            'SELECT @@hostname, @@read_only, @@super_read_only').fetch_one()
        require(ro == strict == int(port == 6447), name + ' wrong backend access flags')
        if port == 6446:
            grants = [r[0] for r in connection.run_sql('SHOW GRANTS').fetch_all()]
            require(any(g.startswith('GRANT SELECT ON `url_db`.* TO ') for g in grants)
                    and all(g.startswith(('GRANT USAGE ON *.* TO ', 'GRANT SELECT ON `url_db`.* TO '))
                            for g in grants), 'Unexpected reporting grants')
            connection.run_sql('START TRANSACTION')
            try:
                connection.run_sql('INSERT INTO ha_drill.router_probe VALUES (1)')
            except Exception as exc:
                if getattr(exc, 'code', None) != 1142:
                    raise
            else:
                raise RuntimeError('Reporting account unexpectedly allowed to insert')
            finally:
                connection.run_sql('ROLLBACK')
        return host
    finally:
        connection.close()


def verify(session, absent=None):
    members = {r[0]: r[1] for r in session.run_sql("""
        SELECT member_host, member_role FROM performance_schema.replication_group_members
        WHERE member_state='ONLINE'""").fetch_all()}
    require(set(members) == {'db1', 'db2', 'db3'} - {absent}, 'Unexpected ONLINE members')
    registrations = session.run_sql("""
        SELECT router_name, router_id FROM mysql_innodb_cluster_metadata.routers
        ORDER BY router_name""").fetch_all()
    require(tuple(r[0] for r in registrations) == ROUTERS, 'Duplicate or missing registrations')
    secondaries = {h for h, role in members.items() if role == 'SECONDARY'}
    keys = set()
    group = json.loads((STATE / 'members.json').read_text())['group']
    for name, rid in registrations:
        key = check_config(name, rid, set(members), group)
        require(key and key not in keys, name + ' missing or shared master key')
        keys.add(key)
        primary = probe(name, 6446)
        reads = [probe(name, 6447) for _ in range(4)]
        require(members.get(primary) == 'PRIMARY' and set(reads) == secondaries,
                name + ' unexpected destination')
        require(len(secondaries) == 1 or all(a != b for a, b in zip(reads, reads[1:])),
                name + ' did not alternate secondary connections')
        print(f'{name} id={rid} 6446={primary} 6447={",".join(reads)} INSERT denied')
    print('PASS five independent Routers and ten SQL endpoints')


action = sys.argv[1]
with open(STATE / 'operation.lock', 'a') as lock:
    fcntl.flock(lock, fcntl.LOCK_EX)
    writer = find_writer()
    try:
        if action == 'prepare':
            prepare(writer)
        elif action == 'verify':
            verify(writer, sys.argv[2] if len(sys.argv) > 2 else None)
        else:
            raise ValueError('Unknown router operation')
    finally:
        writer.close()
