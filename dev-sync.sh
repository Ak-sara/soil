#!/usr/bin/env bash
# dev-sync.sh — mirror the local webroot to a running Soil httpd over WebDAV.
#
# Edit files in app/src/main/assets/webroot/ as usual; this pushes each change
# to the device on save. The app's FileObserver then hot-reloads the open Plant.
#
# Usage:
#   ./dev-sync.sh --adb                 tunnel over USB (adb forward :8080)
#   ./dev-sync.sh 192.168.76.249:8080   over Wi-Fi
#   ./dev-sync.sh --adb --once          one full push, then exit (no watching)
#
# The Soil "Web server" toggle must be ON (Settings Plant).
# Watching uses fswatch if installed (instant), otherwise a 1s polling loop.
#   optional:  brew install fswatch

set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)/app/src/main/assets/webroot"
MODE="watch"
HOST=""

# adb wrapper: honours $ANDROID_SERIAL, else auto-picks the single USB device.
adbx() {
  local target="${ANDROID_SERIAL:-}"
  if [[ -z "$target" && "$(adb devices | grep -cw device || true)" -gt 1 ]]; then
    target="$(adb devices -l | awk '/usb:/{print $1; exit}')"
    [[ -z "$target" ]] && { echo "multiple devices — set ANDROID_SERIAL=<id>:" >&2; adb devices -l >&2; exit 1; }
    echo "using device $target" >&2
  fi
  adb ${target:+-s "$target"} "$@"
}

for arg in "$@"; do
  case "$arg" in
    --adb)   adbx forward tcp:8080 tcp:8080 >/dev/null; HOST="localhost:8080" ;;
    --once)  MODE="once" ;;
    -*)      echo "unknown flag: $arg" >&2; exit 2 ;;
    *)       HOST="$arg" ;;
  esac
done
[[ -n "$HOST" ]] || { echo "usage: dev-sync.sh <ip:port> | --adb  [--once]" >&2; exit 2; }
BASE="http://$HOST"

curl -sf -m 3 -o /dev/null "$BASE/" || { echo "no Soil httpd at $BASE — turn on the Web server toggle" >&2; exit 1; }

relpath() { printf '%s' "${1#"$ROOT"/}"; }

mkcols() { # ensure parent collections of $1 exist on the device
  local rel parent acc="" IFS=/
  rel="$(relpath "$1")"; parent="$(dirname "$rel")"
  [[ "$parent" == "." ]] && return
  for seg in $parent; do
    acc="${acc:+$acc/}$seg"
    curl -s -o /dev/null -X MKCOL "$BASE/$acc" || true
  done
}

sync_one() {
  local f="$1" rel; rel="$(relpath "$f")"
  [[ "$(basename "$f")" == .* ]] && return
  if [[ -f "$f" ]]; then
    mkcols "$f"
    curl -s -o /dev/null -w "  PUT  %{http_code}  $rel"$'\n' -T "$f" "$BASE/$rel"
  elif [[ ! -e "$f" ]]; then
    curl -s -o /dev/null -w "  DEL  %{http_code}  $rel"$'\n' -X DELETE "$BASE/$rel"
  fi
}

echo "push  $ROOT  ->  $BASE"
find "$ROOT" -type f ! -name '.*' -print0 | while IFS= read -r -d '' f; do sync_one "$f"; done
[[ "$MODE" == "once" ]] && exit 0

if command -v fswatch >/dev/null; then
  echo "watching with fswatch (Ctrl-C to stop)…"
  fswatch -0 -r --event Created --event Updated --event Removed --event Renamed "$ROOT" \
    | while IFS= read -r -d '' f; do sync_one "$f"; done
else
  echo "watching by polling every 1s — install fswatch for instant sync (Ctrl-C to stop)…"
  stamp="$(mktemp)"
  while :; do
    ref="$stamp"; stamp="$(mktemp)"
    find "$ROOT" -type f -newer "$ref" ! -name '.*' -print0 2>/dev/null \
      | while IFS= read -r -d '' f; do sync_one "$f"; done
    rm -f "$ref"
    sleep 1
  done
fi
