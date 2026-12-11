#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 1 || ! -f $1 ]]; then
  echo "Usage: $0 path/to/path-manager_0.1.0-SNAPSHOT_all.deb" >&2
  exit 2
fi

package=$(realpath -- "$1")
: "${SMOKE_TEMPLATE:?Set SMOKE_TEMPLATE to the Path Manager CloudFormation template from editorial-tools-platform}"
if [[ ! -f $SMOKE_TEMPLATE || ! -r $SMOKE_TEMPLATE ]]; then
  echo "SMOKE_TEMPLATE is not a readable file: $SMOKE_TEMPLATE" >&2
  exit 2
fi
template=$(realpath -- "$SMOKE_TEMPLATE")
smoke_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
runtime_image=eclipse-temurin:21-jre-jammy@sha256:a1f290685211bdddc1bae17d9de360807e6e2c21db84111d9420416786905e9c
backend_image=ministackorg/ministack:1.5.46@sha256:bdd080baba64f2062a512dac90398006460ce3a529b348681537a1c32efe36c0
scratch=$(mktemp -d)

remove_container() {
  local cidfile=$1
  [[ -s $cidfile ]] || return 0
  local id
  id=$(<"$cidfile")
  docker stop --time 5 "$id" >/dev/null 2>&1 || true
  docker rm --force --volumes "$id" >/dev/null
}

cleanup() {
  local result=$?
  trap '' INT TERM
  set +e
  if (( result != 0 )) && [[ -s $scratch/backend.cid ]]; then
    echo '--- MiniStack logs ---' >&2
    docker logs --tail 60 "$(<"$scratch/backend.cid")" >&2
  fi
  local cleanup_failed=0
  remove_container "$scratch/harness.cid" || cleanup_failed=1
  remove_container "$scratch/backend.cid" || cleanup_failed=1
  rm -r -- "$scratch" || cleanup_failed=1
  if (( result == 0 )); then
    result=$cleanup_failed
  fi
  exit "$result"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Stage only the standalone harness, before entering the isolated network.
harness="$scratch/stage"
(
  cd "$smoke_dir"
  PATH_MANAGER_SMOKE_STAGE="$harness" sbt stage
)
for image in "$backend_image" "$runtime_image"; do
  docker image inspect "$image" >/dev/null 2>&1 || docker pull "$image"
done
docker create --cidfile "$scratch/backend.cid" --network none \
  -e GATEWAY_PORT=10005 "$backend_image" >/dev/null
backend_id=$(<"$scratch/backend.cid")
docker start "$backend_id" >/dev/null

# Docker parses --mount as CSV, so quote the source field for paths with commas.
docker create --cidfile "$scratch/harness.cid" --init \
  --network "container:$backend_id" --memory 1536m \
  --mount "type=bind,\"source=${package//\"/\"\"}\",target=/candidate.deb,readonly" \
  --mount "type=bind,\"source=${harness//\"/\"\"}\",target=/harness,readonly" \
  --mount "type=bind,\"source=${template//\"/\"\"}\",target=/platform-template.yaml,readonly" \
  --tmpfs /work:rw,exec,nosuid,nodev,size=512m \
  --tmpfs /var/log/path-manager:rw,noexec,nosuid,nodev,size=64m \
  --entrypoint /harness/bin/path-manager-smoke \
  "$runtime_image" /candidate.deb /work /platform-template.yaml >/dev/null

# Waiting on a background child allows Bash to handle cancellation immediately.
timeout --kill-after=10s 5m docker start --attach "$(<"$scratch/harness.cid")" &
status=0
wait "$!" || status=$?
if (( status == 124 )); then
  echo 'Packaged smoke exceeded the five-minute container timeout.' >&2
fi
exit "$status"
