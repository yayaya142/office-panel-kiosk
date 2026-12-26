#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${KOTLIN_HOME:?Set KOTLIN_HOME}"
mkdir -p build
"$KOTLIN_HOME/bin/kotlinc" app/src/main/java/com/officepanel/kiosk/UpdatePolicy.kt tests/UpdatePolicyTests.kt -include-runtime -d build/updater-tests.jar
java -jar build/updater-tests.jar
