#!/usr/bin/env bash
# Tests check-symbols.sh on planted object files, so that its checks are known to work with
# the compiler, archiver and nm they are used with. native/scripts/build-occt.sh runs it before
# it checks OCCT:
#
#   native/scripts/occt/test-check-symbols.sh <nm> <ar> <C compiler> [compiler options ...]
#
# Exit status 0 if every case behaves as expected.
set -euo pipefail

if [ $# -lt 3 ]; then
    echo "usage: test-check-symbols.sh <nm> <ar> <C compiler> [compiler options ...]" >&2
    exit 2
fi
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
NM="$1"
AR="$2"
shift 2
CC=("$@")
export LC_ALL=C

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
fail() {
    echo "FAILED: $*" >&2
    exit 1
}
names() { "$NM" --undefined-only "$1" | awk 'NF >= 2 && $(NF - 1) ~ /^[A-Za-z]$/ { print $NF }' | sort -u; }

# Network functions called the way OCCT's own code would call them. The C libraries hand
# some of them out under other names: fortified (__recv_chk), renamed (__res_init).
cat > "$TMP/network.c" << 'EOF'
#define _GNU_SOURCE
#include <netdb.h>
#include <resolv.h>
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
    r += recvfrom(s, data, n, 0, NULL, NULL);
    r += gethostname(name, n);
    r += getaddrinfo(name, NULL, NULL, &info);
    r += res_init();
#ifdef __GLIBC__
    r += gethostid();
#endif
    r += system(name);
    return r + (popen(name, "r") != NULL) + data[0];
}
EOF
# A harmless object: C functions and a function of the C++ runtime (as a compiler names it)
cat > "$TMP/harmless.c" << 'EOF'
#include <stdio.h>
#include <string.h>
extern void runtime_function(void) __asm__("_ZNSt6thread6detachEv");
extern void ndk_sort(void) __asm__("_ZNSt6__ndk16__sortIRNS_6__lessIiiEEPiEEvT0_S5_T_");
extern void ndk_stream(void) __asm__("_ZTv0_n24_NSt6__ndk113basic_istreamIcNS_11char_traitsIcEEED0Ev");
extern void ndk_iostream(void) __asm__("_ZThn16_NSt6__ndk114basic_iostreamIcNS_11char_traitsIcEEED1Ev");
size_t harmless(char* d, const char* s, size_t n)
{
    runtime_function();
    ndk_sort();
    ndk_stream();
    ndk_iostream();
    memmove(d, s, n);
    printf("%s\n", d);
    return strlen(d);
}
EOF
"${CC[@]}" -O2 -U_FORTIFY_SOURCE -D_FORTIFY_SOURCE=2 -c "$TMP/network.c" -o "$TMP/network.o"
"${CC[@]}" -O2 -c "$TMP/harmless.c" -o "$TMP/harmless.o"
"$AR" rcs "$TMP/libplanted.a" "$TMP/harmless.o" "$TMP/network.o"
"$AR" rcs "$TMP/libharmless.a" "$TMP/harmless.o"
"$AR" rcs "$TMP/libempty.a"

CHECK="$HERE/check-symbols.sh"
run() { # <expected exit status> <case> <check-symbols.sh arguments ...>
    local expected="$1" what="$2" status=0
    shift 2
    "$CHECK" "$NM" "$TMP/report" "$@" > "$TMP/out.txt" 2>&1 || status=$?
    [ "$status" -eq "$expected" ] || { cat "$TMP/out.txt" >&2; fail "$what: exit status $status, expected $expected"; }
}

# 1. Every planted reference is reported, whatever form the C library gave it.
planted="$(names "$TMP/network.o" | comm -23 - <(names "$TMP/harmless.o") \
    | grep -Exv '__stack_chk_fail|__stack_chk_guard|_GLOBAL_OFFSET_TABLE_' || true)"
[ "$(echo "$planted" | wc -w)" -ge 8 ] || fail "too few planted references: $planted"
echo "$planted" | grep -q '_chk$' || fail "no fortified reference was planted: $planted"
run 1 "planted network functions" - "$TMP/libplanted.a"
for name in $planted; do
    grep -Eq " $name\$" "$TMP/out.txt" || { cat "$TMP/out.txt" >&2; fail "$name was not reported"; }
done
echo "ok: all planted references reported:" $planted

# 2. A harmless library passes.
run 0 "harmless library" - "$TMP/libharmless.a"
echo "ok: harmless library passes"

# 3. With a list of imports: a library that needs only listed C names passes (the C++
# runtime's names need no entry), one that needs another name does not.
names "$TMP/harmless.o" | grep -v '^_Z' > "$TMP/all.txt"
grep -q . "$TMP/all.txt" || fail "the harmless object needs no C names"
printf '# comment\n\n' | cat - "$TMP/all.txt" > "$TMP/imports.txt"
run 0 "all imports listed" "$TMP/imports.txt" "$TMP/libharmless.a"
missing="$(sed -n 1p "$TMP/all.txt")"
grep -vx "$missing" "$TMP/all.txt" > "$TMP/imports.txt" || true
run 1 "an import not listed" "$TMP/imports.txt" "$TMP/libharmless.a"
grep -Eq "^  $missing\$" "$TMP/out.txt" || { cat "$TMP/out.txt" >&2; fail "$missing was not reported"; }
echo "ok: list of imports applied ($missing reported when missing)"

# 4. An external C++ function with a std:: argument and an invalid mangled
# name must both fail, even when every C name is listed.
cat > "$TMP/external.c" << 'EOF'
extern void asio_connect(void) __asm__("_ZN4asio6detail10socket_ops7connectEiPKvmRNSt3__110error_codeE");
extern void invalid(void) __asm__("_Zinvalid");
void external(void) { asio_connect(); invalid(); }
EOF
"${CC[@]}" -O2 -c "$TMP/external.c" -o "$TMP/external.o"
names "$TMP/external.o" > "$TMP/names.txt"
grep -v '^_Z' "$TMP/names.txt" > "$TMP/imports.txt" || true
run 1 "external C++ function" "$TMP/imports.txt" "$TMP/external.o"
for name in _ZN4asio6detail10socket_ops7connectEiPKvmRNSt3__110error_codeE _Zinvalid; do
    grep -Fxq "  $name" "$TMP/out.txt" || { cat "$TMP/out.txt" >&2; fail "$name was not reported"; }
done
echo "ok: external C++ and invalid mangled names reported"

# 5. Files in which nm finds nothing do not pass.
run 2 "empty library" - "$TMP/libempty.a"
echo "ok: empty library is an error"
