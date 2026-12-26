#!/bin/sh
# ccpa_custom: owned -- audited & adopted from stock; part of the open CCPA userspace.
########################
# Copyright(c) 2014-2020 DongGuan HeWei Communication Technologies Co. Ltd.
# file    after_shutdown.sh
# brief
# author  Shi Kai
# version 1.0.0
# date    27Feb20
########################

saveLastLog() {
	lastLogPath=$1
	echo "[after_shutdown] saving last log to $lastLogPath"
	#if [ -e $lastLogPath ]; then
	#	return
	#fi
	echo "Save last log when reboot" > "$lastLogPath"
	df -h >> "$lastLogPath"
	cat /proc/meminfo >> "$lastLogPath"
	ps -l >> "$lastLogPath"
	echo y > /sys/module/printk/parameters/time
	dmesg | tail -n 1000 >> "$lastLogPath"
	tail -n 1000 /tmp/userspace.log >> "$lastLogPath"
	sync
}

#change USB to device mode

test -e /tmp/update_status && saveLastLog /var/log/box_last_reboot.log

sync

# The restart itself, by the watchdog. The kernel's own no longer resets this SoC: the adapter stopped
# answering and came back only when the watchdog ran out (bench, 2026-12-26: 127 to 139 s, idle or with
# a phone; sysrq "b", which skips the drivers' shutdown, 65 s; in the car after the app updates of
# 2026-12-01 and 2026-12-13). So the feeder goes, and a 5 s limit nobody feeds takes its place, waited
# for below: init's own next step is the kernel's restart, which would put the limit up to 128 s.
# Before the unmount, which takes /proc away from pkill. With no watchdog, the kernel's restart, as before.
pkill -9 -x watchdog
sleep 0.2
by_watchdog=0
watchdog -T 5 -t 60 /dev/watchdog && by_watchdog=1

echo "[after_shutdown] unmounting filesystems"
df -h |grep /data && umount /data
/bin/umount -a -r
[ "$by_watchdog" = 1 ] && sleep 8   # the reset lands in here
