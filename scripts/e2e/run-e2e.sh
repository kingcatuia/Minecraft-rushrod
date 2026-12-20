#!/usr/bin/env bash
# Runs the end-to-end check with the official MCP Python SDK against the real gateway (see e2e_python_sdk.py).
# Needs: JDK 21, python3 with the `mcp` package (pip install mcp). No Maven and no network access required.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
junit="${JUNIT_CP:-}"
if [[ -z "$junit" ]]; then
  # the tests compile against JUnit 4 only because TestSupport lives next to them; find it if it is around
  for c in /opt/gradle-*/lib/junit-4*.jar "$HOME"/.m2/repository/junit/junit/4*/junit-4*.jar; do
    [[ -f "$c" ]] && junit="$c" && break
  done
fi
mkdir -p "$work/main" "$work/test"
javac --release 21 -d "$work/main" $(find "$root/umcp-core/src/main/java" -name '*.java')
javac --release 21 -cp "$work/main${junit:+:$junit}" -d "$work/test" $(find "$root/umcp-core/src/test/java" -name '*.java')
exec python3 "$here/e2e_python_sdk.py" --classpath "$work/main:$work/test" "$@"
