#!/usr/bin/env bash
# Proves a built adapter image serves PHIN VADS from the copy it ships with.
# The unit tests mock MongoDB; this starts the image against a real, empty
# one, the way a first deployment does, and asks it the questions the
# validators and the authoring tool ask.
#
#   ./smoke-test.sh <image>
set -euo pipefail
IMAGE="${1:?usage: smoke-test.sh <image>}"
NET="smoke-$$"; DB="smoke-mongo-$$"; APP="smoke-app-$$"
PORT="${SMOKE_PORT:-18088}"
OUT="$(mktemp)"
API="http://localhost:${PORT}/api/v1/phinvads/codesets"

cleanup() {
  docker rm -f "$APP" "$DB" >/dev/null 2>&1 || true
  docker network rm "$NET" >/dev/null 2>&1 || true
}
trap cleanup EXIT
fail() { echo "::error::$*"; docker logs "$APP" 2>&1 | tail -80; exit 1; }

docker network create "$NET" >/dev/null
docker run -d --rm --name "$DB" --network "$NET" mongo:7 >/dev/null
docker run -d --name "$APP" --network "$NET" -p "${PORT}:8080" \
  -e SPRING_DATA_MONGODB_URI="mongodb://${DB}:27017/codeset-adapter" \
  -e DB_HOST="$DB" -e DB_PORT=27017 -e DB_NAME=codeset-adapter \
  -e JAVA_OPTS=-Xmx1g "$IMAGE" >/dev/null

ok=0
for _ in $(seq 1 60); do
  code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 "http://localhost:${PORT}/api/v1/providers" || true)"
  if [ "$code" = "200" ]; then ok=1; break; fi
  sleep 5
done
[ "$ok" = "1" ] || fail "The adapter did not answer /api/v1/providers."

status() { curl -s -o "$OUT" -w '%{http_code}' --max-time 120 "$@"; }
count() { python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(len(d if isinstance(d,list) else d.get("codes") or []))' "$OUT"; }
field() { python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(eval(sys.argv[2],{"d":d}))' "$OUT" "$1"; }

# the catalog, written into the empty database at start
[ "$(status "$API")" = "200" ] || fail "The code set list did not answer."
[ "$(count)" = "1999" ] || fail "The code set list has $(count) entries, expected 1999."

# a whole set at its latest version, and a single-code lookup
CVX=2.16.840.1.114222.4.11.934
[ "$(status "$API/$CVX")" = "200" ] || fail "The CVX code set did not answer."
[ "$(count)" = "286" ] || fail "The CVX code set came back with $(count) codes, expected 286."
[ "$(status "$API/$CVX?match=143")" = "200" ] || fail "The lookup of CVX 143 did not answer."
[ "$(count)" = "1" ] || fail "The lookup of CVX 143 returned $(count) codes, expected 1."

# a version the profiles pin and that is not the latest
[ "$(status "$API/2.16.840.1.114222.4.11.829?version=6")" = "200" ] || fail "County FIPS version 6 did not answer."
[ "$(count)" = "3301" ] || fail "County FIPS version 6 came back with $(count) codes, expected 3301."

# a code set whose identifier ends with a space in the catalog
[ "$(status "$API/2.16.840.1.114222.4.11.7527%20")" = "200" ] || fail "A code set whose identifier ends with a space did not answer."
[ "$(count)" != "0" ] || fail "A code set whose identifier ends with a space came back empty."
# browsers and the authoring tool's server drop that space at the end of a URL
[ "$(status "$API/2.16.840.1.114222.4.11.7527")" = "200" ] || fail "That code set did not answer when asked for without the trailing space."
[ "$(count)" != "0" ] || fail "That code set came back empty when asked for without the trailing space."

# the newest version held is the latest, even where the catalog knows a newer one
BRAND=2.16.840.1.113883.3.88.12.80.16
[ "$(status "$API/$BRAND")" = "200" ] || fail "The medication brand name set did not answer."
[ "$(field 'd["version"]["version"]')" = "15" ] || fail "The medication brand name set did not serve version 15 as latest."
[ "$(status "$API/$BRAND?version=16")" = "404" ] || fail "A version that is not held must answer 404, not an empty set."

# what the authoring tool's import dialog asks
[ "$(status "$API/$CVX/metadata")" = "200" ] || fail "Code set metadata did not answer."
[ "$(status "$API/$CVX/versions/29/metadata")" = "200" ] || fail "Version metadata did not answer."
[ "$(field 'd["numberOfCodes"]')" = "286" ] || fail "Version metadata does not report 286 codes."

# the export has nothing left to export from
[ "$(status -X POST "http://localhost:${PORT}/api/v1/export/start")" = "200" ] || fail "The export endpoint did not answer."
[ "$(field 'd["status"]')" = "RETIRED" ] || fail "The export did not refuse to start."

echo "Smoke test passed"
