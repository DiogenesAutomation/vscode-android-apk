#!/data/data/com.termux/files/usr/bin/bash
# Builds the WebView wrapper APK entirely on-device in Termux.
# Requires: pkg install aapt ecj dx apksigner openjdk-17
set -e
cd "$(dirname "$0")"

for t in aapt ecj apksigner keytool; do
    command -v "$t" >/dev/null || { echo "Missing '$t'. Run: pkg install aapt ecj apksigner openjdk-17 dx"; exit 1; }
done
DEXER=$(command -v d8 || command -v dx) || { echo "Missing dexer. Run: pkg install dx"; exit 1; }

# Prefer a full platform jar (contains resources.arsc, needed by aapt).
ANDROID_JAR="$PWD/android-28.jar"
[ -f "$ANDROID_JAR" ] || ANDROID_JAR="$PREFIX/share/java/android.jar"
[ -f "$ANDROID_JAR" ] || ANDROID_JAR="$PREFIX/share/aapt/android.jar"
[ -f "$ANDROID_JAR" ] || { echo "android.jar not found. Download: curl -fLo android-28.jar https://github.com/Sable/android-platforms/raw/master/android-28/android.jar"; exit 1; }

rm -rf build obj
mkdir -p build obj

echo "[1/5] Packaging resources..."
aapt package -f -M AndroidManifest.xml -I "$ANDROID_JAR" -F build/app.unsigned.apk

echo "[2/5] Compiling Java..."
ecj -classpath "$ANDROID_JAR" -d obj $(find src -name '*.java')

echo "[3/5] Dexing..."
case "$DEXER" in
    *d8) "$DEXER" --release --lib "$ANDROID_JAR" --output build $(find obj -name '*.class') ;;
    *)   "$DEXER" --dex --output=build/classes.dex obj ;;
esac

echo "[4/5] Adding classes.dex..."
(cd build && aapt add app.unsigned.apk classes.dex)

echo "[5/5] Signing..."
KS=debug.keystore
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -alias debug -storepass android \
    -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Debug"
apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
    --out build/codeview.apk build/app.unsigned.apk

echo
echo "Done: build/codeview.apk"
echo "Install with: termux-open build/codeview.apk"
