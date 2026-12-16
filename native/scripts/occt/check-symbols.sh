#!/usr/bin/env bash
# Checks what static libraries refer to; native/scripts/build-occt.sh runs it on OCCT:
#
#   native/scripts/occt/check-symbols.sh <nm> <report> <imports list | -> <library.a | object.o> ...
#
# 1. No object file may refer to a function that reaches the network, or that starts a
#    program that could: sockets, name and address lookup, the resolver, network interfaces,
#    the name and id of the host, remote execution, RPC, new processes. Names are compared
#    without the decorations the C libraries add: leading underscores, the "_chk" of fortified
#    functions and symbol versions, so __recv_chk counts as recv and __res_init as res_init.
# 2. With an imports list: every C name the libraries need from outside (referred to, defined
#    in none of them) has to be on that list of reviewed names. Mangled C++ names (_Z...) are
#    not listed: they are the C++ runtime's, which has no network functions; whatever the
#    runtime itself needs from the C library is checked where the runtime is linked.
#
# Writes <report>.undefined.txt (every reference, as "library:object: U name") and
# <report>.imports.txt (the names needed from outside). Exit status: 0 passed, 1 a check
# failed, 2 the symbols could not be listed.
set -euo pipefail

if [ $# -lt 4 ]; then
    echo "usage: check-symbols.sh <nm> <report> <imports list | -> <library.a | object.o> ..." >&2
    exit 2
fi
NM="$1"
REPORT="$2"
IMPORTS="$3"
shift 3
export LC_ALL=C

# Whole names, extended regular expression
NETWORK='socket|socketpair|connect|bind|listen|accept4?|shutdown|sockatmark|isfdtype'
NETWORK="$NETWORK|send(to|msg|mmsg)?|recv(from|msg|mmsg)?|[gs]etsockopt|getsockname|getpeername"
NETWORK="$NETWORK|getaddrinfo(_a)?|freeaddrinfo|gai_[a-z_]+|getnameinfo|herror|hstrerror|h_errno_location"
NETWORK="$NETWORK|gethost[a-z0-9_]*|sethost[a-z]*|endhostent|getdomainname|setdomainname"
NETWORK="$NETWORK|getnet[a-z0-9_]*|setnet[a-z]*|endnet[a-z]*|innetgr"
NETWORK="$NETWORK|getserv[a-z0-9_]*|setservent|endservent|getproto[a-z0-9_]*|setprotoent|endprotoent"
NETWORK="$NETWORK|getrpc[a-z0-9_]*|setrpcent|endrpcent"
NETWORK="$NETWORK|res_[a-z0-9_]+|dn_[a-z_]+|ns_[a-z_]+|inet6?_[a-z_]+"
NETWORK="$NETWORK|getifaddrs|freeifaddrs|if_[a-z_]+|ether_[a-z_]+"
NETWORK="$NETWORK|rcmd(_af)?|rexec(_af)?|rresvport(_af)?|i?ruserok(_af)?|ruserpass"
NETWORK="$NETWORK|clnt[a-z_]*|svc[a-z_]*|pmap_[a-z_]+|callrpc|registerrpc|bindresvport[a-z0-9_]*|get_myaddress|getrpcport"
NETWORK="$NETWORK|system|popen|fork|vfork|posix_spawnp?|execl[ep]?|execv[ep]?|execvpe|fexecve"

# Only the lines of symbols ("<file>:<object>: <value> <type> <name>"): GNU nm puts a line with
# the name of each archive in between.
symbols() { awk 'NF >= 2 && $(NF - 1) ~ /^[A-Za-z]$/'; }
"$NM" -A --undefined-only "$@" 2> "$REPORT.nm.log" | symbols > "$REPORT.undefined.txt" \
    || { cat "$REPORT.nm.log" >&2; exit 2; }
# global and weak definitions only: a local function of the same name satisfies no reference
"$NM" -A --defined-only --extern-only "$@" 2>> "$REPORT.nm.log" | symbols > "$REPORT.defined.txt" \
    || { cat "$REPORT.nm.log" >&2; exit 2; }
# an nm that does not understand the files may list nothing and so let everything pass
if [ ! -s "$REPORT.undefined.txt" ] || [ ! -s "$REPORT.defined.txt" ]; then
    echo "error: $NM listed no symbols of $*" >&2
    exit 2
fi

FOUND="$(awk -v re="^($NETWORK)\$" '{
    name = $NF
    sub(/@.*$/, "", name)
    sub(/^_+/, "", name)
    sub(/_chk[0-9]*$/, "", name)
    if (name ~ re) print
}' "$REPORT.undefined.txt")"

awk '{ print $NF }' "$REPORT.undefined.txt" | sort -u > "$REPORT.referred.txt"
awk '{ print $NF }' "$REPORT.defined.txt" | sort -u > "$REPORT.defined-names.txt"
comm -23 "$REPORT.referred.txt" "$REPORT.defined-names.txt" > "$REPORT.imports.txt"
rm -f "$REPORT.referred.txt" "$REPORT.defined-names.txt" "$REPORT.defined.txt"

UNLISTED=""
if [ "$IMPORTS" != "-" ]; then
    UNLISTED="$(grep -v '^_Z' "$REPORT.imports.txt" \
        | comm -23 - <(sed 's/#.*//' "$IMPORTS" | tr -s '[:space:]' '\n' | sed '/^$/d' | sort -u) || true)"
fi

status=0
if [ -n "$FOUND" ]; then
    echo "error: functions that reach the network, or start programs that could, are referred to:" >&2
    echo "$FOUND" >&2
    status=1
fi
if [ -n "$UNLISTED" ]; then
    echo "error: the libraries need names from outside that are not in $IMPORTS:" >&2
    echo "$UNLISTED" | sed 's/^/  /' >&2
    echo "       Find out what each of them does ($REPORT.undefined.txt says which object" >&2
    echo "       refers to it). Add it to the list only if it neither reaches the network nor" >&2
    echo "       starts a program." >&2
    status=1
fi
exit "$status"
