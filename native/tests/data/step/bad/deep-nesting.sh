#!/bin/sh
# Writes a STEP file to standard output whose one entity holds lists nested <levels> deep:
#
#   native/tests/data/step/bad/deep-nesting.sh [levels] > deep-nesting.step
#
# OCCT 7.6 reads nested lists recursively, with roughly 130 bytes of stack per level on x86-64
# and on arm64. The default, 200000 levels (a file of 400 KB), overflows stacks of up to about
# 25 MB; with a larger stack OCCT rejects the file. ../README.md says more.
set -eu
levels="${1:-200000}"
case "$levels" in
    '' | *[!0-9]*) echo "usage: deep-nesting.sh [levels]" >&2; exit 2 ;;
esac
printf '%s\n' "ISO-10303-21;" "HEADER;" "FILE_DESCRIPTION(('Slicy test data: nested lists'),'2;1');" \
    "FILE_NAME('deep-nesting.step','2025-01-01T00:00:00',('Slicy test data'),('Slicy'),'','','');" \
    "FILE_SCHEMA(('AUTOMOTIVE_DESIGN { 1 0 10303 214 1 1 1 1 }'));" "ENDSEC;" "DATA;"
printf "#1 = CARTESIAN_POINT('',"
head -c "$levels" /dev/zero | tr '\0' '('
head -c "$levels" /dev/zero | tr '\0' ')'
printf '%s\n' ");" "ENDSEC;" "END-ISO-10303-21;"
