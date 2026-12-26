#!/usr/bin/env bash
# Pinned official upstream artifact. No secret data, no repository credentials.
set -euo pipefail
cd "$(dirname "$0")/.."
artifact="${PAHO_JAR:-$PWD/build/dependencies/org.eclipse.paho.client.mqttv3-1.2.5.jar}"
sha=59914287adac506a28d5e8172eed262a22605f3df4d426b9d92f41dae2448185
if [[ ! -f "$artifact" ]]; then
    mkdir -p "$(dirname "$artifact")"
    curl -fsSL --retry 2 --max-time 90 "https://repo.maven.apache.org/maven2/org/eclipse/paho/org.eclipse.paho.client.mqttv3/1.2.5/org.eclipse.paho.client.mqttv3-1.2.5.jar" -o "$artifact.tmp"
    echo "$sha  $artifact.tmp" | sha256sum -c - >&2 || { rm -f "$artifact.tmp"; exit 1; }
    mv "$artifact.tmp" "$artifact"
fi
echo "$sha  $artifact" | sha256sum -c - >&2
printf '%s\n' "$artifact"
