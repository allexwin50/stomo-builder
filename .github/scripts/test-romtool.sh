#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ROMTOOL="$ROOT_DIR/app/src/main/assets/scripts/romtool.sh"
TEST_ROOT="$(mktemp -d)"
trap 'rm -rf "$TEST_ROOT"' EXIT

TOOLS="$TEST_ROOT/tools"
mkdir -p "$TOOLS" "$TEST_ROOT/tmp" "$TEST_ROOT/source"
export TEST_TOOLS="$TOOLS"
export TEST_CALLS="$TEST_ROOT/calls"
touch "$TEST_CALLS"

cat > "$TOOLS/write-signature" <<'SH'
#!/bin/sh
FORMAT="$1"
IMAGE="$2"
: > "$IMAGE"
case "$FORMAT" in
  erofs) printf '\342\341\365\340' | dd of="$IMAGE" bs=1 seek=1024 conv=notrunc 2>/dev/null ;;
  ext4) printf '\123\357' | dd of="$IMAGE" bs=1 seek=1080 conv=notrunc 2>/dev/null ;;
  f2fs) printf '\020\040\365\362' | dd of="$IMAGE" bs=1 seek=1024 conv=notrunc 2>/dev/null ;;
  *) exit 1 ;;
esac
SH

cat > "$TOOLS/id" <<'SH'
#!/bin/sh
printf '1001\n'
SH

cat > "$TOOLS/extract.erofs" <<'SH'
#!/bin/sh
printf 'extract.erofs\n' >> "$TEST_CALLS"
SH

cat > "$TOOLS/extract.f2fs" <<'SH'
#!/bin/sh
printf 'extract.f2fs\n' >> "$TEST_CALLS"
SH

cat > "$TOOLS/debugfs" <<'SH'
#!/bin/sh
printf 'debugfs\n' >> "$TEST_CALLS"
SH

cat > "$TOOLS/simg2img" <<'SH'
#!/bin/sh
printf 'simg2img\n' >> "$TEST_CALLS"
"$TEST_TOOLS/write-signature" erofs "$2"
SH

cat > "$TOOLS/mkfs.erofs" <<'SH'
#!/bin/sh
previous=""
last=""
fsconfig=""
source=""
high_compression=0
for arg do
  previous="$last"
  last="$arg"
  case "$arg" in
    --fs-config-file=*) fsconfig="${arg#*=}" ;;
    -C65536|-Efragments,ztailpacking|-zlz4hc,12) high_compression=1 ;;
  esac
done
printf 'mkfs.erofs %s\n' "$*" >> "$TEST_CALLS"
test -n "$fsconfig"
grep -Fq ' 0 0 ' "$fsconfig"
grep -Fxq '/ 0 0 0755' "$fsconfig"
grep -Fxq '/packed-erofs 0 0 0755' "$fsconfig"
grep -Eq '^/packed-erofs/file with space\.txt [0-9]+ [0-9]+ 0644$' "$fsconfig"
overflow=0
case "${MOCK_EROFS_OVERFLOW:-0}" in
  always) overflow=1 ;;
  1) if [ "$high_compression" = 0 ]; then overflow=1; fi ;;
esac
if [ "$overflow" = 1 ]; then
  "$TEST_TOOLS/write-signature" erofs "$previous"
  dd if=/dev/zero of="$previous" bs=4096 count=2 conv=notrunc 2>/dev/null
else
  "$TEST_TOOLS/write-signature" erofs "$previous"
fi
SH

cat > "$TOOLS/mke2fs" <<'SH'
#!/bin/sh
previous=""
last=""
for arg do previous="$last"; last="$arg"; done
printf 'mke2fs %s\n' "$*" >> "$TEST_CALLS"
"$TEST_TOOLS/write-signature" ext4 "$previous"
SH

cat > "$TOOLS/e2fsdroid" <<'SH'
#!/bin/sh
printf 'e2fsdroid %s\n' "$*" >> "$TEST_CALLS"
fsconfig=""
previous=""
for arg do
  [ "$previous" = -C ] && fsconfig="$arg"
  previous="$arg"
done
grep -Fxq '/ 0 0 0755' "$fsconfig"
grep -Fxq '/packed-ext4 0 0 0755' "$fsconfig"
SH

cat > "$TOOLS/e2fsck" <<'SH'
#!/bin/sh
exit 0
SH

cat > "$TOOLS/mkfs.f2fs" <<'SH'
#!/bin/sh
printf 'mkfs.f2fs %s\n' "$*" >> "$TEST_CALLS"
for arg do last="$arg"; done
"$TEST_TOOLS/write-signature" f2fs "$last"
SH

cat > "$TOOLS/sload_f2fs" <<'SH'
#!/bin/sh
printf 'sload_f2fs %s\n' "$*" >> "$TEST_CALLS"
fsconfig=""
previous=""
for arg do
  [ "$previous" = -C ] && fsconfig="$arg"
  previous="$arg"
done
grep -Fxq '/ 0 0 0755' "$fsconfig"
grep -Fxq '/packed-f2fs 0 0 0755' "$fsconfig"
SH

chmod +x "$TOOLS"/*

make_image() {
  "$TOOLS/write-signature" "$1" "$2"
}

printf 'test\n' > "$TEST_ROOT/source/file with space.txt"

for filesystem in erofs ext4 f2fs; do
  image="$TEST_ROOT/$filesystem.img"
  make_image "$filesystem" "$image"
  detected="$(TOOLS="$TOOLS" TMPDIR="$TEST_ROOT/tmp" sh "$ROMTOOL" detect "$image")"
  test "$detected" = "$filesystem"

  output="$TEST_ROOT/unpacked-$filesystem"
  unpack_log="$(TOOLS="$TOOLS" TMPDIR="$TEST_ROOT/tmp" sh "$ROMTOOL" unpack "$image" "$output")"
  grep -Fxq "ROMTOOL_FS=$filesystem" <<< "$unpack_log"

  TOOLS="$TOOLS" TMPDIR="$TEST_ROOT/tmp" \
    sh "$ROMTOOL" pack "$TEST_ROOT/source" "$filesystem" "$TEST_ROOT/packed-$filesystem.img" \
      --raw --size 1048576 >/dev/null
  packed_type="$(TOOLS="$TOOLS" TMPDIR="$TEST_ROOT/tmp" sh "$ROMTOOL" detect "$TEST_ROOT/packed-$filesystem.img")"
  test "$packed_type" = "$filesystem"
done

MOCK_EROFS_OVERFLOW=1 TOOLS="$TOOLS" TMPDIR="$TEST_ROOT/tmp" \
  sh "$ROMTOOL" pack "$TEST_ROOT/source" erofs "$TEST_ROOT/packed-erofs-retry.img" \
    --raw --size 4096 >/dev/null
test "$(stat -c '%s' "$TEST_ROOT/packed-erofs-retry.img")" -le 4096
grep -Fq -- '-zlz4hc,12 -C65536 -Efragments,ztailpacking' "$TEST_CALLS"

if overflow_log="$(MOCK_EROFS_OVERFLOW=always TOOLS="$TOOLS" TMPDIR="$TEST_ROOT/tmp" \
  sh "$ROMTOOL" pack "$TEST_ROOT/source" erofs "$TEST_ROOT/packed-erofs-overflow.img" \
    --raw --size 4096 2>&1)"; then
  echo "[ERRO] romtool aceitou uma imagem EROFS acima do limite." >&2
  exit 1
fi
grep -Fq 'mesmo com compressão máxima' <<< "$overflow_log"
test ! -e "$TEST_ROOT/packed-erofs-overflow.img"

sparse_image="$TEST_ROOT/sparse.img"
printf '\072\377\046\355' > "$sparse_image"
sparse_type="$(TOOLS="$TOOLS" TMPDIR="$TEST_ROOT/tmp" sh "$ROMTOOL" detect "$sparse_image")"
test "$sparse_type" = erofs
grep -q '^simg2img$' "$TEST_CALLS"

grep -q '^mkfs.erofs ' "$TEST_CALLS"
grep -q '^mke2fs ' "$TEST_CALLS"
grep -q '^e2fsdroid ' "$TEST_CALLS"
grep -q '^mkfs.f2fs ' "$TEST_CALLS"
grep -q '^sload_f2fs ' "$TEST_CALLS"

vbmeta="$TEST_ROOT/vbmeta image.img"
dd if=/dev/zero of="$vbmeta" bs=256 count=1 status=none
printf 'AVB0' | dd of="$vbmeta" conv=notrunc status=none
ROMTOOL_NO_BACKUP=1 TOOLS="$TOOLS" TMPDIR="$TEST_ROOT/tmp" \
  sh "$ROMTOOL" vbmeta both "$vbmeta" >/dev/null
test ! -e "$vbmeta.bak"
test "$(od -An -tu1 -j123 -N1 "$vbmeta" | tr -d ' ')" = 3

echo "[OK] romtool.sh detect, unpack, pack EROFS/EXT4/F2FS and VBMeta passed."
