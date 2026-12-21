# The functions that reach the network, or start a program that could: sockets, name and address
# lookup, the resolver, network interfaces, the name and id of the host, remote execution, RPC,
# new processes. Whole names, as an extended regular expression in NETWORK. The scripts that use
# it compare names without the decorations the C libraries add: leading underscores, the "_chk"
# of fortified functions and symbol versions, so __recv_chk counts as recv and __res_init as
# res_init. Read by occt/check-symbols.sh (static libraries) and check-imports.sh (the library
# that the app loads).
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
