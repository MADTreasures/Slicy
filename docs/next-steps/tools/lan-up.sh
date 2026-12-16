#!/bin/bash
# (Re)start the LAN stand-in printer servers after a container restart. Idempotent.
# Instance 1: 192.168.77.1 (.work/lan)  - printerlink tests (NET tree)
# Instance 2: 192.168.77.2 (.work/lan2) APP tree; 3: 192.168.77.3 (.work/lan3) GL tree; 4: 192.168.77.4 (.work/lan4) APP2 tree; 5: .5 (.work/lan5) MAIN; 6: .6 (.work/lan6) PAINT tree
for spec in "192.168.77.1 /home/user/Slicy/.work/lan" "192.168.77.2 /home/user/Slicy/.work/lan2" "192.168.77.3 /home/user/Slicy/.work/lan3" "192.168.77.4 /home/user/Slicy/.work/lan4" "192.168.77.5 /home/user/Slicy/.work/lan5" "192.168.77.6 /home/user/Slicy/.work/lan6"; do
  set -- $spec; IP=$1; L=$2
  [ -f $L/mosquitto.conf ] || continue
  ip -4 addr show lo | grep -q "$IP/32" || ip addr add $IP/32 dev lo
  if ! ss -ltn | grep -q "$IP:8883 "; then
    setsid nohup mosquitto -c $L/mosquitto.conf > $L/mosquitto.out 2>&1 < /dev/null &
    echo $! > $L/mosquitto.pid
  fi
  if ! ss -ltn | grep -q "$IP:990 "; then
    setsid nohup vsftpd $L/vsftpd.conf > $L/vsftpd.out 2>&1 < /dev/null &
    echo $! > $L/vsftpd.pid
  fi
done
sleep 1
ss -ltnp | grep -E '192.168.77.[1-6]:(8883|990)'
