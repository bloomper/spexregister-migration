#!/usr/bin/env bash
# The old database, from a dump, in a container on the same Docker network as bin/migrate.sh (staging, see README):
#   DOCKER_NETWORK=fgv-staging bin/source-db.sh load /path/to/spexregister1.sql.gz   (.sql or .sql.gz)
#   bin/source-db.sh remove                                                          (when the migration is done)
# The migration reaches it as spexregister1-mysql:3306; no port is published on the host. The user and password are
# SOURCE_DATABASE_USERNAME and SOURCE_DATABASE_PASSWORD from migrate.env. The data is personal: remove it when done.
set -euo pipefail

here="$(cd "$(dirname "$0")/.." && pwd)"
env_file="$here/bin/migrate.env"
name=spexregister1-mysql
volume=spexregister1_mysql_data

setting() { sed -n "s/^$1=//p" "$env_file" | tail -n 1; }

case "${1:-}" in
  load)
    dump="$(cd "$(dirname "${2:?the dump, .sql or .sql.gz}")" && pwd)/$(basename "$2")"
    user="$(setting SOURCE_DATABASE_USERNAME)"
    password="$(setting SOURCE_DATABASE_PASSWORD)"
    : "${user:?SOURCE_DATABASE_USERNAME in $env_file}" "${password:?SOURCE_DATABASE_PASSWORD in $env_file}"
    if docker volume inspect "$volume" >/dev/null 2>&1; then
      echo "$volume exists: bin/source-db.sh remove first to load again" >&2
      exit 1
    fi
    # MySQL 5.7, the oldest image there is (Spexregister 1.x ran MySQL 5); an empty SQL mode takes the old zero dates.
    # The image loads the dump into the database spexregister on its first start.
    docker run -d --name "$name" \
      --platform linux/amd64 \
      --network "${DOCKER_NETWORK:-bridge}" \
      -e MYSQL_ROOT_PASSWORD="$password" \
      -e MYSQL_DATABASE=spexregister \
      -e MYSQL_USER="$user" \
      -e MYSQL_PASSWORD="$password" \
      -v "$volume:/var/lib/mysql" \
      -v "$dump:/docker-entrypoint-initdb.d/$(basename "$dump"):ro" \
      mysql:5.7 --sql-mode= >/dev/null
    echo "Loading $(basename "$dump") into $name …"
    # The image loads the dump with networking off, so the server answers on TCP only when it is done
    until docker exec "$name" mysqladmin ping -h 127.0.0.1 -uroot -p"$password" --silent >/dev/null 2>&1; do
      if [[ "$(docker inspect -f '{{.State.Running}}' "$name")" != true ]]; then
        docker logs --tail 20 "$name" >&2
        exit 1
      fi
      sleep 5
    done
    docker exec "$name" mysql -h 127.0.0.1 -u"$user" -p"$password" -N spexregister \
      -e "select concat(count(*), ' tables') from information_schema.tables where table_schema = 'spexregister'" 2>/dev/null
    echo "Ready: SOURCE_DATABASE_URL=jdbc:mysql://$name:3306/spexregister?useSSL=false"
    ;;
  remove)
    docker rm -f "$name" >/dev/null 2>&1 || true
    docker volume rm "$volume" >/dev/null 2>&1 || true
    echo "Removed $name and $volume"
    ;;
  *)
    echo "usage: bin/source-db.sh load <dump.sql[.gz]> | remove" >&2
    exit 2
    ;;
esac
