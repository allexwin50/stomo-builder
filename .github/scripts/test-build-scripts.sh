#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SCRIPTS_DIR="$ROOT_DIR/app/src/main/assets/scripts"
TEST_ROOT="$(mktemp -d)"
trap 'rm -rf "$TEST_ROOT"' EXIT

for script in "$SCRIPTS_DIR"/*.sh; do
  bash -n "$script"
done
cmp "$ROOT_DIR/extras/00-patch_stomo_unificado.sh" \
  "$SCRIPTS_DIR/00-patch_stomo_unificado.sh"
sh -n "$SCRIPTS_DIR/00-patch_stomo_unificado.sh"
sh -n "$SCRIPTS_DIR/romtool.sh"

CACHE_TEST="$TEST_ROOT/cache-test"
FRAMEWORK_DIR="$CACHE_TEST/system/system/framework"
mkdir -p \
  "$FRAMEWORK_DIR/oat/arm64" \
  "$FRAMEWORK_DIR/arm64"
touch \
  "$FRAMEWORK_DIR/services.jar" \
  "$FRAMEWORK_DIR/services.jar.fsv_meta" \
  "$FRAMEWORK_DIR/oat/arm64/services.odex" \
  "$FRAMEWORK_DIR/oat/arm64/services.odex.fsv_meta" \
  "$FRAMEWORK_DIR/oat/arm64/services.vdex" \
  "$FRAMEWORK_DIR/oat/arm64/services.art" \
  "$FRAMEWORK_DIR/oat/arm64/unrelated.odex" \
  "$FRAMEWORK_DIR/framework.jar" \
  "$FRAMEWORK_DIR/framework.jar.fsv_meta" \
  "$FRAMEWORK_DIR/arm64/boot-framework.oat" \
  "$FRAMEWORK_DIR/arm64/boot-framework.vdex.fsv_meta" \
  "$FRAMEWORK_DIR/arm64/boot-framework-adservices.art" \
  "$FRAMEWORK_DIR/arm64/boot-core-libart.oat"
awk '
  /^limpar_cache_compilada\(\) \{/ { capture = 1 }
  /^process_jar\(\) \{/ { capture = 0 }
  capture { print }
' "$SCRIPTS_DIR/00-patch_stomo_unificado.sh" > "$TEST_ROOT/cache-functions.sh"
BASE_DIR="$CACHE_TEST" WORK="$CACHE_TEST/TMP_PATCH" DIR="$TEST_ROOT" \
  LIMPAR_CACHE_COMPILADA=1 LIMPAR_CACHE_FRAMEWORK=1 \
  sh -c '. "$1"; limpar_cache_compilada "$2"; limpar_cache_framework' \
  sh "$TEST_ROOT/cache-functions.sh" "$FRAMEWORK_DIR/services.jar"
test ! -e "$FRAMEWORK_DIR/services.jar.fsv_meta"
test ! -e "$FRAMEWORK_DIR/oat/arm64/services.odex"
test ! -e "$FRAMEWORK_DIR/oat/arm64/services.odex.fsv_meta"
test ! -e "$FRAMEWORK_DIR/oat/arm64/services.vdex"
test ! -e "$FRAMEWORK_DIR/oat/arm64/services.art"
test -e "$FRAMEWORK_DIR/oat/arm64/unrelated.odex"
test ! -e "$FRAMEWORK_DIR/framework.jar.fsv_meta"
test ! -e "$FRAMEWORK_DIR/arm64/boot-framework.oat"
test ! -e "$FRAMEWORK_DIR/arm64/boot-framework.vdex.fsv_meta"
test ! -e "$FRAMEWORK_DIR/arm64/boot-framework-adservices.art"
test -e "$FRAMEWORK_DIR/arm64/boot-core-libart.oat"

WORK_DIR="$TEST_ROOT/extracted"
mkdir -p \
  "$WORK_DIR/product/app/TestDebloat" \
  "$WORK_DIR/product/etc/sysconfig" \
  "$WORK_DIR/product/etc" \
  "$WORK_DIR/product/wallpaper/image" \
  "$WORK_DIR/product/media/wallpapers" \
  "$WORK_DIR/vendor/lib64"

CUSTOM_DEBLOAT_LIST=TestDebloat OPT_DEBLOAT_CARRIER=0 \
  bash "$SCRIPTS_DIR/01-debloater.sh" "$WORK_DIR"
test ! -e "$WORK_DIR/product/app/TestDebloat"

printf 'ro.product.name=stomo\n' > "$WORK_DIR/product/etc/build.prop"
printf '<config>\n<allow-in-power-save package="com.google.android.gms"/>\n</config>\n' \
  > "$WORK_DIR/product/etc/sysconfig/test.xml"
printf '<game-optimization/>\n' > "$WORK_DIR/product/etc/game_opt_config-test.xml"
printf 'oemcrypto\n' > "$WORK_DIR/vendor/lib64/liboemcrypto.so"

for run in 1 2; do
  STOMO_WORK_DIR="$WORK_DIR" \
  OPT_BUILD_PROP=1 \
  OPT_SYSCONFIG=1 \
  OPT_XML_GAMES=1 \
  OPT_REMOVE_OEMCRYPTO=1 \
    bash "$SCRIPTS_DIR/02-optimizations.sh"
done
test "$(grep -c '^# === Tweaks de UI e transições ===$' "$WORK_DIR/product/etc/build.prop")" -eq 2
! grep -q 'com.google.android.gms' "$WORK_DIR/product/etc/sysconfig/test.xml"
grep -q '<wifi-llm>true</wifi-llm>' "$WORK_DIR/product/etc/game_opt_config-test.xml"
test ! -e "$WORK_DIR/vendor/lib64/liboemcrypto.so"

printf 'source wallpaper\n' > "$WORK_DIR/product/media/wallpapers/base.jpg"
printf 'old wallpaper\n' > "$WORK_DIR/product/wallpaper/image/lockscreen.jpg"
STOMO_WORK_DIR="$WORK_DIR" bash "$SCRIPTS_DIR/03-fix_wallpapers.sh"
cmp "$WORK_DIR/product/media/wallpapers/base.jpg" \
  "$WORK_DIR/product/wallpaper/image/lockscreen.jpg"

bash "$ROOT_DIR/.github/scripts/test-romtool.sh"

echo "[OK] Todos os scripts ativos passaram pela validação de sintaxe e fixtures."
