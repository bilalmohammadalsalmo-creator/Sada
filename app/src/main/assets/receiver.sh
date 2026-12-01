#!/system/bin/sh
# يجمع كود تطبيقات الريسيفر نفسه لمعرفة الأمر الذي يؤخّر به الصورة. قراءة فقط، ولا يأخذ بيانات أو إعدادات.
# الاستعمال: sh receiver.sh <name.tar.gz>
D="${SADA_D:-/data/local/tmp/sada_study}/receiver"
O="${SADA_O:-/sdcard/Download/Sada}"
NAME="$1"
rm -rf "$D"
mkdir -p "$D/out" "$O" || { echo "error تعذّر إنشاء مجلد النتيجة"; exit 1; }

{
  echo "build: $(getprop ro.build.fingerprint)"
  echo "## packages"; pm list packages -f | grep -i tosmart
  echo "## services"; service list | grep -i -E 'tosmart|dvb'
  echo "## jars"; ls -l /system/framework /system_ext/framework /product/framework /vendor/framework 2>/dev/null |
    grep -i -E 'tosmart|stb|dvb|^/'
} > "$D/out/info.txt" 2>&1

for PKG in com.tosmart.aurum com.tosmart.androidnservice; do
  for APK in $(pm path "$PKG" 2>/dev/null | sed 's/^package://'); do
    DEST="$D/out/$PKG"
    mkdir -p "$DEST"
    unzip -o -q "$APK" 'classes*.dex' -d "$DEST" >/dev/null 2>&1
    # بعض تطبيقات النظام يكون كودها بجانب الملف لا داخله
    ls "$DEST"/*.dex >/dev/null 2>&1 || cp "${APK%/*}"/oat/*/*.vdex "$DEST"/ 2>/dev/null
  done
done
for JAR in /system/framework/*.jar /system_ext/framework/*.jar /product/framework/*.jar; do
  case "${JAR##*/}" in
    *tosmart* | *Tosmart* | *stb* | *Stb* | *dvb* | *Dvb*) cp "$JAR" "$D/out/" 2>/dev/null ;;
  esac
done

if ! find "$D/out" -type f \( -name '*.dex' -o -name '*.vdex' -o -name '*.jar' \) | grep -q .; then
  rm -rf "$D"
  echo "error لم أجد كود تطبيق الريسيفر"
  exit 1
fi
if ! tar -czf "$O/$NAME" -C "$D/out" . 2>/dev/null; then
  rm -rf "$D"
  echo "error تعذّر ضغط النتيجة"
  exit 1
fi
rm -rf "$D"
echo "done $NAME $(stat -c %s "$O/$NAME")"
