#!/usr/bin/env bash
#
# Verifies that the published JAR of every pinned analyzer matches its PGP signature, with the public keys bundled in SLCore.
# The signatures are the ones backend/core/pom.xml downloads at build time, for the versions set in pom.xml.
# ZIP plugins are covered by update-ondemand-resources.sh.
#
#   scripts/verify-analyzer-signatures.sh
#
# Requires: curl, gpg. BINARIES_URL overrides https://binaries.sonarsource.com (tests only).
set -euo pipefail

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
ondemand="$root/backend/core/src/main/resources/ondemand"
base_url=${BINARIES_URL:-https://binaries.sonarsource.com}

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

export GNUPGHOME="$work/gnupg"
mkdir -m 700 "$GNUPGHOME"
gpg --batch --quiet --import "$ondemand/sonarsource-public.key" "$ondemand/sonarsource-public-legacy.key"

paths=$(sed -n 's|.*<url>https://binaries\.sonarsource\.com\(/.*\.jar\)\.asc</url>.*|\1|p' "$root/backend/core/pom.xml")
if [[ -z $paths ]]; then
  echo "No signature URL found in backend/core/pom.xml" >&2
  exit 1
fi

failures=()
for path in $paths; do
  # Replace each ${<name>.plugin.version} with the value of that property
  while [[ $path =~ \$\{([a-z]+\.plugin\.version)\} ]]; do
    property=${BASH_REMATCH[1]}
    version=$(sed -n "s|.*<$property>\(.*\)</$property>.*|\1|p" "$root/pom.xml")
    if [[ -z $version ]]; then
      echo "Property $property not found in pom.xml" >&2
      exit 1
    fi
    path=${path//"\${$property}"/$version}
  done

  name=${path##*/}
  echo "Verifying $name"
  if ! curl --fail --silent --show-error --location --retry 3 --output "$work/plugin.jar" "$base_url$path" ||
    ! curl --fail --silent --show-error --location --retry 3 --output "$work/plugin.jar.asc" "$base_url$path.asc" ||
    ! gpg --batch --quiet --verify "$work/plugin.jar.asc" "$work/plugin.jar"; then
    failures+=("$name")
  fi
  rm -f "$work/plugin.jar" "$work/plugin.jar.asc"
done

if [[ ${#failures[@]} -gt 0 ]]; then
  echo "Signature verification failed for:" >&2
  printf '  %s\n' "${failures[@]}" >&2
  exit 1
fi
echo "All signatures are valid"
