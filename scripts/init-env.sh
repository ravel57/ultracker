#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
target="${1:-$root/.env}"
if [[ -e "$target" || -L "$target" ]]; then
  printf '%s already exists.\n' "$target"
  exit 0
fi
umask 077
temp="$(mktemp "$(dirname "$target")/.ultracker-env.XXXXXX")"
trap 'rm -f -- "$temp"' EXIT
db_password="$(openssl rand -hex 24)"
keycloak_password="$(openssl rand -hex 24)"
jwt_secret="$(openssl rand -hex 32)"
sed \
  -e "s/^POSTGRES_PASSWORD=.*/POSTGRES_PASSWORD=$db_password/" \
  -e "s/^KC_ADMIN_PASSWORD=.*/KC_ADMIN_PASSWORD=$keycloak_password/" \
  -e '/^FRONTEND_PORT=/d' \
  "$root/.env.example" > "$temp"
printf '\nULTRACKER_JWT_SECRET=%s\n' "$jwt_secret" >> "$temp"
if ! ln -- "$temp" "$target"; then
  [[ -f "$target" ]] && exit 0
  exit 1
fi
printf 'Created %s\n' "$target"
