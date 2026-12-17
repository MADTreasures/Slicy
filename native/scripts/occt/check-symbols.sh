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
#    in none of them) has to be on that list of reviewed names. Mangled C++ names (_Z...) must
#    demangle to C++ runtime names. Check the runtime's own imports after the final link.
#
# Writes <report>.undefined.txt (every reference, as "library:object: U name") and
# <report>.imports.txt (the names needed from outside). With an imports list, also writes
# <report>.demangled.txt. Exit status: 0 passed, 1 a check failed, 2 a tool failed.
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
    # Use the NDK tool beside llvm-nm, or GNU c++filt for the host self-test.
    case "$NM" in
        *llvm-nm) CXXFILT="${NM%-nm}-cxxfilt" ;;
        *) CXXFILT=c++filt ;;
    esac
    "$CXXFILT" < "$REPORT.imports.txt" > "$REPORT.demangled.txt" || exit 2
    # Match only the start of the demangled name. A function in another namespace
    # can take arguments from std::. A name the demangler leaves intact fails too.
    UNLISTED="$(awk '
        FILENAME == ARGV[1] {
            sub(/#.*/, "")
            for (i = 1; i <= NF; i++) allowed[$i] = 1
            next
        }
        FILENAME == ARGV[2] { raw[++count] = $0; next }
        { name = raw[++seen] }
        name !~ /^_Z/ { if (!(name in allowed)) print name; next }
        # llvm-cxxfilt prints the return type of function templates and the
        # adjustment thunk prefix of iostream destructors before their namespace.
        /^void std::__ndk1::__sort</ { next }
        /^(non-)?virtual thunk to std::__ndk1::basic_(io|i|o)stream</ { next }
        !/^((typeinfo( name)?|vtable|VTT) for )?(std::|__cxxabiv1::|operator (new|delete)(\[\])?\()/ { print name }
        END { if (seen != count) exit 2 }
    ' "$IMPORTS" "$REPORT.imports.txt" "$REPORT.demangled.txt")" || exit 2
fi

status=0
if [ -n "$FOUND" ]; then
    echo "error: functions that reach the network, or start programs that could, are referred to:" >&2
    echo "$FOUND" >&2
    status=1
fi
if [ -n "$UNLISTED" ]; then
    echo "error: unapproved imports (C list: $IMPORTS, C++ runtime names only):" >&2
    echo "$UNLISTED" | sed 's/^/  /' >&2
    echo "       Find out what each of them does ($REPORT.undefined.txt says which object" >&2
    echo "       refers to it). Only add reviewed C names that neither reach the network nor" >&2
    echo "       start a program. Remove any unexpected C++ dependency." >&2
    status=1
fi
exit "$status"
