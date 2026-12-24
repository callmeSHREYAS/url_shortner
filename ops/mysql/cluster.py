"""Explicit MySQL Shell administration. Normal startup never runs this file."""
import os
import secrets
import sys
import time
from pathlib import Path

hosts = ['db1', 'db2', 'db3']
name = 'linksCluster'
action = sys.argv[1]
password = os.environ['MYSQL_APP_PASSWORD']


def address(host):
    return {'host': host, 'port': 3306, 'user': 'root', 'scheme': 'mysql',
            'password': os.environ['MYSQL_ROOT_PASSWORD'], 'ssl-mode': 'REQUIRED'}


def scalar(db, sql):
    return db.run_sql(sql).fetch_one()[0]


online = """SELECT COUNT(*) FROM performance_schema.replication_group_members
            WHERE member_state='ONLINE'"""


def wait_online(count):
    for _ in range(90):
        if scalar(session, online) == count:
            return
        time.sleep(1)
    raise RuntimeError('Incomplete membership')


def check_empty(host):
    db = mysql.get_session(address(host))
    schemas = scalar(db, """SELECT COUNT(*) FROM information_schema.schemata
        WHERE schema_name NOT IN ('mysql','sys','performance_schema','information_schema')""")
    if schemas or scalar(db, 'SELECT @@global.gtid_executed') or scalar(db, online):
        raise RuntimeError('Refusing nonempty member ' + host)
    if dba.check_instance_configuration(address(host))['status'] != 'ok':
        raise RuntimeError('Invalid configuration on ' + host)


def provision(cluster):
    session.run_sql('CREATE DATABASE url_db')
    session.run_sql("CREATE USER 'url_app'@'%' IDENTIFIED BY ? REQUIRE SSL", [password])
    session.run_sql("GRANT SELECT, INSERT, UPDATE, DELETE ON url_db.* TO 'url_app'@'%'")
    for i in range(1, 6):
        router = 'router' + str(i)
        directory = Path('/' + router)
        os.chown(directory, 999, 999)
        secret = secrets.token_hex(32)
        cluster.setup_router_account('ha_' + router + '@%', {'password': secret})
        path = directory / 'metadata.password'
        with path.open('x') as out:
            out.write(secret)
        os.chown(path, 999, 999)


os.umask(0o077)
if action == 'status':
    for host in hosts:
        try:
            shell.connect(address(host))
            break
        except Exception:
            print('Cannot reach ' + host)
    else:
        raise RuntimeError('No accessible member')
else:
    shell.connect(address(hosts[0]))
if action == 'init':
    if password == os.environ['MYSQL_ROOT_PASSWORD'] or password.startswith('replace-with-'):
        raise ValueError('Set a separate application password')
    if not scalar(session, "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='mysql_innodb_cluster_metadata'"):
        for host in hosts:
            check_empty(host)
        if any(any(Path('/router' + str(i)).iterdir()) for i in range(1, 6)):
            raise RuntimeError('Router volumes already in use')
        cluster = dba.create_cluster(name, {'gtidSetIsComplete': True,
                                            'consistency': 'BEFORE_ON_PRIMARY_FAILOVER'})
        for count, host in enumerate(hosts[1:], 2):
            cluster.add_instance(address(host), {'recoveryMethod': 'incremental'})
            wait_online(count)
        provision(cluster)
    wait_online(3)
    if not all((Path('/router' + str(i)) / 'metadata.password').is_file() for i in range(1, 6)):
        raise RuntimeError('Missing Router credentials. Inspect the original volumes.')
    app = mysql.get_session(dict(address(hosts[0]), user='url_app', password=password))
    app.run_sql('USE url_db')
elif action == 'recover':
    dba.reboot_cluster_from_complete_outage(name)
    wait_online(3)
elif action != 'status':
    raise ValueError('Expected init, status or recover')

print(dba.get_cluster(name).status())
