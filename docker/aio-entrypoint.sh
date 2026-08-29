#!/bin/bash
set -euo pipefail

# All-in-one: Gotenberg (LibreOffice) + preview on one process tree.
# Gotenberg stays on loopback; only preview is meant to be published.

if [[ -z "${PREVIEW_TOKENSECRET:-}" ]]; then
  echo "PREVIEW_TOKENSECRET is required (>= 32 chars)" >&2
  exit 1
fi
if [[ -z "${PREVIEW_APIKEYS:-}" ]]; then
  echo "PREVIEW_APIKEYS is required" >&2
  exit 1
fi

GOTENBERG_USER="${PREVIEW_GOTENBERGUSER:-gtb}"
if [[ -z "${PREVIEW_GOTENBERGPASS:-}" ]]; then
  PREVIEW_GOTENBERGPASS="$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n')"
fi

export GOTENBERG_API_BASIC_AUTH_USERNAME="$GOTENBERG_USER"
export GOTENBERG_API_BASIC_AUTH_PASSWORD="$PREVIEW_GOTENBERGPASS"
export PREVIEW_GOTENBERGURL="${PREVIEW_GOTENBERGURL:-http://127.0.0.1:3000}"
export PREVIEW_GOTENBERGUSER="$GOTENBERG_USER"
export PREVIEW_GOTENBERGPASS
export PREVIEW_CACHEDIR="${PREVIEW_CACHEDIR:-/var/cache/preview}"

# Gotenberg's image puts a stripped JRE first on PATH; use the system JRE.
JAVA_BIN="${JAVA_BIN:-/usr/bin/java}"
JAVA_OPTS="${JAVA_OPTS:--XX:MaxRAMPercentage=40 -XX:+UseZGC}"

mkdir -p "$PREVIEW_CACHEDIR"

gotenberg \
  --api-port=3000 \
  --api-timeout=180s \
  --libreoffice-restart-after=20 \
  --libreoffice-auto-start=true \
  --chromium-disable-routes=true \
  --api-enable-basic-auth &
GT_PID=$!

cleanup() {
  trap - TERM INT EXIT
  kill "$GT_PID" "${JAVA_PID:-}" 2>/dev/null || true
  wait || true
}
trap cleanup TERM INT EXIT

ready=0
for _ in $(seq 1 90); do
  if ! kill -0 "$GT_PID" 2>/dev/null; then
    echo "gotenberg exited before becoming ready" >&2
    exit 1
  fi
  if curl -sf -u "${GOTENBERG_USER}:${PREVIEW_GOTENBERGPASS}" \
      http://127.0.0.1:3000/health >/dev/null; then
    ready=1
    break
  fi
  sleep 1
done
if [[ "$ready" -ne 1 ]]; then
  echo "gotenberg did not become ready on 127.0.0.1:3000" >&2
  exit 1
fi

# shellcheck disable=SC2086
"$JAVA_BIN" $JAVA_OPTS -jar /app/app.jar &
JAVA_PID=$!

while kill -0 "$GT_PID" 2>/dev/null && kill -0 "$JAVA_PID" 2>/dev/null; do
  sleep 1
done

if ! kill -0 "$JAVA_PID" 2>/dev/null; then
  echo "preview process exited" >&2
  exit 1
fi
echo "gotenberg process exited" >&2
exit 1
