# Creates the signing key, encrypted with SIGNING_KEY_PASSWORD. Never replaces an existing key.
set -eu
file=signing/remotestop.p12

if [ -e "$file" ]; then
    echo "::error::The signing key already exists. Replacing it would make updates impossible."
    exit 1
fi

if [ "${#SIGNING_KEY_PASSWORD}" -lt 20 ]; then
    echo "::error::Register the secret SIGNING_KEY_PASSWORD with 20 or more characters first."
    exit 1
fi

mkdir -p signing
keytool -genkeypair -storetype PKCS12 -keystore "$file" -alias remotestop \
    -keyalg RSA -keysize 4096 -validity 18250 -dname "CN=OSC Remote Stop" \
    -storepass:env SIGNING_KEY_PASSWORD
keytool -list -v -keystore "$file" -storepass:env SIGNING_KEY_PASSWORD | grep SHA256:
