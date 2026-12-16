#!/bin/bash
# usage: adb.sh '["-s","x","shell","ls"]'  -> prints output (waits up to 60s)
B=$HOME/mnt/android/adb/bridge; id=$(date +%s%N)
printf '%s' "$1" > $B/cmd_$id.json.tmp && mv $B/cmd_$id.json.tmp $B/cmd_$id.json
for i in $(seq 1 ${2:-120}); do [ -f $B/out_$id.txt ] && { sleep 0.3; cat $B/out_$id.txt; exit 0; }; sleep 0.5; done; echo TIMEOUT
