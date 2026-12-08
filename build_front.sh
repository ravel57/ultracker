#!/bin/bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FRONT_DIR="$SCRIPT_DIR/frontend"
STATIC_DIR="$SCRIPT_DIR/backend/src/main/resources/static"

cd "$FRONT_DIR" || exit 1

npm install
npm run build

if [ -d "./dist" ]; then
    mkdir -p "$STATIC_DIR"
    rm -rf "${STATIC_DIR:?}/"*
    cp -r "./dist/"* "$STATIC_DIR/"
else
    echo "Building error" >&2
    exit 1
fi
