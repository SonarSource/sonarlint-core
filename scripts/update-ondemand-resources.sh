#!/usr/bin/env bash
#
# Regenerates backend/core/src/main/resources/ondemand/<pluginKey>.resources.json for a ZIP plugin published on
# binaries.sonarsource.com (SLCORE-2822). Run it every time the version of a ZIP plugin is bumped.
#
#   scripts/update-ondemand-resources.sh <pluginKey> <version> [<artifactId>]
#   scripts/update-ondemand-resources.sh javascript 14.7.0.46738
#   scripts/update-ondemand-resources.sh omnisharp 1.52.0.102286 sonarlint-omnisharp-plugin-zip
#
# <artifactId> defaults to sonar-<pluginKey>-plugin-zip.
#
# <artifactId> defaults to sonar-<pluginKey>-plugin-zip.
#
# 1. downloads <aid>-<version>.zip and <aid>-<version>.zip.asc
# 2. verifies the ZIP signature with the public keys bundled in SLCore, and stops on failure
# 3. writes the SHA-256 and size of every file under plugin/ and resources/
#
# Requires: curl, gpg, unzip, jq, sha256sum. BINARIES_URL overrides https://binaries.sonarsource.com (tests only).
set -euo pipefail

if [[ $# -lt 2 || $# -gt 3 ]]; then
  echo "Usage: $0 <pluginKey> <version> [<artifactId>]" >&2
  exit 2
fi
plugin_key=$1
version=$2

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
ondemand="$root/backend/core/src/main/resources/ondemand"
base_url=${BINARIES_URL:-https://binaries.sonarsource.com}
artifact_id=${3:-sonar-${plugin_key}-plugin-zip}
url="$base_url/Distribution/$artifact_id/$artifact_id-$version"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

echo "Downloading $url.zip"
curl --fail --silent --show-error --location --output "$work/plugin.zip" "$url.zip"
curl --fail --silent --show-error --location --output "$work/plugin.zip.asc" "$url.zip.asc"

echo "Verifying the signature"
export GNUPGHOME="$work/gnupg"
mkdir -m 700 "$GNUPGHOME"
gpg --batch --quiet --import "$ondemand/sonarsource-public.key" "$ondemand/sonarsource-public-legacy.key"
if ! gpg --batch --quiet --verify "$work/plugin.zip.asc" "$work/plugin.zip"; then
  echo "The signature of $artifact_id-$version.zip is not valid, nothing was written" >&2
  exit 1
fi

echo "Hashing the content"
mkdir "$work/content"
unzip -q "$work/plugin.zip" -d "$work/content"
jars=("$work"/content/plugin/*.jar)
if [[ ${#jars[@]} -ne 1 || ! -f ${jars[0]} ]]; then
  echo "Expected exactly one JAR under plugin/ in the ZIP" >&2
  exit 1
fi

entry() { # <file> <path in the manifest>
  local hash size
  hash=$(sha256sum "$1" | cut -d' ' -f1)
  size=$(wc -c < "$1" | tr -d ' ')
  jq -n --arg path "$2" --arg hash "$hash" --argjson size "$size" '{path: $path, hash: $hash, size: $size}'
}

jar_entry=$(entry "${jars[0]}" "plugin/$(basename "${jars[0]}")")
resources='[]'
if [[ -d "$work/content/resources" ]]; then
  resources=$(
    cd "$work/content/resources"
    find . -type f | sed 's|^\./||' | LC_ALL=C sort | while IFS= read -r file; do
      entry "$work/content/resources/$file" "$file" || exit 1
    done | jq -s '.'
  )
fi

target="$ondemand/$plugin_key.resources.json"
jq -n --arg version "$version" --argjson jar "$jar_entry" --argjson resources "$resources" \
  '{version: $version, jar: $jar, resources: $resources}' > "$work/manifest.json"
mv "$work/manifest.json" "$target"
echo "Written $target"
