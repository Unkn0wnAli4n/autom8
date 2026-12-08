#!/usr/bin/env bash
# Connects to every paired device that has wireless debugging on, on this Wi-Fi.
# The port changes each time wireless debugging is switched on, so devices are found by their mDNS name, not a fixed address.
# Pair a new device once with:  scripts/adb-wifi.sh pair <ip:port> <six-digit code>
set -euo pipefail
if [ "${1:-}" = "pair" ]; then adb pair "$2" "$3"; fi
adb mdns services 2>/dev/null | awk '/_adb-tls-connect/ {print $NF}' | sort -u | while read -r addr; do
  adb connect "$addr" | sed "s/^/  /"
done
adb devices -l | sed 1d
