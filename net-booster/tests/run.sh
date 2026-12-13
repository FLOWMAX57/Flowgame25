#!/bin/sh
set -e
cd "$(dirname "$0")/.."
src=app/src/main/java/com/flowgame/netbooster
out=$(mktemp -d)
javac --release 17 -encoding utf-8 -d "$out" $src/DnsCore.java $src/NetStats.java $src/Downloader.java \
    $src/Downloads.java tests/CoreTest.java
timeout 200 java -cp "$out" com.flowgame.netbooster.CoreTest
