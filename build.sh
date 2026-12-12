#!/bin/bash
# Build app APK and desktop harness. Usage: ./build.sh [app|desk|all]
set -e
export PATH=/usr/lib/jvm/java-17-openjdk-arm64/bin:$PATH
BASE="$(cd "$(dirname "$0")" && pwd)"
AJAR=$BASE/tools/android34/android.jar
if [ ! -f "$AJAR" ]; then
  echo "[setup] fetching android.jar (API 34)..."
  mkdir -p "$BASE/tools/android34"
  python3 -c "import urllib.request; urllib.request.urlretrieve('https://raw.githubusercontent.com/Sable/android-platforms/master/android-34/android.jar', '$AJAR')"
fi
BT=/usr/lib/android-sdk/build-tools/29.0.3
R8=$BASE/tools/r8.jar
OUT=${OUT:-$BASE/build}
KS=$BASE/keystore.jks
PASS=we12345
TARGET="$1"
[ -z "$TARGET" ] && TARGET=all
mkdir -p $OUT/classes $OUT/dex $OUT/gen $OUT/desk

build_app() {
  echo "[app] aapt2 compile+link"
  $BT/aapt2 compile --dir $BASE/app/res -o $OUT/res.zip
  rm -rf $OUT/gen && mkdir -p $OUT/gen
  ASSET_ARG=""
  [ -d "$BASE/app/assets" ] && ASSET_ARG="-A $BASE/app/assets"
  $BT/aapt2 link -o $OUT/base.apk -I $AJAR --manifest $BASE/app/AndroidManifest.xml $ASSET_ARG \
      $OUT/res.zip --java $OUT/gen --min-sdk-version 26 --target-sdk-version 29
  echo "[app] javac"
  rm -rf $OUT/classes && mkdir -p $OUT/classes
  find $BASE/app/src $OUT/gen -name '*.java' > $OUT/sources.txt
  javac -source 8 -target 8 -Xlint:-options -cp $AJAR -d $OUT/classes @$OUT/sources.txt
  echo "[app] d8"
  rm -rf $OUT/dex && mkdir -p $OUT/dex
  find $OUT/classes -name '*.class' > $OUT/classes.txt
  if [ -f "$R8" ]; then
    java -cp $R8 com.android.tools.r8.D8 --release --lib $AJAR --min-api 26 --output $OUT/dex @$OUT/classes.txt
  else
    $BT/d8 --release --lib $AJAR --min-api 26 --output $OUT/dex @$OUT/classes.txt
  fi
  cp $OUT/base.apk $OUT/unsigned.apk
  cp $OUT/dex/classes.dex $OUT/classes.dex
  (cd $OUT && $BT/aapt add unsigned.apk classes.dex >/dev/null)
  $BT/zipalign -f 4 $OUT/unsigned.apk $OUT/aligned.apk
  if [ ! -f $KS ]; then
    keytool -genkeypair -keystore $KS -storepass $PASS -keypass $PASS -alias we -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=W.E. Wallpaper Tool, O=W.E., C=CN" >/dev/null 2>&1
  fi
  $BT/apksigner sign --ks $KS --ks-pass pass:$PASS --key-pass pass:$PASS --out $OUT/WEPkgStudio.apk $OUT/aligned.apk
  $BT/apksigner verify $OUT/WEPkgStudio.apk && echo "[app] OK $OUT/WEPkgStudio.apk $(stat -c%s $OUT/WEPkgStudio.apk) bytes"
}

build_desk() {
  echo "[desk] javac"
  rm -rf $OUT/desk && mkdir -p $OUT/desk
  : > $OUT/desk-sources.txt
  find $BASE/desk/src -name '*.java' >> $OUT/desk-sources.txt 2>/dev/null || true
  find $BASE/app/src/com/we/pkg/core $BASE/app/src/com/we/pkg/scene $BASE/app/src/com/we/pkg/meta -name '*.java' >> $OUT/desk-sources.txt
  javac -source 8 -target 8 -Xlint:-options -d $OUT/desk @$OUT/desk-sources.txt
  echo "[desk] OK -> $OUT/desk"
}

case "$TARGET" in
  app) build_app;;
  desk) build_desk;;
  *) build_app; build_desk;;
esac