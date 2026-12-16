#!/usr/bin/env bash
# Runs the Gradle wrapper of a project tree; retries when Maven Central answers "429 Too Many Requests".
# usage: gw2.sh <project dir> <log name> <gradle args...>
DIR="$1"; shift
LOG="/tmp/claude-0/s/909065034985/scratchpad/work/$1.log"; shift
cd "$DIR" || exit 1
for attempt in 1 2 3 4 5 6 7 8; do
    if ./gradlew "$@" > "$LOG" 2>&1; then
        echo "GRADLE OK (attempt $attempt) - log: $LOG"
        exit 0
    fi
    if grep -q "status code 429\|Too Many Requests" "$LOG"; then
        echo "attempt $attempt: HTTP 429 from the repository, waiting"
        sleep $((20 * attempt))
        continue
    fi
    echo "GRADLE FAILED (attempt $attempt) - log: $LOG"
    exit 1
done
echo "GRADLE FAILED: still rate limited - log: $LOG"
exit 1
