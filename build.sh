#!/bin/sh
set -e
cd "$(dirname "$0")"
AJAR=sdk/android-10/android.jar
# --- version stamping -------------------------------------------------------
# VERSION file holds the NEXT build's versionCode; versionName is derived
# as 0.<code>-adas. Every successful build archives its signed APK to
# releases/ and bumps VERSION, so any earlier build can be reinstalled
# (adb install -d -r releases/<file>.apk) for fixing/troubleshooting.
VER_FILE=VERSION
VCODE=3
if [ -f "$VER_FILE" ]; then
  VCODE=$(awk -F= '/^code=/{print $2}' "$VER_FILE")
fi
[ -n "$VCODE" ] || VCODE=3
VNAME="0.$VCODE-adas"
VCODE="$VCODE" VNAME="$VNAME" python3 -c "
import os, re, pathlib
p = pathlib.Path('AndroidManifest.xml')
s = p.read_text()
s = re.sub(r'android:versionCode=\"[^\"]*\"', 'android:versionCode=\"' + os.environ['VCODE'] + '\"', s)
s = re.sub(r'android:versionName=\"[^\"]*\"', 'android:versionName=\"' + os.environ['VNAME'] + '\"', s)
p.write_text(s)
"
echo "== building version $VNAME (code $VCODE) =="
rm -rf build && mkdir -p build/classes build/dex

echo "== aapt2 compile res =="
aapt2 compile --dir res -o build/res.zip

echo "== aapt2 link (gen R) =="
aapt2 link -o build/app-unsigned.apk -I "$AJAR" \
  --manifest AndroidManifest.xml --min-sdk-version 26 --target-sdk-version 29 \
  --java build/gen -A assets build/res.zip

echo "== javac =="
find src build/gen -name '*.java' > build/sources.txt
javac --release 8 -cp "$AJAR:libs-compile/jsr305-3.0.2.jar:libs-compile/annotations-13.0.jar:libs-compile/okhttp-3.14.9.jar:libs-compile/okio-1.17.2.jar:libs-tflite/aar/classes.jar:libs-tflite/api/classes.jar" -d build/classes @build/sources.txt

echo "== d8 =="
jar cf build/classes.jar -C build/classes .
d8 --lib "$AJAR" --min-api 26 --output build/dex build/classes.jar libs-compile/okhttp-3.14.9.jar libs-compile/okio-1.17.2.jar libs-tflite/aar/classes.jar libs-tflite/api/classes.jar

echo "== add dex + native lib =="
python3 add_to_apk.py build/app-unsigned.apk build/dex/classes.dex lib/armeabi-v7a

echo "== sign (debug key, v1) =="
if [ ! -f debug.keystore ]; then
  keytool -genkeypair -keystore debug.keystore -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android -dname "CN=Android Debug,O=LocalRec,C=US"
fi
cp build/app-unsigned.apk build/fvision-adas.apk
jarsigner -keystore debug.keystore -storepass android -keypass android \
  -sigalg SHA256withRSA -digestalg SHA-256 build/fvision-adas.apk androiddebugkey
mkdir -p releases
cp build/fvision-adas.apk "releases/fvision-adas-v$VNAME-c$VCODE.apk"
echo "ARCHIVED releases/fvision-adas-v$VNAME-c$VCODE.apk"
NEXT=$((VCODE + 1))
printf "code=%s\n" "$NEXT" > "$VER_FILE"
echo "NEXT VERSION: 0.$NEXT-adas (code $NEXT)"
ls -lh releases/
echo "BUILT build/fvision-adas.apk"
ls -lh build/fvision-adas.apk
unzip -l build/fvision-adas.apk | grep -E "classes.dex|libuvccamera|assets/|AndroidManifest"
