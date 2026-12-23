#!/usr/bin/env bash
set -euo pipefail

# OP-01: rehearse only with a trusted Phase 1 application dump. The user
# can access urlupgrade alone. Never change GTIDs or adopt unversioned data.
export MYSQL_PWD=$(</migration/password)
db=(mysql --no-defaults --ssl-mode=REQUIRED --connect-timeout=3 -hrouter1 -P6446 -uha_upgrade -BN urlupgrade)
[[ -s /snapshot.sql ]] || { echo "Missing V7 dump" >&2; exit 1; }
if grep -Eiq 'GTID_PURGED|SQL_LOG_BIN|^(CREATE DATABASE|USE |DROP |SOURCE )' /snapshot.sql; then
  echo "Expected an application-only dump without GTID changes or destructive SQL" >&2
  exit 1
fi
[[ $("${db[@]}" -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()") == 0 ]] ||
  { echo "Refusing to import over an existing rehearsal" >&2; exit 1; }
"${db[@]}" --binary-mode < /snapshot.sql
versions=$("${db[@]}" -e "SELECT GROUP_CONCAT(version ORDER BY installed_rank) FROM flyway_schema_history WHERE success=1")
[[ $versions == 1,2,3,4,5,6,7 ]] || { echo "Unexpected history" >&2; exit 1; }
"${db[@]}" -e "SELECT 'restored', (SELECT COUNT(*) FROM users), (SELECT COUNT(*) FROM urls), (SELECT COUNT(*) FROM refresh_tokens)"
