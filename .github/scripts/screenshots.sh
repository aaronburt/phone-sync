#!/usr/bin/env bash
set -euo pipefail

app=${1:?usage: screenshots.sh <app> <folder> <prefix>}
folder=${2:?}
prefix=${3:?}
mkdir -p "$folder"
folder=$(cd "$folder" && pwd)

data=$(mktemp -d)
export APPDATA="$data" PHONESYNC_SHOTS="$folder" PHONESYNC_SHOT_PREFIX="$prefix"
"$app" &
pid=$!

for _ in $(seq 50); do [ -s "$data/PhoneSync/secret" ] && break; sleep 0.2; done
key=$(cat "$data/PhoneSync/secret")
sleep 1

now=$(( $(date +%s) * 1000 ))
min=60000
send='
const crypto = require("crypto"), http = require("http");
const plain = require("fs").readFileSync(0);
const time = Date.now(), nonce = crypto.randomBytes(12);
const cipher = crypto.createCipheriv("aes-128-gcm", Buffer.from(process.argv[1], "hex"), nonce);
cipher.setAAD(Buffer.from("/events " + time));
const body = Buffer.concat([nonce, cipher.update(plain), cipher.final(), cipher.getAuthTag()]);
const options = { method: "POST", headers: { "X-Time": time, "Content-Length": body.length } };
http.request("http://127.0.0.1:47821/events", options, (reply) => process.exit(reply.statusCode === 204 ? 0 : 1)).end(body);
'
node -e "$send" "$key" <<JSON
{"events": [
  {"type": "hello", "phone": "Pixel 8", "control": true, "battery": 78, "charging": true, "network": "wifi", "share": {"notifications": true, "calls": true, "clipboard": true, "location": true}},
  {"type": "location", "lat": 51.4779, "lon": -0.0015, "accuracy": 20, "time": $((now - 2 * min))},
  {"type": "notifications_snapshot", "notifications": [
    {"key": "1", "package": "com.google.android.apps.messaging", "app": "Messages", "title": "Sam", "text": "Are we still on for dinner at 7?", "reply": true, "time": $((now - 2 * min))},
    {"key": "2", "package": "com.whatsapp", "app": "WhatsApp", "title": "Family", "text": "Mum: Photos from the weekend are in the album now", "reply": true, "time": $((now - 14 * min))},
    {"key": "3", "package": "com.google.android.gm", "app": "Gmail", "title": "Your order has shipped", "text": "Order #48211 is on its way and should arrive on Thursday.", "time": $((now - 55 * min))},
    {"key": "4", "package": "com.google.android.calendar", "app": "Calendar", "title": "Dentist", "text": "Tomorrow at 9:30", "time": $((now - 3 * 60 * min))},
    {"key": "5", "package": "com.android.chrome", "app": "Chrome", "title": "Download complete", "text": "boarding-pass.pdf", "time": $((now - 26 * 60 * min))}
  ]},
  {"type": "calls_snapshot", "calls": [
    {"id": "1", "kind": "missed", "name": "Alex Morgan", "number": "+44 7700 900123", "start": $((now - 9 * min)), "duration": 0},
    {"id": "2", "kind": "incoming", "name": "Mum", "number": "+44 7700 900456", "start": $((now - 70 * min)), "duration": 754},
    {"id": "3", "kind": "outgoing", "name": "", "number": "+44 20 7946 0000", "start": $((now - 5 * 60 * min)), "duration": 95},
    {"id": "4", "kind": "rejected", "name": "", "number": "+44 7700 900789", "start": $((now - 28 * 60 * min)), "duration": 0}
  ]}
]}
JSON
sleep 1
touch "$folder/go"

for _ in $(seq 100); do kill -0 "$pid" 2>/dev/null || break; sleep 0.2; done
if kill -0 "$pid" 2>/dev/null; then
  kill "$pid" || true
  echo "the app did not finish taking screenshots" >&2
  exit 1
fi
rm -f "$folder/go"
ls -l "$folder"
