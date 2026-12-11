#!/usr/bin/env bash
# Run the maintained JVM regressions against the checked-out module.
set -euo pipefail
if [[ $# != 2 || "$1" != --test || "$2" != fileHandlePreservesAppendBetweenShortReads ]]; then
  echo "Expected --test fileHandlePreservesAppendBetweenShortReads, but received: $*" >&2
  exit 2
fi
repo_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
exec "$repo_dir/gradlew" -p "$repo_dir" -Dkjs=false -Dknative=false -Dkwasm=false \
  --no-daemon :okio:jvmTest --tests okio.FileHandleConcurrentAppendTest
