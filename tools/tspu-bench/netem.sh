#!/usr/bin/env bash
# Run inside a dedicated network namespace, never on a shared host interface.
set -euo pipefail
profile="${1:?clean or lte}"
port="${2:?observed TCP destination port}"
[[ "$port" =~ ^[0-9]+$ ]] && (( 10#$port >= 1 && 10#$port <= 65535 ))
[[ "$(readlink /proc/self/ns/net)" != "$(readlink /proc/1/ns/net)" ]]
case "$profile" in
    clean) delay=12.5ms; jitter=2.12ms; loss=0%; up=0; down=0 ;;
    lte) delay=27.5ms; jitter=10.61ms; loss=0.5%; up=5mbit; down=20mbit ;;
    *) exit 2 ;;
esac
ip link set lo up
ip link set lo mtu 1500
ethtool -K lo gro off gso off tso off
tc qdisc replace dev lo root handle 1: prio bands 3 priomap 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0
tc qdisc replace dev lo parent 1:2 handle 20: netem limit 8192 delay "$delay" "$jitter" distribution normal loss "$loss" rate "$up"
tc qdisc replace dev lo parent 1:3 handle 30: netem limit 8192 delay "$delay" "$jitter" distribution normal loss "$loss" rate "$down"
tc filter add dev lo parent 1: protocol ip flower ip_proto tcp dst_port "$port" classid 1:2
tc filter add dev lo parent 1: protocol ip flower ip_proto tcp src_port "$port" classid 1:3
