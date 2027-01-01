#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
if command -v javac >/dev/null; then
  javac --release 17 -d "$out" app/src/main/java/in/localcam/share/LocalServer.java tests/LocalServerTest.java
else
  java -m jdk.compiler/com.sun.tools.javac.Main -source 17 -target 17 -d "$out" app/src/main/java/in/localcam/share/LocalServer.java tests/LocalServerTest.java
fi
java -cp "$out" in.localcam.share.LocalServerTest
