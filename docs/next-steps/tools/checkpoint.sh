#!/usr/bin/env bash
# Commits the current state of a tree with the required trailers. usage: checkpoint.sh <tree> <message> [push]
set -euo pipefail
TREE="$1"; MSG="$2"; PUSH="${3:-}"
cd "$TREE"
git add -A
if git diff --cached --quiet; then echo "nothing to commit in $TREE"; else
git commit -q -m "$MSG

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_015RVZQmVjGSvDpGqz6fKWPg"
git log -1 --oneline
fi
if [ "$PUSH" = "push" ]; then
  BR="$(git rev-parse --abbrev-ref HEAD)"
  [ "$BR" = "claude/brave-bell-7lvphu" ] || { echo "refusing to push branch $BR"; exit 1; }
  for i in 1 2 3 4; do
    if git push -u origin "$BR" 2>&1 | tail -2; then break; fi
    sleep $((2**i))
  done
fi
