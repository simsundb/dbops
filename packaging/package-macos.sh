#!/usr/bin/env bash
# 构建 macOS 可执行包：dist/app-macos/DBOps.app + dist/DBOps-1.0.dmg
# 依赖：JDK 21（jpackage）、ImageMagick（把 SVG 图标转 PNG）
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

APP_NAME="DBOps"
APP_VERSION="1.0"
JAR="db-project-1.0-SNAPSHOT.jar"
MAIN_CLASS="com.sunzh.launcher.AppLauncher"
DIST="$ROOT/dist/app-macos"
ICON_SRC="$ROOT/src/main/resources/icons/app-icon.svg"

command -v jpackage >/dev/null || { echo "缺少 jpackage，请安装 JDK 21+"; exit 1; }
command -v magick >/dev/null || { echo "缺少 ImageMagick（magick）"; exit 1; }

echo "[1/4] 构建 fat jar"
mvn -q -DskipTests clean package

echo "[2/4] 生成 .icns 图标"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
magick -background none "$ICON_SRC" -resize 1024x1024 "$WORK/base.png"
ICONSET="$WORK/DBOps.iconset"
mkdir -p "$ICONSET"
for size in 16 32 128 256 512; do
  sips -z "$size" "$size" "$WORK/base.png" --out "$ICONSET/icon_${size}x${size}.png" >/dev/null
  sips -z "$((size * 2))" "$((size * 2))" "$WORK/base.png" --out "$ICONSET/icon_${size}x${size}@2x.png" >/dev/null
done
iconutil -c icns "$ICONSET" -o "$ROOT/dist/DBOps.icns"

echo "[3/4] 打包 .app（自带 JRE）"
INPUT="$ROOT/target/jpackage-input"
rm -rf "$INPUT" "$DIST"
mkdir -p "$INPUT" "$DIST"
cp "target/$JAR" "$INPUT/"
jpackage --type app-image \
  --name "$APP_NAME" --app-version "$APP_VERSION" \
  --input "$INPUT" --main-jar "$JAR" --main-class "$MAIN_CLASS" \
  --java-options "-Dfile.encoding=UTF-8" \
  --icon "$ROOT/dist/DBOps.icns" \
  --dest "$DIST"
# 配置目录放在 jar 同级（conf/）；把当前项目的 conf/ 一起打进包，
# 这样数据源、巡检配置、同步清单在安装包里就是现成的（注意：包内会包含数据库密码）
mkdir -p "$DIST/$APP_NAME.app/Contents/app/conf"
if [ -d "$ROOT/conf" ]; then
  cp -R "$ROOT/conf/." "$DIST/$APP_NAME.app/Contents/app/conf/"
  find "$DIST/$APP_NAME.app/Contents/app/conf" -name .DS_Store -delete
  echo "已打包当前 conf/（含数据源配置）"
fi

# 巡检配置与 SQL：优先用项目根 config.yaml / query/，根目录没有 config.yaml 时
# 回退到 src/main/resources/config.yaml（git 里维护的最新版）
APP_CONF="$DIST/$APP_NAME.app/Contents/app/conf"
mkdir -p "$APP_CONF/inspection"
CONFIG_SRC="$ROOT/config.yaml"
[ -f "$CONFIG_SRC" ] || CONFIG_SRC="$ROOT/src/main/resources/config.yaml"
if [ -f "$CONFIG_SRC" ]; then
  cp "$CONFIG_SRC" "$APP_CONF/inspection/config.yaml"
  echo "已打包最新 config.yaml"
fi
if [ -d "$ROOT/query" ]; then
  # 以项目根 query/ 为准整体替换，避免打进旧版本残留的 SQL
  rm -rf "$APP_CONF/inspection/query"
  mkdir -p "$APP_CONF/inspection/query"
  cp -R "$ROOT/query/." "$APP_CONF/inspection/query/"
  echo "已打包最新 query/（$(/bin/ls "$ROOT/query" | wc -l | tr -d ' ') 个文件）"
fi
find "$APP_CONF/inspection" -name .DS_Store -delete

echo "[4/4] 生成 .dmg"
jpackage --type dmg \
  --name "$APP_NAME" --app-version "$APP_VERSION" \
  --app-image "$DIST/$APP_NAME.app" \
  --icon "$ROOT/dist/DBOps.icns" \
  --dest "$ROOT/dist"

echo "完成："
echo "  $DIST/$APP_NAME.app"
echo "  $ROOT/dist/$APP_NAME-$APP_VERSION.dmg"
