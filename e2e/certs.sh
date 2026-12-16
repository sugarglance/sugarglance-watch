#!/usr/bin/env bash
# Makes a throwaway CA and a server certificate for 10.0.2.2 (the emulator's
# name for the host), plus a debug-only resource folder whose network config
# trusts that CA. Nothing here is kept: CI makes fresh ones every run.
#   e2e/certs.sh <out dir>
set -euo pipefail
out=${1:?out dir}
mkdir -p "$out/res/raw" "$out/res/xml"
cd "$out"
openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=SugarGlance e2e CA" \
  -keyout ca.key -out ca.pem 2>/dev/null
openssl req -newkey rsa:2048 -nodes -subj "/CN=10.0.2.2" -keyout server.key -out server.csr 2>/dev/null
printf "subjectAltName=IP:10.0.2.2,IP:127.0.0.1\nbasicConstraints=CA:FALSE\nextendedKeyUsage=serverAuth\n" > ext.cnf
openssl x509 -req -in server.csr -CA ca.pem -CAkey ca.key -CAcreateserial -days 2 \
  -extfile ext.cnf -out server.pem 2>/dev/null
cp ca.pem res/raw/e2e_ca.pem
cat > res/xml/network_security_config.xml <<'XML'
<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <base-config cleartextTrafficPermitted="false">
        <trust-anchors>
            <certificates src="system" />
            <certificates src="@raw/e2e_ca" />
        </trust-anchors>
    </base-config>
</network-security-config>
XML
echo "certs and debug resources in $out"
