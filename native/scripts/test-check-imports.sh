#!/usr/bin/env bash
# Tests check-imports.sh on planted libraries, so that it is known to work with the compiler and
# nm it is used with. native/scripts/build-android.sh runs it before it checks libslicy.so:
#
#   native/scripts/test-check-imports.sh <nm> <C compiler> [compiler options ...]
#
# Exit status 0 if every case behaves as expected.
set -euo pipefail

if [ $# -lt 2 ]; then
    echo "usage: test-check-imports.sh <nm> <C compiler> [compiler options ...]" >&2
    exit 2
fi
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
NM="$1"
shift
CC=("$@")
export LC_ALL=C

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
fail() {
    echo "FAILED: $*" >&2
    exit 1
}
imports() { "$NM" -D --undefined-only "$1" | awk 'NF >= 2 && $(NF - 1) ~ /^[A-Za-z]$/ { print $NF }' | sort -u; }
CHECK="$HERE/check-imports.sh"
run() { # <expected exit status> <case> <library>
    local expected="$1" what="$2" status=0
    "$CHECK" "$3" "$NM" > "$TMP/out.txt" 2>&1 || status=$?
    [ "$status" -eq "$expected" ] || { cat "$TMP/out.txt" >&2; fail "$what: exit status $status, expected $expected"; }
}

# Network and process functions, called the way the engine's code would call them. The C
# libraries hand some of them out under other names: fortified (__recv_chk) or versioned.
cat > "$TMP/network.c" << 'EOF'
#define _GNU_SOURCE
#include <netdb.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/socket.h>
#include <unistd.h>

long planted(int s, size_t n)
{
    char name[65], data[16];
    struct addrinfo* info = NULL;
    struct sockaddr address = {0};
    long r = socket(AF_INET, SOCK_STREAM, 0);
    r += connect(s, &address, sizeof address);
    r += recv(s, data, n, 0);
    r += gethostname(name, n);
    r += getaddrinfo(name, NULL, NULL, &info);
    r += fork();
    r += system(name);
    return r + (popen(name, "r") != NULL) + data[0];
}
EOF
# A harmless library: C functions only
cat > "$TMP/harmless.c" << 'EOF'
#include <stdio.h>
#include <string.h>
size_t harmless(char* d, const char* s, size_t n)
{
    memmove(d, s, n);
    printf("%s\n", d);
    return strlen(d);
}
EOF
"${CC[@]}" -O2 -fPIC -shared -U_FORTIFY_SOURCE -D_FORTIFY_SOURCE=2 "$TMP/network.c" -o "$TMP/libplanted.so"
"${CC[@]}" -O2 -fPIC -shared "$TMP/harmless.c" -o "$TMP/libharmless.so"

# 1. Every planted import is reported, whatever form the C library gave it.
planted="$(imports "$TMP/libplanted.so" | comm -23 - <(imports "$TMP/libharmless.so") \
    | grep -Ev '^__stack_chk_(fail|guard)(@.*)?$' || true)"
[ "$(echo "$planted" | wc -w)" -ge 7 ] || fail "too few planted imports: $planted"
run 1 "planted network functions" "$TMP/libplanted.so"
for name in $planted; do
    grep -Fxq "  $name" "$TMP/out.txt" || { cat "$TMP/out.txt" >&2; fail "$name was not reported"; }
done
echo "ok: all planted imports reported:" $planted

# 2. A harmless library passes.
run 0 "harmless library" "$TMP/libharmless.so"
echo "ok: harmless library passes"

# 3. A file that nm does not understand does not pass.
printf 'not a library\n' > "$TMP/libtext.so"
run 2 "a text file" "$TMP/libtext.so"
echo "ok: a file that is no library is an error"
