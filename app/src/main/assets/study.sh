#!/system/bin/sh
# يسجّل ما يحدث على الريسيفر أثناء عمل تطبيق آخر. قراءة فقط: لا يغيّر أي إعداد.
# الاستعمال: sh study.sh <package> <max_seconds> <name>
D="${SADA_D:-/data/local/tmp/sada_study}"
O="${SADA_O:-/sdcard/Download/Sada}"
PKG="$1"
MAX="${2:-600}"
NAME="$3"
W="$D/work"
RAW="$W/raw"
OUT="$W/out"
# أسطر قد تحوي كلمات سر أو أكواد تفعيل أو أرقام الجهاز: تُحذف من النتيجة
SECRET='password|passwd|cccam|newcamd|oscam|access_token|refresh_token|authorization:|bearer |activation.?(code|key)|licen[cs]e.?key|serialno|serial.?number|android_?id|mac.?addr|ethaddr|[.]mac]'

rm -rf "$W"
mkdir -p "$RAW" "$OUT" "$O" || { echo "error تعذّر إنشاء مجلد النتيجة" > "$D/state"; exit 1; }
rm -f "$D/stop"
echo $$ > "$D/pid"
echo "recording 0" > "$D/state"

sysfs() {
  for f in /sys/class/video/* /sys/class/tsync/* /sys/class/amaudio/* /sys/class/avsync_session*/* \
    /sys/module/amvideo/parameters/* /sys/module/aml_media/parameters/*; do
    if [ -f "$f" ] && [ -r "$f" ]; then
      echo "== $f"
      timeout 1 head -c 300 "$f"
      echo
    fi
  done 2>/dev/null
}

snapshot() {
  echo "##### $(date)"
  echo "## ps"; ps -A -o USER,PID,PPID,NAME,ARGS
  echo "## audio"; timeout 15 dumpsys audio
  echo "## audio_flinger"; timeout 15 dumpsys media.audio_flinger
  echo "## getprop"; getprop
  echo "## settings global"; settings list global
  echo "## settings system"; settings list system
  echo "## sysfs"; sysfs
  echo "## tcp"; cat /proc/net/tcp /proc/net/tcp6
  echo "## unix"; cat /proc/net/unix
}

sample() {
  echo "##### $(date) t=$1"
  echo "## focus"; timeout 5 dumpsys window | grep mCurrentFocus
  echo "## ps"; ps -A -o USER,PID,PPID,NAME,ARGS | grep -F -e shell -e app_process -e "$PKG"
  echo "## audio"; timeout 8 dumpsys audio | grep -i -E 'STREAM_(MUSIC|ALARM|SYSTEM)|Muted|streamVolume|Current:|piid|usage=' | head -n 90
  echo "## flinger"; timeout 8 dumpsys media.audio_flinger | grep -i -E 'standby|delay|latency|patch|dtv|tuner|usage|Output thread|Input thread' | head -n 90
  echo "## sysfs"; sysfs
  echo "## adb_tcp"; grep -i ':15B3 ' /proc/net/tcp /proc/net/tcp6
}

{
  echo "package: $PKG"
  echo "start: $(date)"
  echo "model: $(getprop ro.product.model) / $(getprop ro.product.device) / Android $(getprop ro.build.version.release)"
  echo "build: $(getprop ro.build.fingerprint)"
  echo "## pm path"; pm path "$PKG"
  echo "## package"; timeout 20 dumpsys package "$PKG"
  echo "## services"; timeout 10 service list
  echo "## sys class"; ls /sys/class
  echo "## dev"; ls -l /dev
} > "$RAW/info.txt" 2>&1

logcat -b main,system,crash,events -v threadtime -T 1 > "$RAW/logcat.txt" 2>/dev/null &
LOGPID=$!
snapshot > "$RAW/before.txt" 2>&1

: > "$RAW/samples.txt"
T0=$(date +%s)
T=0
while [ ! -f "$D/stop" ] && [ "$T" -lt "$MAX" ]; do
  echo "recording $T" > "$D/state"
  sample "$T" >> "$RAW/samples.txt" 2>&1
  sleep 4
  T=$(( $(date +%s) - T0 ))
  # حماية للمساحة
  SIZE=$(stat -c %s "$RAW/logcat.txt" 2>/dev/null || echo 0)
  [ "$SIZE" -gt 200000000 ] && break
done

echo "packing" > "$D/state"
kill "$LOGPID" 2>/dev/null
snapshot > "$RAW/after.txt" 2>&1
timeout 5 dmesg 2>&1 | tail -n 4000 > "$RAW/dmesg.txt"
echo "end: $(date)" >> "$RAW/info.txt"

for f in "$RAW"/*; do
  grep -a -v -i -E "$SECRET" "$f" > "$OUT/${f##*/}"
  # بعض إصدارات grep لا تعرف -a
  [ $? -gt 1 ] && grep -v -i -E "$SECRET" "$f" > "$OUT/${f##*/}"
  rm -f "$f"
done

FILE="$NAME.tar.gz"
if ! tar -czf "$O/$FILE" -C "$OUT" . 2>/dev/null; then
  FILE="$NAME.tar"
  tar -cf "$O/$FILE" -C "$OUT" . || { echo "error تعذّر ضغط النتيجة" > "$D/state"; exit 1; }
fi
SIZE=$(stat -c %s "$O/$FILE")
rm -rf "$W"
rm -f "$D/stop" "$D/pid"
echo "done $FILE $SIZE" > "$D/state"
