#!/usr/bin/env bash
set -euo pipefail
umask 077
name=$HOSTNAME
[[ $name =~ ^router[1-5]$ ]] || exit 2
base=/router/instance
conf=$base/mysqlrouter.conf

# SQL-02 — Use a fresh authenticated connection for each  role check.
# The reporting listener can fail independently when no secondary is ready.
case "${1:-start}" in
  primary|reporting)
    port=6446
    expected=00
    if [[ $1 == reporting ]]; then port=6447; expected=11; fi
    flags=$(MYSQL_PWD=$(</router/probe.password) timeout 3 mysql --no-defaults \
      --connect-timeout=2 -h127.0.0.1 -P"$port" -u"probe_$name" -BN \
      -e 'SELECT CONCAT(@@read_only,@@super_read_only)')
    [[ $flags == "$expected" ]]
    exit ;;
  start) ;;
  *) exit 2 ;;
esac

if [[ ! -f /router/ready ]]; then
  # RT-01 — Do not overwrite a partial bootstrap or create duplicate
  # registrations. An operator must reconcile any interrupted registration.
  [[ ! -e $base ]] || { echo "Inspect partial bootstrap for $name" >&2; exit 1; }
  user=ha_$name
  password=$(</router/metadata.password)
  seed=
  for host in db1 db2 db3; do
    if MYSQL_PWD=$password mysql --no-defaults -h"$host" -u"$user" --connect-timeout=2 \
        -BN -e 'SELECT @@super_read_only' | grep -qx 0; then
      seed=$host
      break
    fi
  done
  [[ -n $seed ]] || { echo 'Waiting for a writable seed' >&2; exit 1; }
  printf '%s\n%s\n' "$password" "$password" | mysqlrouter --bootstrap "$user@$seed:3306" \
    --account "$user" --account-create never --name "$name" --report-host "$name" \
    --directory "$base" --disable-rest --disable-rw-split --conf-base-port 6446
  unset password
  # Remove unused X protocol routes. Bootstrap normally permits reads on
  # the primary when secondaries disappear, so enforce strict round-robin.
  awk '
    /^\[/ {skip = ($0 ~ /^\[routing:.*_x_/)}
    skip {next}
    /^routing_strategy=round-robin-with-fallback/ {print "routing_strategy=round-robin"; next}
    {print}
  ' "$conf" > "$conf.strict"
  mv "$conf.strict" "$conf"
fi

# RT-02 — Restarts use the local keyring and dynamic server list, even
# when the host used for first bootstrap has since failed.
[[ -s $base/mysqlrouter.key && -s $base/data/keyring && -s $base/data/state.json ]]
grep -Fxq "user=ha_$name" "$conf"
# Check each listener as a unit. A global grep could accept swapped ports,
# a primary fallback or an additional listener on a reused volume.
awk '
  /^\[/ {route = ($0 ~ /^\[routing:/); if (route) n++; next}
  route && /^bind_port=/ {port[n]=substr($0,11)}
  route && /^destinations=/ {dest[n]=substr($0,14)}
  route && /^routing_strategy=/ {strategy[n]=substr($0,18)}
  END {
    for (i=1; i<=n; i++) {
      if (port[i]=="6446" && dest[i]=="metadata-cache://linksCluster/?role=PRIMARY" && strategy[i]=="first-available") rw++
      if (port[i]=="6447" && dest[i]=="metadata-cache://linksCluster/?role=SECONDARY" && strategy[i]=="round-robin") ro++
    }
    exit !(n==2 && rw==1 && ro==1)
  }
' "$conf" || { echo "Unsafe listener configuration for $name" >&2; exit 1; }
if [[ ! -f /router/ready ]]; then printf '%s\n' "$name" > /router/ready; fi
[[ $(</router/ready) == "$name" ]]
exec mysqlrouter --config "$conf"
