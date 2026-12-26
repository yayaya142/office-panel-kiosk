#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${KOTLIN_HOME:?Set KOTLIN_HOME}"
mkdir -p build
"$KOTLIN_HOME/bin/kotlinc" app/src/main/java/com/officepanel/kiosk/Core.kt app/src/main/java/com/officepanel/kiosk/ModePolicy.kt app/src/main/java/com/officepanel/kiosk/MqttProtocol.kt app/src/main/java/com/officepanel/kiosk/DashboardRecovery.kt tests/CoreTests.kt -include-runtime -d build/core-tests.jar
java -jar build/core-tests.jar
