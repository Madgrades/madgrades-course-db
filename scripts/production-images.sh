#!/usr/bin/env bash
# Prints the api-v2 and site-v2 images production runs, pinned by digest, as API_IMAGE= and
# SITE_IMAGE= lines for $GITHUB_ENV. Production follows each image's `latest` tag, so the checks
# run a release on the same code that will serve it. Needs Docker.
set -euo pipefail

digest() {
  docker pull --quiet "ghcr.io/madgrades/$1:latest" >/dev/null
  docker image inspect --format '{{index .RepoDigests 0}}' "ghcr.io/madgrades/$1:latest"
}

# Assigned first, so a failed pull stops the script.
api=$(digest api-v2)
site=$(digest site-v2)
echo "API_IMAGE=$api"
echo "SITE_IMAGE=$site"
