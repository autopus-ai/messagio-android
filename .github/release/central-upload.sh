#!/bin/sh
# Signs every artifact of a Maven repository layout, adds the MD5 and SHA-1 checksums Maven Central
# requires, zips the layout into one bundle and uploads it to the Central Portal publisher API,
# then waits until the deployment is published (or validated, for USER_MANAGED).
#   sh .github/release/central-upload.sh <layout dir with io/messag/...> <deployment name>
# Needs MAVEN_GPG_PRIVATE_KEY (ASCII-armoured), MAVEN_GPG_PASSPHRASE, CENTRAL_TOKEN_USERNAME and
# CENTRAL_TOKEN_PASSWORD (a Central Portal user token). CENTRAL_PUBLISHING_TYPE defaults to
# AUTOMATIC; USER_MANAGED leaves the final "Publish" click in the portal.
set -eu
layout=$1
name=$2
: "${MAVEN_GPG_PRIVATE_KEY:?secret MAVEN_GPG_PRIVATE_KEY is not set}"
: "${MAVEN_GPG_PASSPHRASE:?secret MAVEN_GPG_PASSPHRASE is not set}"
: "${CENTRAL_TOKEN_USERNAME:?secret CENTRAL_TOKEN_USERNAME is not set}"
: "${CENTRAL_TOKEN_PASSWORD:?secret CENTRAL_TOKEN_PASSWORD is not set}"
type=${CENTRAL_PUBLISHING_TYPE:-AUTOMATIC}

GNUPGHOME=$(mktemp -d)
export GNUPGHOME
work=$(mktemp -d)
trap 'rm -rf "$GNUPGHOME" "$work"' EXIT HUP INT TERM
printf '%s\n' "$MAVEN_GPG_PRIVATE_KEY" | gpg --batch --quiet --import

cd "$layout"
find io -type f \( -name '*.jar' -o -name '*.aar' -o -name '*.pom' \) | while IFS= read -r file; do
  printf '%s' "$MAVEN_GPG_PASSPHRASE" | gpg --batch --yes --quiet --pinentry-mode loopback --passphrase-fd 0 \
    --armor --detach-sign --output "$file.asc" "$file"
  md5sum "$file" | cut -d' ' -f1 > "$file.md5"
  sha1sum "$file" | cut -d' ' -f1 > "$file.sha1"
done
zip -qr "$work/bundle.zip" io

auth=$(printf '%s:%s' "$CENTRAL_TOKEN_USERNAME" "$CENTRAL_TOKEN_PASSWORD" | base64 | tr -d '\n')
id=$(curl -fsS -X POST -H "Authorization: Bearer $auth" -F "bundle=@$work/bundle.zip" \
  "https://central.sonatype.com/api/v1/publisher/upload?publishingType=$type&name=$name")
echo "deployment $id uploaded ($type)"

want=PUBLISHED
[ "$type" = USER_MANAGED ] && want=VALIDATED
for _ in $(seq 1 60); do
  state=$(curl -fsS -X POST -H "Authorization: Bearer $auth" \
    "https://central.sonatype.com/api/v1/publisher/status?id=$id" | sed -n 's/.*"deploymentState" *: *"\([A-Z_]*\)".*/\1/p')
  echo "deployment $id: $state"
  case "$state" in
    "$want") exit 0 ;;
    FAILED) echo "Central Portal rejected the deployment; see its errors in the portal" >&2; exit 1 ;;
  esac
  sleep 30
done
echo "deployment $id did not reach $want within 30 minutes" >&2
exit 1
