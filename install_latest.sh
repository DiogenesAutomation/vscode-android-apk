#!/data/data/com.termux/files/usr/bin/bash
set -e
cd "$(dirname "$0")"

echo "[1/2] Building APK..."
bash build.sh

DEST="/storage/emulated/0/Download/codeview-tabs.apk"
mkdir -p "$(dirname "$DEST")"
cp -f build/codeview.apk "$DEST"

echo "[2/2] Opening installer for $DEST"
if [ -f "$DEST" ]; then
  am start -a android.intent.action.VIEW \
    -d "file://$DEST" \
    -t "application/vnd.android.package-archive"
else
  echo "ERROR: APK not found at $DEST"
  exit 1
fi
