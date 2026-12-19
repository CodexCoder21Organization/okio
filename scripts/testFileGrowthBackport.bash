#!/usr/bin/env bash
set -euo pipefail
if [ "$#" -ne 2 ]; then
  echo "Usage: $0 <okio-jvm-jar> <report-directory>" >&2
  exit 2
fi
jar="$(realpath "$1")"
mkdir -p "$2"
reports="$(realpath "$2")"
tests="$(cd "$(dirname "$0")/../okio/src/jvmTest/kotlin/okio" && pwd)"
scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT
dependencies="$(coursier fetch --classpath -r https://kotlin.directory \
  org.jetbrains.kotlin:kotlin-stdlib:1.8.22 \
  org.jetbrains.kotlin:kotlin-test:1.8.22 \
  org.junit.platform:junit-platform-console-standalone:1.10.0)"
compiler="$(coursier fetch --classpath -r https://kotlin.directory \
  org.jetbrains.kotlin:kotlin-compiler-embeddable:1.8.22)"
java -Xmx128m -cp "$compiler" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 1.8 -cp "$jar:$dependencies" -d "$scratch/classes" \
  "$tests/FileHandleGrowthTest.kt" "$tests/FileHandleConcurrentAppendTest.kt" \
  "$tests/WriteLimitedNioFileSystem.kt" "$tests/NioFileHandleWriteProgressTest.kt"
java -Xmx128m -cp "$scratch/classes:$jar:$dependencies" \
  org.junit.platform.console.ConsoleLauncher execute --fail-if-no-tests \
  --select-class okio.FileHandleGrowthTest --select-class okio.FileHandleConcurrentAppendTest \
  --select-class okio.NioFileHandleWriteProgressTest --reports-dir "$reports" --disable-banner 2>&1 | tee "$reports/console.log"
