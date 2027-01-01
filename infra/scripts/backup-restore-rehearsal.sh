#!/usr/bin/env bash
# RailSecure v2 — Backup and restore rehearsal on a disposable database
# Run from WSL2 / bash with Docker Compose running.
set -euo pipefail

COMPOSE="docker compose -f infra/docker-compose.yml"
STAMP=$(date +%Y%m%d-%H%M%S)
BACKUP_FILE="tmp/railsecure-backup-${STAMP}.sql"
mkdir -p tmp

echo "1) Dumping PostgreSQL database to ${BACKUP_FILE}..."
${COMPOSE} exec -T postgres pg_dump -U railsecure -d railsecure > "${BACKUP_FILE}"

echo "2) Creating disposable verification database..."
${COMPOSE} exec -T postgres psql -U railsecure -d postgres -c "DROP DATABASE IF EXISTS railsecure_restore_check;"
${COMPOSE} exec -T postgres psql -U railsecure -d postgres -c "CREATE DATABASE railsecure_restore_check;"

echo "3) Restoring dump into railsecure_restore_check..."
${COMPOSE} exec -T postgres psql -U railsecure -d railsecure_restore_check < "${BACKUP_FILE}" > /dev/null

echo "4) Comparing row counts..."
ORIG=$(${COMPOSE} exec -T postgres psql -U railsecure -d railsecure -tAc "SELECT count(*) FROM tickets;")
REST=$(${COMPOSE} exec -T postgres psql -U railsecure -d railsecure_restore_check -tAc "SELECT count(*) FROM tickets;")
echo "Tickets count: original=${ORIG}, restored=${REST}"

if [ "${ORIG}" != "${REST}" ]; then
  echo "MISMATCH detected in restore rehearsal!"
  exit 1
fi

echo "5) Dropping disposable database..."
${COMPOSE} exec -T postgres psql -U railsecure -d postgres -c "DROP DATABASE railsecure_restore_check;"
echo "Backup & restore rehearsal PASSED (${BACKUP_FILE})."
