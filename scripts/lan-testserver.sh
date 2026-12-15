#!/usr/bin/env bash
# Starts local stand-ins for the network services of a printer, to test without a printer:
#
#   * mosquitto as the MQTT broker (TLS 1.2, user "bblp", password = access code)
#   * vsftpd as the FTPS server (implicit TLS, TLS session reuse required on the data
#     channel, as on the printers)
#
#   scripts/lan-testserver.sh start <work dir>     writes <work dir>/it.properties
#   scripts/lan-testserver.sh stop  <work dir>
#
# Then run:  ./gradlew :printerlink:test -PprinterlinkIt=<work dir>/it.properties
#
# By default the servers listen on 127.0.0.1 and on ports of their own. The test that drives
# the whole app (app/src/test/.../JourneyTest.kt) needs them where the app looks for a printer:
# at an address of a private network and on the ports of the printers. For that, give this
# computer such an address and say so:
#
#   ip addr add 192.168.77.1/32 dev lo
#   LAN_HOST=192.168.77.1 MQTT_PORT=8883 FTP_PORT=990 scripts/lan-testserver.sh start <work dir>
#
# Needs mosquitto, vsftpd and openssl, and must run as root (vsftpd logs in a local
# user; the script creates the system user "bblp" for that). Meant for a throw-away
# development container, not for a normal PC.
set -euo pipefail

ACTION="${1:-}"
DIR="${2:-}"
if [ -z "$ACTION" ] || [ -z "$DIR" ]; then
    echo "usage: $0 start|stop <work dir>" >&2
    exit 2
fi
mkdir -p "$DIR"
DIR="$(cd "$DIR" && pwd)"

SERIAL="094TEST000000001"
ACCESS_CODE="12345678"
LAN_HOST="${LAN_HOST:-127.0.0.1}"
MQTT_PORT="${MQTT_PORT:-18883}"
FTP_PORT="${FTP_PORT:-10990}"

stop_servers() {
    for name in mosquitto vsftpd; do
        if [ -f "$DIR/$name.pid" ]; then
            kill "$(cat "$DIR/$name.pid")" 2> /dev/null || true
            rm -f "$DIR/$name.pid"
        fi
    done
}

if [ "$ACTION" = "stop" ]; then
    stop_servers
    exit 0
fi
if [ "$ACTION" != "start" ]; then
    echo "unknown action: $ACTION" >&2
    exit 2
fi

stop_servers

# Both services give up root rights (users "mosquitto" and "bblp"), so every directory on
# the way to the work dir has to be searchable for other users.
probe="$DIR"
while [ "$probe" != "/" ]; do
    case "$(stat -c '%A' "$probe")" in
        *x | *t) ;;
        *)
            echo "error: $probe is not accessible for other users - choose another work dir" >&2
            exit 1
            ;;
    esac
    probe="$(dirname "$probe")"
done

mkdir -p "$DIR/certs" "$DIR/ftp" "$DIR/empty"
chmod 755 "$DIR" "$DIR/certs" "$DIR/empty"

# --- certificates: a test CA and a "printer" certificate whose common name is the serial
if [ ! -f "$DIR/certs/printer.crt" ]; then
    openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -subj "/C=XX/O=Slicy Test/CN=Slicy Test CA" \
        -keyout "$DIR/certs/ca.key" -out "$DIR/certs/ca.crt" 2> /dev/null
    openssl req -newkey rsa:2048 -nodes -subj "/C=XX/O=Slicy Test/CN=$SERIAL" \
        -keyout "$DIR/certs/printer.key" -out "$DIR/certs/printer.csr" 2> /dev/null
    printf 'basicConstraints=CA:FALSE\nkeyUsage=digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\n' > "$DIR/certs/ext.cnf"
    openssl x509 -req -in "$DIR/certs/printer.csr" -CA "$DIR/certs/ca.crt" -CAkey "$DIR/certs/ca.key" \
        -CAcreateserial -days 3650 -extfile "$DIR/certs/ext.cnf" -out "$DIR/certs/printer.crt" 2> /dev/null
    # a second certificate with another serial number, for the mismatch tests
    openssl req -newkey rsa:2048 -nodes -subj "/C=XX/O=Slicy Test/CN=094OTHER00000002" \
        -keyout "$DIR/certs/other.key" -out "$DIR/certs/other.csr" 2> /dev/null
    openssl x509 -req -in "$DIR/certs/other.csr" -CA "$DIR/certs/ca.crt" -CAkey "$DIR/certs/ca.key" \
        -CAcreateserial -days 3650 -extfile "$DIR/certs/ext.cnf" -out "$DIR/certs/other.crt" 2> /dev/null
fi
chmod 644 "$DIR"/certs/*.crt
chmod 640 "$DIR"/certs/*.key
FINGERPRINT="$(openssl x509 -in "$DIR/certs/printer.crt" -noout -fingerprint -sha256 | cut -d= -f2 | tr -d ':' | tr 'A-F' 'a-f')"

# --- MQTT broker
rm -f "$DIR/mosquitto.passwd"
mosquitto_passwd -b -c "$DIR/mosquitto.passwd" bblp "$ACCESS_CODE" 2> /dev/null
if id mosquitto > /dev/null 2>&1; then
    chown mosquitto "$DIR/mosquitto.passwd" "$DIR/certs/printer.key" 2> /dev/null || true
fi
chmod 600 "$DIR/mosquitto.passwd"
cat > "$DIR/mosquitto.conf" << EOF
per_listener_settings false
allow_anonymous false
password_file $DIR/mosquitto.passwd
persistence false
log_dest file $DIR/mosquitto.log
log_type error
log_type warning
log_type notice
listener $MQTT_PORT $LAN_HOST
certfile $DIR/certs/printer.crt
keyfile $DIR/certs/printer.key
tls_version tlsv1.2
EOF
: > "$DIR/mosquitto.log"
chmod 666 "$DIR/mosquitto.log"
mosquitto -c "$DIR/mosquitto.conf" > "$DIR/mosquitto.out" 2>&1 &
echo $! > "$DIR/mosquitto.pid"

# --- FTPS server
if ! id bblp > /dev/null 2>&1; then
    useradd --no-create-home --home-dir "$DIR/ftp" --shell /bin/sh bblp
fi
usermod --home "$DIR/ftp" bblp > /dev/null 2>&1 || true
echo "bblp:$ACCESS_CODE" | chpasswd
chown bblp "$DIR/ftp"
chmod 755 "$DIR/ftp"
cat > "$DIR/vsftpd.conf" << EOF
listen=YES
listen_ipv6=NO
listen_address=$LAN_HOST
listen_port=$FTP_PORT
background=NO
anonymous_enable=NO
local_enable=YES
write_enable=YES
local_umask=022
local_root=$DIR/ftp
chroot_local_user=YES
allow_writeable_chroot=YES
secure_chroot_dir=$DIR/empty
check_shell=NO
seccomp_sandbox=NO
ssl_enable=YES
implicit_ssl=YES
force_local_logins_ssl=YES
force_local_data_ssl=YES
require_ssl_reuse=YES
strict_ssl_read_eof=YES
ssl_ciphers=HIGH
rsa_cert_file=$DIR/certs/printer.crt
rsa_private_key_file=$DIR/certs/printer.key
pasv_enable=YES
pasv_min_port=50100
pasv_max_port=50200
pasv_address=$LAN_HOST
xferlog_enable=YES
vsftpd_log_file=$DIR/vsftpd.log
log_ftp_protocol=YES
xferlog_std_format=NO
EOF
vsftpd "$DIR/vsftpd.conf" > "$DIR/vsftpd.out" 2>&1 &
echo $! > "$DIR/vsftpd.pid"

sleep 1
for name in mosquitto vsftpd; do
    if ! kill -0 "$(cat "$DIR/$name.pid")" 2> /dev/null; then
        echo "$name did not start:" >&2
        cat "$DIR/$name.out" "$DIR/$name.log" 2> /dev/null >&2 || true
        exit 1
    fi
done

cat > "$DIR/it.properties" << EOF
host=$LAN_HOST
mqttPort=$MQTT_PORT
ftpPort=$FTP_PORT
serial=$SERIAL
accessCode=$ACCESS_CODE
certSha256=$FINGERPRINT
caPem=$DIR/certs/ca.crt
otherCertPem=$DIR/certs/other.crt
ftpRoot=$DIR/ftp
EOF
echo "Test servers are running. Configuration: $DIR/it.properties"
