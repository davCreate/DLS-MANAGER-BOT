#!/usr/bin/env bash
# Builds signed release APKs on this machine and publishes them as a GitHub Release, which the in-app
# updater then offers to installed copies. Use this when the CI signing secrets are not configured.
#
#   scripts/release.sh 0.1.1 ["release notes"]
#
# Needs: keystore.properties + keystore/dls-release.jks (the key every installed copy was signed with),
# JAVA_HOME pointing at JDK 17, and an authenticated `gh` CLI. The key itself never leaves this machine.
set -euo pipefail
cd "$(dirname "$0")/.."

ver="${1:?usage: scripts/release.sh <major.minor.patch> [notes]}"
notes="${2:-}"
[[ "$ver" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "version must look like 1.2.3"; exit 1; }
[ -f keystore.properties ] || { echo "keystore.properties missing: cannot sign"; exit 1; }
IFS=. read -r major minor patch <<< "$ver"
code=$(( major * 10000 + minor * 100 + patch ))
tag="v$ver"
if gh release view "$tag" >/dev/null 2>&1; then echo "release $tag already exists"; exit 1; fi

./gradlew :core:test :app:testDebugUnitTest :app:assembleRelease -PappVersionName="$ver" -PappVersionCode="$code" --console=plain

out="build/release-$ver"; rm -rf "$out"; mkdir -p "$out"
for f in app/build/outputs/apk/release/*.apk; do
  abi=$(basename "$f" | sed -E 's/^app-(.*)-release\.apk$/\1/')
  dest="dls-autopilot-$ver-$abi.apk"
  cp "$f" "$out/$dest"
  (cd "$out" && sha256sum "$dest" > "$dest.sha256")
done
ls -l "$out"

target=$(git rev-parse HEAD)
if [ -n "$notes" ]; then
  gh release create "$tag" "$out"/* --target "$target" --title "DLS Autopilot $ver" --notes "$notes"
else
  gh release create "$tag" "$out"/* --target "$target" --title "DLS Autopilot $ver" --generate-notes
fi
