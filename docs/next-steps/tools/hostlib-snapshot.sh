#!/bin/bash
# Copies the current PC build of the engine to /home/user/Slicy/.work/hostlib/<name> (for app tests in other trees).
set -euo pipefail
N="$1"; D=/home/user/Slicy/.work/hostlib/$N
[ -e "$D" ] && { echo "exists: $D"; exit 1; }
mkdir -p "$D"
cp /home/user/Slicy/native/.work/build/host/libslicy.so "$D/"
sha256sum "$D/libslicy.so" | tee "$D/SHA256"
nm -D --defined-only "$D/libslicy.so" | grep -c ' T ' | sed 's/^/exported text symbols: /'
