"""Provision lab-only schema accounts. Flyway alone owns application DDL."""
import fcntl
import hashlib
import os
import re
import sys
from pathlib import Path

sys.path.insert(0, '/ops')
from lab_db import STATE, connect, credential, find_writer, require

TABLES = ('users', 'urls', 'refresh_tokens', 'url_idempotency', 'redis_invalidation_outbox')
UPGRADE = os.environ.get('REHEARSE_UPGRADE') == '1'
DATABASE = 'urlupgrade' if UPGRADE else 'url_db'
MIGRATOR = 'ha_upgrade' if UPGRADE else 'ha_migrate'
RUNTIME = 'ha_upgrade_app' if UPGRADE else 'ha_app'


def provision(session, user, directory):
    path = Path(directory) / 'password'
    exists = session.run_sql("SELECT 1 FROM mysql.user WHERE user=? AND host='%'",
                             [user]).fetch_one()
    require(not exists or path.is_file(), 'Missing secret for existing account ' + user)
    password = credential(path)
    if not exists:
        session.run_sql("CREATE USER ?@'%' IDENTIFIED BY ?", [user, password])


def prepare(session):
    # OPS-01 — Create the database outside the job. Restrict the migration
    # grants to this one schema, including the legacy V5 rename operation.
    session.run_sql(f'CREATE DATABASE IF NOT EXISTS {DATABASE} CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci')
    provision(session, MIGRATOR, '/migration')
    schema = DATABASE.replace('_', r'\_')
    privileges = 'SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES'
    if UPGRADE:
        privileges += ', LOCK TABLES'
    session.run_sql(f"GRANT {privileges} ON `{schema}`.* TO '{MIGRATOR}'@'%'")
    print('Prepared migration owner for', DATABASE)


def history(session, schema):
    return [tuple(row) for row in session.run_sql(
        f'SELECT version, checksum, success FROM {schema}.flyway_schema_history ORDER BY installed_rank'
    ).fetch_all()]


def table_definition(session, schema, table):
    # Restored rows may advance the next generated ID without changing DDL.
    ddl = session.run_sql(f'SHOW CREATE TABLE {schema}.{table}').fetch_one()[1]
    return re.sub(r' AUTO_INCREMENT=\d+', '', ddl)


def fingerprint(session):
    # Compare the entire small disposable fixture without printing original
    # URLs, emails or token hashes. Never run this full scan on live data.
    require(UPGRADE, 'Fixture fingerprint is restricted to the upgrade rehearsal')
    for table in ('users', 'urls', 'refresh_tokens'):
        rows = session.run_sql(f'SELECT * FROM urlupgrade.{table} ORDER BY id').fetch_all()
        digest = hashlib.sha256()
        for row in rows:
            digest.update(repr(tuple(row)).encode('utf-8'))
        print('Fixture', table, len(rows), digest.hexdigest())


def verify(session):
    entries = history(session, DATABASE)
    require([r[0] for r in entries] == [str(i) for i in range(1, 10)]
            and all(r[2] and r[1] is not None for r in entries), 'Incomplete migration history')
    columns = session.run_sql("""SELECT collation_name FROM information_schema.columns
        WHERE table_schema=? AND column_name='short_code'
        AND table_name IN ('urls','redis_invalidation_outbox')""", [DATABASE]).fetch_all()
    require(len(columns) == 2 and all(r[0] == 'utf8mb4_0900_as_cs' for r in columns),
            'Short codes must remain case sensitive')
    print(DATABASE, 'successful migrations', entries)
    if UPGRADE:
        require(entries == history(session, 'url_db'), 'Different versions or checksums')
        for table in TABLES + ('flyway_schema_history',):
            require(table_definition(session, 'url_db', table) == table_definition(session, DATABASE, table),
                    'Schema drift in ' + table)
        print('Fresh and upgraded table definitions and checksums match')


def runtime(session):
    # OP-01 — Give the applications DML on known business tables only.
    # Flyway metadata can be read for readiness, never rewritten by an app.
    provision(session, RUNTIME, '/runtime')
    for table in TABLES:
        session.run_sql(f"GRANT SELECT,INSERT,UPDATE,DELETE ON {DATABASE}.{table} TO '{RUNTIME}'@'%'")
    session.run_sql(f"GRANT SELECT ON {DATABASE}.flyway_schema_history TO '{RUNTIME}'@'%'")
    print('Runtime grants applied for', RUNTIME)


def check_accounts():
    # Prove that a real runtime connection can read mapped tables while
    # lacking DDL and migration-history write privileges.
    app = connect('router1', RUNTIME, Path('/runtime/password').read_text(), 6446)
    try:
        for table in TABLES:
            count = app.run_sql(f'SELECT COUNT(*) FROM {DATABASE}.{table}').fetch_one()[0]
            print(table, count)
        grants = [r[0] for r in app.run_sql('SHOW GRANTS').fetch_all()]
        require(all(g.startswith(('GRANT USAGE ON *.* TO ', 'GRANT SELECT ON ',
                                  'GRANT SELECT, INSERT, UPDATE, DELETE ON ')) for g in grants),
                'Unexpected runtime privileges')
        require(any(g.startswith(f'GRANT SELECT ON `{DATABASE}`.`flyway_schema_history` TO ')
                    for g in grants), 'Unexpected migration history privileges')
        print('Runtime permissions verified')
    finally:
        app.close()


with open(STATE / 'operation.lock', 'a') as lock:
    fcntl.flock(lock, fcntl.LOCK_EX)
    writer = find_writer()
    try:
        if sys.argv[1] == 'prepare':
            prepare(writer)
        elif sys.argv[1] == 'fingerprint':
            fingerprint(writer)
        elif sys.argv[1] in ('runtime', 'verify'):
            verify(writer)
            if sys.argv[1] == 'runtime':
                runtime(writer)
            check_accounts()
        else:
            raise ValueError('Expected prepare, fingerprint, runtime or verify')
    finally:
        writer.close()
