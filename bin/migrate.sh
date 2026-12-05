#!/usr/bin/env bash
# Runs the migration in a container on a server that has Docker but no Java:
#   bin/migrate.sh map
#   bin/migrate.sh try spexregister
# Build first: ./gradlew bootJar (or copy build/libs/spexregister-migration.jar to the server).
# Settings come from migrate.env next to this script (see migrate.env.example); the archive is mounted read-only.
# DOCKER_NETWORK joins the container to that Docker network (default: bridge), to reach applications on the same host
# by their container names (staging, see README):
#   DOCKER_NETWORK=fgv-staging ARCHIVE_HOST_PATH=/mnt/archive bin/migrate.sh map
# The host is host.docker.internal from inside the container, e.g. for an old database published on the host's port.
set -euo pipefail

here="$(cd "$(dirname "$0")/.." && pwd)"
env_file="$here/bin/migrate.env"
archive="${ARCHIVE_HOST_PATH:-}"
work="${WORK_HOST_PATH:-$here/work}"

archive_args=()
if [[ -n "$archive" ]]; then
  archive_args=(-e ARCHIVE_ROOT=/archive -v "$archive:/archive:ro")
fi

# The jar: build/libs/spexregister-migration.jar, or the one jar an older build named after its version
libs="$here/build/libs"
jar="$libs/spexregister-migration.jar"
if [[ ! -f "$jar" ]]; then
  jars=()
  for j in "$libs"/spexregister-migration-*.jar; do
    [[ -f "$j" && "$j" != *-plain.jar ]] && jars+=("$j")
  done
  if [[ ${#jars[@]} -ne 1 ]]; then
    echo "No jar in $libs: run ./gradlew bootJar, or copy build/libs/spexregister-migration.jar there" >&2
    ls -la "$libs" >&2 2>/dev/null || true
    exit 1
  fi
  jar="${jars[0]}"
fi

mkdir -p "$work"
exec docker run --rm -i \
  --network "${DOCKER_NETWORK:-bridge}" \
  --add-host host.docker.internal:host-gateway \
  --user "$(id -u):$(id -g)" \
  --env-file "$env_file" \
  -e WORK_ROOT=/work \
  ${archive_args[@]+"${archive_args[@]}"} \
  -v "$work:/work" \
  -v "$jar:/app/spexregister-migration.jar:ro" \
  eclipse-temurin:25-jre \
  java -jar /app/spexregister-migration.jar "$@"
