#!/usr/bin/env bash
# Makes sure the fake Nightscout is up (CI can reap background processes
# between steps); starts it again if not.
#   e2e/ensure-server.sh <cert dir> [port]
set -u
dir=${1:?cert dir}; port=${2:-8443}
url="https://127.0.0.1:$port/api/v1/entries/sgv.json?count=1&token=e2e-0123456789abcdef"
up() { curl -sf --max-time 5 --cacert "$dir/ca.pem" "$url" > /dev/null; }
if up; then echo "fake Nightscout is up"; exit 0; fi
echo "fake Nightscout was gone; starting it again"
nohup setsid python3 "$(dirname "$0")/nightscout.py" "$dir/server.pem" "$dir/server.key" "$port" >> "$dir/../nightscout.log" 2>&1 < /dev/null &
for _ in $(seq 1 20); do sleep 1; up && { echo "fake Nightscout is up"; exit 0; }; done
echo "fake Nightscout won't start"; exit 1
