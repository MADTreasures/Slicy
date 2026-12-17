#!/usr/bin/env bash
# Fetches the source code of Bambu Studio - the slicing engine ("libslic3r") is taken from
# it - in exactly the version this project is built against, and applies the patches from
# native/patches that make the engine build without the desktop user interface.
#
#   native/scripts/fetch-sources.sh
#   native/scripts/build-host.sh                                (Linux)
#   native/scripts/build-android-deps.sh [abi]                  (Android)
#   native/scripts/build-android.sh [abi]
#
# The sources end up in native/.work/src/BambuStudio (about 600 MB). The engine builds
# fetch OCCT separately through build-occt.sh, using a patch from this Bambu Studio tree.
# Set SLICY_WORK_DIR to relocate native/.work for all scripts. Set BAMBUSTUDIO_URL or
# OCCT_URL to clone from another location, e.g. a local mirror.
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

# A checkout made by Slicy 2.0 still has the STEP stub. Only replace these three files
# if they are byte-for-byte the old version. Build the new versions in a private index,
# so the user's index is untouched and the update applies as a single patch.
STEP_FILES=(src/libslic3r/CMakeLists.txt src/libslic3r/Format/STEP.{hpp,cpp})
STUB_SHA256=ef86cddf914dbc1d4b965c942dce1e11a37631410b78aa0c5d62035cf7c0ac36
upgrade_step() (
    tmp="$(mktemp -d)"
    trap 'rm -f "$tmp/index"; rmdir "$tmp"' EXIT
    export GIT_INDEX_FILE="$tmp/index"
    git read-tree HEAD
    git apply --cached --whitespace=nowarn "$1"
    git diff -R --no-ext-diff --no-textconv -- "${STEP_FILES[@]}" | git apply --whitespace=nowarn
)

for patch in "$ROOT"/patches/*.patch; do
    if git apply --reverse --check "$patch" 2> /dev/null; then
        echo "Already applied: $(basename "$patch")"
    elif [ "$(basename "$patch")" = bambustudio-headless.patch ] &&
         [ "$(sha256sum "${STEP_FILES[@]}" | sha256sum | cut -d ' ' -f 1)" = "$STUB_SHA256" ]; then
        upgrade_step "$patch"
        git apply --reverse --check "$patch"
        echo "Updated: $(basename "$patch")"
    else
        git apply --whitespace=nowarn "$patch"
        echo "Applied: $(basename "$patch")"
    fi
done
