#!/usr/bin/env bash
# Fetches the source code of Bambu Studio - the slicing engine ("libslic3r") is taken from
# it - in exactly the version this project is built against, and applies the patches from
# native/patches that make the engine build without the desktop user interface.
#
#   native/scripts/fetch-sources.sh
#
# The sources end up in native/.work/src/BambuStudio (about 600 MB). Set BAMBUSTUDIO_URL to
# clone from another location, e.g. a local mirror.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="${SLICY_WORK_DIR:-$ROOT/.work}"
TAG="v02.09.02.65"
COMMIT="7aff212e8ab491fb29065973e65de5e5fe0918b8"
URL="${BAMBUSTUDIO_URL:-https://github.com/bambulab/BambuStudio.git}"
DEST="$WORK/src/BambuStudio"

if [ -d "$DEST/.git" ]; then
    echo "Sources are already there: $DEST"
else
    mkdir -p "$(dirname "$DEST")"
    # the large files of the repository (pictures, 3D models of the desktop app) are not needed
    GIT_LFS_SKIP_SMUDGE=1 git clone --depth 1 --branch "$TAG" "$URL" "$DEST"
fi

cd "$DEST"
HEAD_COMMIT="$(git rev-parse HEAD)"
if [ "$HEAD_COMMIT" != "$COMMIT" ]; then
    echo "error: $DEST is at revision $HEAD_COMMIT, expected $COMMIT ($TAG)" >&2
    exit 1
fi

for patch in "$ROOT"/patches/*.patch; do
    if git apply --reverse --check "$patch" 2> /dev/null; then
        echo "Already applied: $(basename "$patch")"
    else
        git apply --whitespace=nowarn "$patch"
        echo "Applied: $(basename "$patch")"
    fi
done
