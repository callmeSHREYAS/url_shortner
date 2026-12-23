"""Shared helpers for the isolated, one-shot MySQL Shell administration jobs."""
import json
import os
import secrets
from pathlib import Path

from mysqlsh import mysql

STATE = Path('/state')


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
