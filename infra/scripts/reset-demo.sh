#!/usr/bin/env bash
# Explicit local DEMO reset — wipes ONLY local Docker volumes and restarts fresh.
set -euo pipefail
echo "WARNING: This deletes local RailSecure demo database, keys, and PDFs volumes."
read -r -p "Type RESET to continue: " confirm
if [ "${confirm}" != "RESET" ]; then
  echo "Aborted."
  exit 1
fi
docker compose -f infra/docker-compose.yml --profile scale down -v
echo "Volumes cleared. Run 'docker compose -f infra/docker-compose.yml up --build' to start clean."
