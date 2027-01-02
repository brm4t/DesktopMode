#!/usr/bin/env bash
# Ricrea keystore/ e keystore.properties dai secrets della CI, se ci sono (KEYSTORE_BASE64,
# KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD nell'ambiente), e scrive BUILD_TYPE in $GITHUB_ENV:
# release firmata con la chiave fdc, oppure debug (una release non firmata non si installerebbe).
set -euo pipefail

if [ -z "${KEYSTORE_BASE64:-}" ]; then
  echo "Nessun keystore nei secrets: compilo la debug."
  echo "BUILD_TYPE=debug" >> "$GITHUB_ENV"
  exit 0
fi
echo "BUILD_TYPE=release" >> "$GITHUB_ENV"
mkdir -p keystore
echo "$KEYSTORE_BASE64" | base64 -d > keystore/fdc.jks
{
  echo "storeFile=fdc.jks"
  echo "storePassword=$KEYSTORE_PASSWORD"
  echo "keyAlias=$KEY_ALIAS"
  echo "keyPassword=$KEY_PASSWORD"
} > keystore/keystore.properties
echo "Firma con la chiave fdc."
