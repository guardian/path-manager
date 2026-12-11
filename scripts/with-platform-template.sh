#!/usr/bin/env bash
set -euo pipefail

if (( $# == 0 )); then
  echo "Usage: $0 <command> [args...]" >&2
  exit 2
fi

if [[ -n ${SMOKE_TEMPLATE:-} && $SMOKE_TEMPLATE != /* ]]; then
  SMOKE_TEMPLATE="$PWD/$SMOKE_TEMPLATE"
fi
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."

if [[ -n ${SMOKE_TEMPLATE:-} ]]; then
  if [[ ! -f $SMOKE_TEMPLATE || ! -r $SMOKE_TEMPLATE ]]; then
    echo "SMOKE_TEMPLATE is not a readable file: $SMOKE_TEMPLATE" >&2
    exit 2
  fi
  export SMOKE_TEMPLATE
  exec -- "$@"
fi

# Read the literal workflow settings so local runs use the same pin as CI.
workflow_setting() {
  awk -v key="$1:" '$1 == key { print $2 }' .github/workflows/ci.yml
}
ref=$(workflow_setting PLATFORM_REF)
template_path=$(workflow_setting PLATFORM_TEMPLATE)
if [[ ! $ref =~ ^[0-9a-f]{40}$ || -z $template_path ]]; then
  echo "Expected literal PLATFORM_REF and PLATFORM_TEMPLATE in .github/workflows/ci.yml" >&2
  exit 2
fi

scratch=$(mktemp -d "${TMPDIR:-/tmp}/path-manager-platform.XXXXXXXXXX")
trap 'rm -rf -- "$scratch"' EXIT

interrupt() {
  trap '' INT TERM
  if [[ -n $child ]]; then
    kill -TERM "$child" 2>/dev/null || true
    wait "$child" || true
  fi
  exit "$1"
}

# Waiting on a background child lets Bash handle cancellation immediately.
run_interruptibly() {
  local status=0
  "$@" <&0 &
  child=$!
  wait "$child" || status=$?
  child=
  return "$status"
}

child=
trap 'interrupt 130' INT
trap 'interrupt 143' TERM

platform_url=${PLATFORM_REPO_URL:-git@github.com:guardian/editorial-tools-platform.git}
if ! git -C "$scratch" init --quiet ||
   ! git -C "$scratch" remote add origin "$platform_url" ||
   ! run_interruptibly git -C "$scratch" fetch --quiet --no-tags --depth=1 --filter=blob:none origin "$ref"; then
  echo "Could not fetch platform revision $ref. Check your Git access or set SMOKE_TEMPLATE to a readable Path Manager template." >&2
  exit 1
fi

export SMOKE_TEMPLATE="$scratch/cfn.yaml"
if ! run_interruptibly git -C "$scratch" cat-file blob "FETCH_HEAD:$template_path" > "$SMOKE_TEMPLATE"; then
  echo "Could not extract $template_path at platform revision $ref. Check the pin and your Git access." >&2
  exit 1
fi

run_interruptibly "$@"
