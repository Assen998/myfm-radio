#!/bin/bash
# 我的调频 APK 手动构建（不依赖 Gradle/Maven）
# 流程: aapt2 编译资源 -> javac 编译 Java(+ExoPlayer) -> d8 转 dex -> 打包 -> zipalign -> apksigner 签名
set -e

SDK=${ANDROID_HOME:-$HOME/android-sdk}
BT=$SDK/build-tools/34.0.0
PLATFORM=$SDK/platforms/android-34/android.jar
PROJ=$(cd "$(dirname "$0")" && pwd)
OUT=$PROJ/build
APK=$PROJ/MyFM.apk
EXO=$PROJ/libs

export JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}
export PATH="$JAVA_HOME/bin:$PATH"

echo "=== 0. 准备 ==="
mkdir -p "$OUT"/{compiled,gen,classes,dex,apk}
rm -rf "$OUT"/compiled "$OUT"/gen "$OUT"/classes "$OUT"/dex "$OUT"/apk
rm -f "$APK" "$PROJ"/MyFM-aligned.apk
echo "  SDK: $SDK"

echo "=== 1. aapt2 编译资源 ==="
mkdir -p "$OUT/compiled"
"$BT/aapt2" compile --dir "$PROJ/app/src/main/res" -o "$OUT/compiled/res.zip"
echo "  资源已编译"

echo "=== 2. aapt2 链接（生成 R.java + 资源包）==="
mkdir -p "$OUT/gen"
"$BT/aapt2" link \
  -o "$OUT/gen/base.apk" \
  -I "$PLATFORM" \
  --manifest "$PROJ/app/src/main/AndroidManifest.xml" \
  -R "$OUT/compiled/res.zip" \
  -A "$PROJ/app/src/main/assets" \
  --java "$OUT/gen" \
  --min-sdk-version 24 \
  --target-sdk-version 34 \
  --auto-add-overlay
echo "  R.java 已生成"

echo "=== 3. javac 编译 Java ==="
CP="$PLATFORM"
EXO_CP=""
for j in "$EXO"/*.jar; do
  [ -f "$j" ] || continue
  CP="$CP:$j"
  EXO_CP="$EXO_CP $j"
done
find "$PROJ/app/src/main/java" "$OUT/gen" -name "*.java" > "$OUT/sources.txt"
# javac 必须失败即中止：否则会拿残缺的 class 打出能安装但一启动就 ClassNotFound 的坏包
if ! javac -source 17 -target 17 \
  -encoding UTF-8 \
  -classpath "$CP" \
  -d "$OUT/classes" \
  @"$OUT/sources.txt" 2>"$OUT/javac.err"; then
  echo "  ❌ javac 失败："
  grep -vE "^Note:|bootstrap class path|系统模块路径|已过时|^[0-9]+ 个警告|^注:" "$OUT/javac.err" | head -20 | sed 's/^/     /'
  exit 1
fi
grep -vE "^Note:|bootstrap class path|系统模块路径|已过时|^[0-9]+ 个警告|^注:" "$OUT/javac.err" | head -5 | sed 's/^/  /'
echo "  class 数量: $(find "$OUT/classes" -name '*.class' | wc -l)"

echo "=== 4. d8 转 dex（含 ExoPlayer）==="
# 把 ExoPlayer 的 classes.jar 解包合并进 classes 目录，避免 d8 直接吃 jar 时 NPE
for j in "$EXO"/*.jar; do
  [ -f "$j" ] || continue
  (cd "$OUT/classes" && unzip -q -o "$j" -x 'META-INF/*' '*.pro' 2>/dev/null) || true
done
find "$OUT/classes" -name "*.class" > "$OUT/classes.txt"
echo "  待转换 class: $(wc -l < "$OUT/classes.txt")"
rm -rf "$OUT/dex"; mkdir -p "$OUT/dex"
"$BT/d8" --lib "$PLATFORM" --min-api 24 --output "$OUT/dex" @"$OUT/classes.txt"
echo "  dex: $(ls $OUT/dex/ | tr '\n' ' ')"
# 校验主类真的进了 dex（防止再次打出装得上但启动即崩的包）
# 注意：classes.dex 是裸文件不是 zip，必须直接 grep -a 搜二进制，不能用 unzip -p
for cls in com/myfm/radio/MainActivity com/myfm/radio/RadioService com/myfm/radio/RadioApp; do
  if ! grep -qa "L$cls;" "$OUT/dex/classes.dex" 2>/dev/null; then
    echo "  ❌ dex 缺少 L$cls;，中止打包"
    exit 1
  fi
done
echo "  ✅ 关键类已在 dex 中（MainActivity/RadioService/RadioApp）"

echo "=== 5. 打包 APK ==="
mkdir -p "$OUT/apk"
cp "$OUT/gen/base.apk" "$OUT/apk/app-unsigned.apk"
cd "$OUT/dex"
for d in *.dex; do
  zip -q -j "$OUT/apk/app-unsigned.apk" "$d"
done
cd "$PROJ"
echo "  未签名包: $(stat -c%s "$OUT/apk/app-unsigned.apk") bytes"

echo "=== 6. zipalign 对齐 ==="
"$BT/zipalign" -f 4 "$OUT/apk/app-unsigned.apk" "$PROJ/MyFM-aligned.apk"
echo "  已对齐"

echo "=== 7. 生成签名密钥 ==="
KS=$PROJ/myfm.keystore
if [ ! -f "$KS" ]; then
  keytool -genkeypair -v -keystore "$KS" \
    -storepass myfm123 -keypass myfm123 \
    -alias myfm -keyalg RSA -keysize 2048 -validity 10950 \
    -dname "CN=MyFM, OU=MyFM, O=MyFM, L=Shenzhen, C=CN" 2>&1 | tail -2
  echo "  密钥已生成: $KS"
else
  echo "  复用已有密钥"
fi

echo "=== 8. apksigner 签名 ==="
"$BT/apksigner" sign \
  --ks "$KS" --ks-pass pass:myfm123 --key-pass pass:myfm123 \
  --out "$APK" "$PROJ/MyFM-aligned.apk"
"$BT/apksigner" verify "$APK" && echo "  ✅ 签名验证通过"

echo ""
echo "=== 完成 ==="
ls -la "$APK" | awk '{print "  APK:", $9, $5, "bytes"}'
"$BT/aapt2" dump badging "$APK" 2>/dev/null | head -3 | sed 's/^/  /'
