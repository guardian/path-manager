#!/usr/bin/env bash
set -euo pipefail

if (( $# > 1 )); then
  echo "Usage: $0 [path/to/path-manager_0.1.0-SNAPSHOT_all.deb]" >&2
  exit 2
fi

repo_root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
package=${1-"$repo_root/path-manager/target/path-manager_0.1.0-SNAPSHOT_all.deb"}
if [[ $package != /* ]]; then
  package="$PWD/$package"
fi

if (( $# == 0 )) && [[ ! -f $package || ! -r $package ]]; then
  (cd -- "$repo_root" && sbt Debian/packageBin)
fi
if [[ ! -f $package || ! -r $package ]]; then
  echo "Package is not a readable file: $package" >&2
  exit 2
fi

exec "$repo_root/scripts/with-platform-template.sh" ./smoke/run "$package"
