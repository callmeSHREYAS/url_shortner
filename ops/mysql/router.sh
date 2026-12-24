#!/usr/bin/env bash
set -euo pipefail
umask 077
base=/router/instance
conf=$base/mysqlrouter.conf
user=ha_$HOSTNAME
password=$(</router/metadata.password)

writable() {
  MYSQL_PWD=$password mysql --no-defaults --ssl-mode=REQUIRED --connect-timeout=2 \
    -h"$1" -P"$2" -u"$user" -BN -e 'SELECT @@read_only + @@super_read_only' | grep -qx 0
}

if [[ ${1:-} == primary ]]; then
  if writable 127.0.0.1 6446; then
    touch /tmp/router-ready
    exit 0
  fi
  # A client arriving during the first metadata refresh can leave 6446 closed.
  # Only recycle a Router that has never become ready and has a reachable writer.
  if [[ ! -f /tmp/router-ready && $(</proc/1/comm) == mysqlrouter ]]; then
    for host in db1 db2 db3; do
      if writable "$host" 3306; then
        echo 'Writer available but startup probe failed. Restarting Router.' > /proc/1/fd/2
        kill -TERM 1
        break
      fi
    done
  fi
  exit 1
fi
rm -f /tmp/router-ready

if [[ ! -e $base ]]; then
  seed=
  for host in db1 db2 db3; do
    if writable "$host" 3306; then
      seed=$host
      break
    fi
  done
  [[ -n $seed ]] || exit 1
  printf '%s\n%s\n' "$password" "$password" | mysqlrouter --bootstrap "$user@$seed:3306" \
    --account "$user" --account-create never --name "$HOSTNAME" --report-host "$HOSTNAME" \
    --directory "$base" --disable-rest --disable-rw-split --conf-base-port 6446 \
    --ssl-mode REQUIRED --client-ssl-mode REQUIRED --server-ssl-mode REQUIRED
  # Keep only classic protocol writes.
  awk '/^\[/ {skip = /^\[routing:/ && !/_rw\]/ || /_x_/} !skip' "$conf" > "$conf.tmp"
  mv "$conf.tmp" "$conf"
  touch "$base/ready"
fi
[[ -f $base/ready ]] || { echo "Inspect interrupted bootstrap on $HOSTNAME"; exit 1; }
exec mysqlrouter --config "$conf"
