#!/bin/sh
set -e
if [ "${RUN_MIGRATIONS:-true}" = "true" ]; then
  node /app/migrate/migrate.mjs
fi
exec node /app/server.js
