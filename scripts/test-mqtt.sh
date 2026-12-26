#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${KOTLIN_HOME:?Set KOTLIN_HOME}"
PAHO="$(./scripts/mqtt-dependency.sh)"
mkdir -p build
"$KOTLIN_HOME/bin/kotlinc" app/src/main/java/com/officepanel/kiosk/{Core,ModePolicy,MqttProtocol,MqttLink}.kt tests/MqttBrokerTests.kt -classpath "$PAHO" -include-runtime -d build/mqtt-tests.jar
java -cp "build/mqtt-tests.jar:$PAHO" com.officepanel.kiosk.MqttBrokerTestsKt
