#!/usr/bin/env bash
# Installs protoc for building madgrades-verifier, whose build script compiles its config
# schema with prost-build. The runners have no protoc, so this pins a release of the official
# build and checks its SHA-256 before running anything from it.
#
# Usage: scripts/install-protoc.sh DIR
# Installs into DIR and, on GitHub Actions, points prost-build at it through PROTOC.
set -euo pipefail

version=37.0
sha256=afa8f4004b4c8f446c03359258f6819d57bf061e6a92d5d52b42949a28c6ba88
# Absolute, because Cargo runs build scripts from the package's directory.
dir=$(realpath -m "${1:?usage: install-protoc.sh DIR}")

zip="$dir/protoc.zip"
mkdir -p "$dir"
curl -fsSL --retry 3 -o "$zip" \
  "https://github.com/protocolbuffers/protobuf/releases/download/v$version/protoc-$version-linux-x86_64.zip"
echo "$sha256  $zip" | sha256sum -c --quiet -
unzip -q -o "$zip" -d "$dir"
rm "$zip"
"$dir/bin/protoc" --version

if [[ -n ${GITHUB_ENV:-} ]]; then
  echo "PROTOC=$dir/bin/protoc" >> "$GITHUB_ENV"
fi
