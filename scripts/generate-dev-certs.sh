#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
CONFIG_DIR="${1:-$PROJECT_ROOT/config}"
PASSWORD="${TELLO_CERT_PASSWORD:-changeit}"

if command -v keytool >/dev/null 2>&1; then
  KEYTOOL="keytool"
elif [[ -n "${JAVA_HOME:-}" && -x "$JAVA_HOME/bin/keytool" ]]; then
  KEYTOOL="$JAVA_HOME/bin/keytool"
else
  echo "No se encuentra keytool. Instala JDK 21 y anadelo al PATH o define JAVA_HOME." >&2
  exit 1
fi

mkdir -p "$CONFIG_DIR"
KEYSTORE="$CONFIG_DIR/tello-keystore.p12"
TRUSTSTORE="$CONFIG_DIR/client-truststore.p12"
CERTIFICATE="$CONFIG_DIR/tello-server.cer"

rm -f "$KEYSTORE" "$TRUSTSTORE" "$CERTIFICATE"

"$KEYTOOL" \
  -genkeypair \
  -alias tello \
  -keyalg RSA \
  -keysize 2048 \
  -validity 3650 \
  -dname "CN=localhost, OU=Development, O=TelloMissionControl, L=Local, ST=Local, C=ES" \
  -ext "SAN=dns:localhost,ip:127.0.0.1" \
  -storetype PKCS12 \
  -keystore "$KEYSTORE" \
  -storepass "$PASSWORD" \
  -keypass "$PASSWORD" \
  -noprompt

"$KEYTOOL" \
  -exportcert \
  -alias tello \
  -keystore "$KEYSTORE" \
  -storepass "$PASSWORD" \
  -rfc \
  -file "$CERTIFICATE"

"$KEYTOOL" \
  -importcert \
  -noprompt \
  -alias tello \
  -file "$CERTIFICATE" \
  -keystore "$TRUSTSTORE" \
  -storetype PKCS12 \
  -storepass "$PASSWORD"

echo "Certificados locales generados en $CONFIG_DIR:"
echo "  $KEYSTORE"
echo "  $TRUSTSTORE"
echo "  $CERTIFICATE"
echo "Contrasena usada: $PASSWORD"
echo "Si no usas la contrasena por defecto, configura SERVER_TLS_KEYSTORE_PASSWORD y SERVER_TLS_TRUSTSTORE_PASSWORD."
echo "Los ficheros .p12 y .cer de config/ estan ignorados por Git."
