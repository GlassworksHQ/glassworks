#!/system/bin/sh
# A trial of the adbd key check (frames/aqara-s1-plus/research/adb-keys.md, "The fix") on a panel where the frame agent
# has made the glassworks_adbd_auth module: its patched adbd runs for at most $1 seconds (default 900), then Aqara's
# adbd again. With the module's libadbd.so (its live-Allow fix, run 20f) that goes over /system/lib/libadbd.so too.
# RAM-only: tmpfs copies bind-mounted over them and two adbd restarts; no file on /system
# changes, and a reboot undoes it too. Not straight from /data: a bind mount keeps /data's nosuid, and the kernel then
# refuses init's switch into adbd's domain ("security_bounded_transition", run 20c). If adbd isn't running 60 s after
# the switch, Aqara's comes back at once. Every adb connection drops at each restart. Run it detached, as root, in the global mount
# namespace, from /data/local/tmp/gw20c/:
#   su -mm -c 'nohup sh /data/local/tmp/gw20c/trial.sh 900 </dev/null >/dev/null 2>&1 &'
# It ends early once /data/local/tmp/gw20c/done exists. Its log: /data/local/tmp/gw20c/log.
D=/data/local/tmp/gw20c
T=/dev/gw20c-adbd   # its own tmpfs: no nosuid
M=/data/adb/modules/glassworks_adbd_auth/system/bin/adbd
FIXED=a5648f6c772ca074d84b8b1fab332f58faf652dab30bcd47fc120fbb8657d16d
L=/data/adb/modules/glassworks_adbd_auth/system/lib/libadbd.so
LFIXED=df98428d6f6298a45efa2b27406b2e975ff3eac029da5aff3b5fa1cd20e850a0
W=${1:-900}
log() { echo "$(date +%s) $*" >> $D/log; }
h() { sha256sum "$1" 2>/dev/null | cut -c1-12; }
restart() { stop adbd; sleep 1; start adbd; }
back() { # adbd stopped first: the kernel won't unmount a file that a running adbd executes from (run 20d)
  stop adbd; sleep 2
  umount /system/bin/adbd 2>/dev/null || { sleep 2; umount /system/bin/adbd 2>/dev/null; }
  grep -q ' /system/lib/libadbd.so ' /proc/mounts && { umount /system/lib/libadbd.so 2>/dev/null || { sleep 2; umount /system/lib/libadbd.so 2>/dev/null; }; }
  umount $T 2>/dev/null; rmdir $T 2>/dev/null
  log "unmounted: /system/bin/adbd $(h /system/bin/adbd), /system/lib/libadbd.so $(h /system/lib/libadbd.so)"
  start adbd; sleep 5
  log "Aqara's adbd again: $(getprop init.svc.adbd), exe $(h /proc/$(pidof adbd)/exe)"
}
rm -f $D/done
[ "$(sha256sum $M 2>/dev/null | cut -d' ' -f1)" = "$FIXED" ] || { log "STOP: the module's adbd isn't the patched one"; exit 1; }
[ "$(sha256sum $L 2>/dev/null | cut -d' ' -f1)" = "$LFIXED" ] || { log "STOP: the module's libadbd.so isn't the patched one"; exit 1; }
grep -qE ' /system/(bin/adbd|lib/libadbd.so) ' /proc/mounts && { log "STOP: something is already mounted on adbd or libadbd.so"; exit 1; }
sleep 3   # let the adb shell that started this return first
mkdir -p $T && mount -t tmpfs -o mode=0755 gw20c-adbd $T && cp $M $T/adbd && chown 0:2000 $T/adbd && chmod 755 $T/adbd &&
  chcon u:object_r:adbd_exec:s0 $T/adbd && [ "$(sha256sum $T/adbd | cut -d' ' -f1)" = "$FIXED" ] ||
  { umount $T 2>/dev/null; rmdir $T 2>/dev/null; log "STOP: the tmpfs copy failed"; exit 1; }
cp $L $T/libadbd.so && chown 0:0 $T/libadbd.so && chmod 644 $T/libadbd.so && chcon u:object_r:system_lib_file:s0 $T/libadbd.so &&
  [ "$(sha256sum $T/libadbd.so | cut -d' ' -f1)" = "$LFIXED" ] ||
  { umount $T 2>/dev/null; rmdir $T 2>/dev/null; log "STOP: the tmpfs copy of libadbd.so failed"; exit 1; }
# adbd stopped while its library changes under it: a running adbd keeps the old mapping, and starts on both new files
stop adbd; sleep 1
mount -o bind $T/libadbd.so /system/lib/libadbd.so || { start adbd; umount $T; rmdir $T; log "STOP: bind mount of libadbd.so failed"; exit 1; }
mount -o bind $T/adbd /system/bin/adbd || { umount /system/lib/libadbd.so; start adbd; umount $T; rmdir $T; log "STOP: bind mount failed"; exit 1; }
log "mounted: /system/bin/adbd $(h /system/bin/adbd), /system/lib/libadbd.so $(h /system/lib/libadbd.so), $(ls -Z $T/adbd | cut -d' ' -f1) $(ls -Z $T/libadbd.so | cut -d' ' -f1)"
restart
i=0
while [ $i -lt "$W" ] && [ ! -e $D/done ]; do
  sleep 5; i=$((i + 5))
  case $i in 10|30|60) log "at ${i}s: adbd $(getprop init.svc.adbd), pid $(pidof adbd), exe $(h /proc/$(pidof adbd)/exe)" ;; esac
  [ $i = 60 ] && [ "$(getprop init.svc.adbd)" != running ] && { log "adbd isn't running at 60s: back now"; break; }
done
if [ -e $D/done ]; then log "ended early (done) at ${i}s"; elif [ $i -ge "$W" ]; then log "time's up at ${i}s"; fi
back
