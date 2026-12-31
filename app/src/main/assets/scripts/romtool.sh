#!/bin/sh
# romtool.sh - extrai/recompila imagens Android (EROFS / EXT4 / F2FS) e patcha vbmeta
# Compatível com Android (sem root / userspace, root/su ou Termux) e Linux/WSL.
#
# Dependências (em $TOOLS ou no $PATH):
#   simg2img   img2simg                        -> android-tools
#   extract.erofs (ou fsck.erofs)  mkfs.erofs  -> erofs-utils
#   mke2fs     e2fsdroid  e2fsck   resize2fs   -> e2fsprogs / android-tools
#   debugfs    (opcional: extrair ext4 sem root)
#   mkfs.f2fs  sload.f2fs (ou sload_f2fs)  extract.f2fs (ou dump.f2fs) -> f2fs-tools
#
# Uso:
#   romtool.sh unpack <img> [pasta_saida] [mountpoint]
#   romtool.sh pack   <pasta> <erofs|ext4|f2fs> <saida.img> [opções]
#   romtool.sh vbmeta <verity|verification|both> <vbmeta.img>...
#   romtool.sh detect <img>
#   romtool.sh validate <pasta> <erofs|ext4|f2fs> <imagem>
#
# Opções do pack:
#   --raw | --sparse           formato da saída (padrão: raw)
#   --rw | --ro                ext4: leitura/escrita ou somente leitura (padrão: ro)
#   --size <bytes>             tamanho ext4/f2fs; sem isso, dimensiona pelo conteúdo
#   --shrink                   ext4: reduz a imagem ao mínimo (resize2fs -M)
#   --comp <lz4hc|lz4|lzma>    erofs: algoritmo (padrão: lz4hc)
#   --level <0-9>              erofs: nível de compressão (padrão: 8)
#   --workers <1-8>            erofs: threads para mkfs.erofs (padrão: auto)
#   --fsconfig <arquivo>       fs_config (uid gid modo [capabilities]) original para mesclar
#   --contexts <arquivo>       file_contexts para rótulos SELinux
#   --uuid <uuid>              erofs: UUID da imagem de origem
#   --mountpoint <nome>        nome da partição ou "/" para system SAR
#   --source-name <nome>       nome físico da imagem de origem (ex.: system_a)
#   --ts <epoch>               timestamp fixo (padrão: 1230768000)

umask 022
TOOLS="${TOOLS:-$(cd "$(dirname "$0")" && pwd)/tools}"
export PATH="$TOOLS:$PATH"
TMP="${TMPDIR:-/data/local/tmp}/romtool.$$"
mkdir -p "$TMP" || { echo "Sem permissão para criar $TMP"; exit 1; }
trap 'find "$TMP" ! -type l -exec chmod u+rwX {} + 2>/dev/null || true; rm -rf "$TMP"' EXIT INT TERM

stomo_tr() {
  case "${STOMO_LANG:-en}" in
    pt*) printf '%s' "$1" ;;
    es*) printf '%s' "$3" ;;
    *)   printf '%s' "$2" ;;
  esac
}
die()  { printf '%s: %s\n' "$(stomo_tr "ERRO" "ERROR" "ERROR")" "$*" >&2; exit 1; }
die_i18n() { die "$(stomo_tr "$1" "$2" "$3")"; }
info() { echo "- $*"; }
info_i18n() { info "$(stomo_tr "$1" "$2" "$3")"; }
warn_i18n() { echo "$(stomo_tr "[AVISO] $1" "[WARN] $2" "[AVISO] $3")"; }
need() { for t in "$@"; do command -v "$t" >/dev/null 2>&1 || die_i18n "ferramenta ausente: $t (coloque em $TOOLS)" "missing tool: $t (place in $TOOLS)" "herramienta ausente: $t (coloque en $TOOLS)"; done; }

detect_threads() {
  if [ -n "${ROMTOOL_THREADS:-}" ]; then
    echo "$ROMTOOL_THREADS"
    return
  fi
  T=4
  if command -v nproc >/dev/null 2>&1; then
    T="$(nproc 2>/dev/null || echo 4)"
  elif [ -r /proc/cpuinfo ]; then
    T="$(grep -c '^processor' /proc/cpuinfo 2>/dev/null || echo 4)"
  fi
  case "$T" in ''|*[!0-9]*) T=4 ;; esac
  [ "$T" -lt 1 ] && T=1
  [ "$T" -gt 8 ] && T=8
  echo "$T"
}

# ---------- detecção -------------------------------------------------------
bytes_at() { od -An -tu1 -j"$2" -N"$3" "$1" 2>/dev/null | tr -s ' \n' ' ' | sed 's/^ //;s/ $//'; }

is_sparse() { [ "$(bytes_at "$1" 0 4)" = "58 255 38 237" ]; }   # 3a ff 26 ed

detect_fs() {  # imagem RAW
  if   [ "$(bytes_at "$1" 1024 4)" = "226 225 245 224" ]; then echo erofs   # E0F5E1E2 (LE)
  elif [ "$(bytes_at "$1" 1080 2)" = "83 239" ];          then echo ext4    # EF53
  elif [ "$(bytes_at "$1" 1024 4)" = "16 32 245 242" ];   then echo f2fs    # F2F52010 (LE)
  else echo unknown; fi
}

to_raw() {  # imprime o caminho da imagem raw (converte se for sparse)
  if is_sparse "$1"; then
    need simg2img
    simg2img "$1" "$TMP/raw.img" >/dev/null || die "simg2img falhou"
    echo "$TMP/raw.img"
  else echo "$1"; fi
}

is_sar_tree() {  # Detecta Android 10+ System-as-Root (SAR)
  [ -d "$1/system" ] && (
    [ -f "$1/system/build.prop" ] ||
    [ -e "$1/system/bin/init" ] ||
    [ -L "$1/init" ] ||
    [ -f "$1/init" ]
  )
}

# Calcula o maior entre tamanho aparente (du -sb) e blocos reais alocados (du -sk * 1024)
# para evitar ENOSPC em EXT4/F2FS devido a milhares de arquivos pequenos em blocos de 4 KiB.
measure_tree_bytes() {
  dir="$1"
  apparent="$(du -sb "$dir" 2>/dev/null | awk '{print $1}')"
  allocated_kb="$(du -sk "$dir" 2>/dev/null | awk '{print $1}')"
  case "$apparent" in ''|*[!0-9]*) apparent=0 ;; esac
  case "$allocated_kb" in ''|*[!0-9]*) allocated_kb=0 ;; esac
  allocated=$(( allocated_kb * 1024 ))
  if [ "$allocated" -gt "$apparent" ]; then
    echo "$allocated"
  else
    echo "$apparent"
  fi
}

# ---------- fs_config rápido em lote (evita milhares de forks de stat) -----
gen_fsconfig() {  # <pasta> <prefixo_ou_vazio> <saida>
  source_dir="$1"
  prefix="$2"
  out_file="$3"
  raw_stat="$TMP/stat.$$.raw"
  ( cd "$source_dir" || exit 1
    stat_probe="$(stat -c '%A' . 2>/dev/null || true)"
    case "$stat_probe" in
      d?????????)
        if ! find . -mindepth 1 -exec stat -c '%u %g %a %A %n' {} + > "$raw_stat" 2>/dev/null; then
          find . -mindepth 1 -print | sed 's|^\./||' | while IFS= read -r p; do
            [ -n "$p" ] || continue
            stat -c '%u %g %a %A' "$p" >/dev/null 2>&1 || {
              echo "ERRO: não foi possível ler proprietário e permissões de $p" >&2
              exit 1
            }
          done
          exit 1
        fi ;;
      *)
        : > "$raw_stat"
        if ! {
          find . -mindepth 1 -type d -exec stat -c '%u %g %a d--------- %n' {} + >> "$raw_stat" 2>/dev/null &&
          find . -mindepth 1 -type l -exec stat -c '%u %g %a l--------- %n' {} + >> "$raw_stat" 2>/dev/null &&
          find . -mindepth 1 ! -type d ! -type l -exec stat -c '%u %g %a ---------- %n' {} + >> "$raw_stat" 2>/dev/null
        }; then
          find . -mindepth 1 -print | sed 's|^\./||' | while IFS= read -r p; do
            [ -n "$p" ] || continue
            stat -c '%u %g %a' "$p" >/dev/null 2>&1 || {
              echo "ERRO: não foi possível ler proprietário e permissões de $p" >&2
              exit 1
            }
          done
          exit 1
        fi ;;
    esac
    awk -v prefix="$prefix" -v rootless="${ROMTOOL_ROOTLESS:-0}" '
      BEGIN {
        print "/ 0 0 0755"
        if (prefix != "") print "/" prefix " 0 0 0755"
      }
      {
        uid = $1; gid = $2; mode = $3; perms = $4
        if (uid !~ /^[0-9]+$/ || gid !~ /^[0-9]+$/ || mode !~ /^[0-7]+$/ || length(mode) > 4 || length(perms) < 10) {
          print "ERRO: metadados inválidos: " $0 > "/dev/stderr"
          exit 1
        }
        while (length(mode) < 4) mode = "0" mode
        path = $0
        sub(/^[^ ]+ [^ ]+ [^ ]+ [^ ]+ /, "", path)
        sub(/^\.\//, "", path)
        if (path == "") next
        full_path = (prefix != "") ? ("/" prefix "/" path) : ("/" path)
        if (rootless == "1") {
          uid = "0"
          gid = (full_path ~ /(^|\/)(s?bin|xbin)(\/|$)/) ? "2000" : "0"
          ftype = substr(perms, 1, 1)
          owner_oct = substr(mode, 2, 1)
          owner_exec = (owner_oct == "1" || owner_oct == "3" || owner_oct == "5" || owner_oct == "7")
          if (ftype == "l") {
            mode = "0777"
          } else if (ftype == "d") {
            mode = "0755"
          } else if (ftype == "-") {
            lower_path = tolower(full_path)
            if (full_path ~ /(^|\/)(s?bin|xbin)\// || full_path ~ /(^|\/)etc\/init\.d\// || lower_path ~ /\.sh$/) {
              mode = "0755"
            } else if (lower_path ~ /\/(priv-)?app\/[^\/]+\/lib\/[^\/]+\/(lib7z|libandroid-selinux|libandroid-support|libblkid|libbusybox|libbusybox_core|libbz2|libc\+\+_shared|libdebugfs|libe2fsck|libe2fsdroid|libextract\.erofs|libextract\.f2fs|libimg2simg|liblpmake|liblpunpack|libmke2fs|libmkfs\.erofs|libmkfs\.f2fs|libpcre2-8|libpcre2-16|libpcre2-32|libpcre2-posix|libresize2fs|libsimg2img|libsload\.f2fs|libuuid|libz|libzip)\.so$/) {
              mode = "0755"
            } else if (owner_exec && lower_path ~ /\/(priv-)?app\/[^\/]+\/lib\/[^\/]+\/[^\/]+\.so$/) {
              mode = "0755"
            } else if (owner_exec && lower_path !~ /\.(apk|jar|xml|prop|rc|so|odex|vdex|art|prof|dm|idsig|json|conf|cfg|txt|png|jpg|jpeg|webp|svg|ogg|mp3|wav|flac|ttf|otf|ttc|zip|gz|pb|dat|pem|der|crt|key|db|sql|bin|img|mbn|fw|lic|md|html|css|js)$/) {
              mode = "0755"
            } else {
              mode = "0644"
            }
          }
        }
        printf "%s %s %s %s\n", full_path, uid, gid, mode
      }
    ' "$raw_stat"
  ) > "$out_file"
  status=$?
  rm -f "$raw_stat"
  return "$status"
}

# Mescla fs_config original do extract.erofs/extract.f2fs (preservando capabilities=0x...),
# removendo o prefixo físico (ex.: system_a/) e completando caminhos novos.
complete_fsconfig() {  # <original> <pasta> <prefixo_ou_vazio> <nome_origem> <saida>
  ORIGINAL="$1"
  SOURCE="$2"
  PREFIX="$3"
  SRC_NAME="$4"
  OUT_FILE="$5"
  GENERATED="$TMP/fs_config.generated"
  [ -r "$ORIGINAL" ] || die "fs_config original não pode ser lido: $ORIGINAL"
  gen_fsconfig "$SOURCE" "$PREFIX" "$GENERATED" ||
    die "falha ao gerar metadados padrão para caminhos ausentes no fs_config"

  awk -v prefix="$PREFIX" -v src_name="$SRC_NAME" '
    function norm_path(raw,   p) {
      p = raw
      sub(/^\/+/, "", p)
      if (src_name != "") {
        if (p == src_name) {
          p = ""
        } else if (index(p, src_name "/") == 1) {
          p = substr(p, length(src_name) + 2)
        }
      }
      if (prefix != "") {
        if (p == "") return "/" prefix
        if (p == prefix || index(p, prefix "/") == 1) return "/" p
        return "/" prefix "/" p
      }
      if (p == "") return "/"
      return "/" p
    }
    function is_stomo_exec_so(p) {
      return tolower(p) ~ /\/(priv-)?app\/[^\/]+\/lib\/[^\/]+\/(lib7z|libandroid-selinux|libandroid-support|libblkid|libbusybox|libbusybox_core|libbz2|libc\+\+_shared|libdebugfs|libe2fsck|libe2fsdroid|libextract\.erofs|libextract\.f2fs|libimg2simg|liblpmake|liblpunpack|libmke2fs|libmkfs\.erofs|libmkfs\.f2fs|libpcre2-8|libpcre2-16|libpcre2-32|libpcre2-posix|libresize2fs|libsimg2img|libsload\.f2fs|libuuid|libz|libzip)\.so$/
    }
    function force_exec_mode(rest,   n, parts, i, out) {
      n = split(rest, parts, /[[:space:]]+/)
      if (n >= 3) {
        parts[3] = "0755"
        out = parts[1]
        for (i = 2; i <= n; i++) out = out " " parts[i]
        return out
      }
      return rest
    }
    FILENAME == ARGV[1] {
      if ($0 ~ /^[[:space:]]*$/ || $0 ~ /^[[:space:]]*#/) next
      if (NF < 4) next
      path = norm_path($1)
      rest = $0
      sub(/^[^[:space:]]+[[:space:]]+/, "", rest)
      if (is_stomo_exec_so(path)) rest = force_exec_mode(rest)
      if (!(path in seen)) {
        seen[path] = 1
        print path " " rest
      }
      next
    }
    FILENAME == ARGV[2] {
      if ($0 ~ /^[[:space:]]*$/ || $0 ~ /^[[:space:]]*#/) next
      path = $1
      rest = $0
      sub(/^[^[:space:]]+[[:space:]]+/, "", rest)
      if (is_stomo_exec_so(path)) rest = force_exec_mode(rest)
      if (!(path in seen)) {
        seen[path] = 1
        print path " " rest
      }
    }
  ' "$ORIGINAL" "$GENERATED" > "$OUT_FILE" || die "falha ao completar fs_config original"
}

# AOSP canned_fs_config (usado por e2fsdroid -C e sload.f2fs -C) faz bsearch em caminhos
# SEM barra inicial (ex.: "system/bin/init 0 2000 0755 capabilities=0x..."), com raiz "/ 0 0 0755"
# mapeada como " 0 0 0755" (caminho vazio). Já mkfs.erofs aceita barra inicial.
to_canned_fsconfig() {  # <fsconfig_entrada> <canned_saida>
  IN_FILE="$1"
  OUT_FILE="$2"
  awk '
    /^[[:space:]]*$/ || /^[[:space:]]*#/ { next }
    {
      path = $1
      rest = $0
      sub(/^[^[:space:]]+[[:space:]]+/, "", rest)
      sub(/^\/+/, "", path)
      if (path == "") {
        if (!seen_root) {
          seen_root = 1
          print " " rest
        }
      } else if (!(path in seen)) {
        seen[path] = 1
        print path " " rest
      }
    }
  ' "$IN_FILE" > "$OUT_FILE" || die "falha ao converter fs_config para formato canned (EXT4/F2FS)"
}

# ---------- UNPACK ---------------------------------------------------------
do_unpack() {
  IMG="$1"; [ -f "$IMG" ] || die_i18n "arquivo não encontrado: $IMG" "file not found: $IMG" "archivo no encontrado: $IMG"
  NAME="$(basename "$IMG")"; NAME="${NAME%.img}"
  MOUNT_POINT="${3:-$NAME}"
  OUT="${2:-$(dirname "$IMG")/$NAME}"
  while [ "$OUT" != "/" ] && [ "${OUT%/}" != "$OUT" ]; do OUT="${OUT%/}"; done
  RAW="$(to_raw "$IMG")"
  FS="$(detect_fs "$RAW")"
  THREADS="$(detect_threads)"
  info_i18n "$NAME: sistema de arquivos detectado = $FS (threads=$THREADS)" "$NAME: detected filesystem = $FS (threads=$THREADS)" "$NAME: sistema de archivos detectado = $FS (threads=$THREADS)"
  printf 'ROMTOOL_FS=%s\n' "$FS"
  mkdir -p "$OUT"

  case "$FS" in
    erofs)
      if command -v extract.erofs >/dev/null 2>&1; then
        extract.erofs "-T$THREADS" -i "$RAW" -x -o "$OUT" || die "extract.erofs falhou"
      else
        need fsck.erofs
        fsck.erofs --extract="$OUT" "$RAW" || die "fsck.erofs falhou"
      fi ;;
    ext4)
      if [ "$(id -u)" = 0 ] && [ -e /dev/loop-control -o -d /dev/block/loop0 ]; then
        mkdir -p "$TMP/mnt"
        mount -t ext4 -o loop,ro "$RAW" "$TMP/mnt" || die "mount falhou"
        cp -a "$TMP/mnt/." "$OUT/"; umount "$TMP/mnt"
      else
        need debugfs
        debugfs -R "rdump / $OUT" "$RAW" >/dev/null 2>&1 || die "debugfs rdump falhou"
      fi ;;
    f2fs)
      if command -v extract.f2fs >/dev/null 2>&1; then
        # Binário DNA/AOSP extract.f2fs usa sintaxe posicional: extract.f2fs <imagem> [diretório]
        extract.f2fs "$RAW" "$OUT" || die "extract.f2fs falhou"
      elif command -v dump.f2fs >/dev/null 2>&1; then
        dump.f2fs -r -o "$OUT" "$RAW" || die "dump.f2fs falhou"
      else die "precisa de extract.f2fs ou dump.f2fs"; fi ;;
    *) die_i18n "formato não reconhecido (pode ser boot/vbmeta/super: use lpunpack para super)" "unrecognized format (may be boot/vbmeta/super: use lpunpack for super)" "formato no reconocido (puede ser boot/vbmeta/super: use lpunpack para super)";;
  esac

  if [ "$FS" = "erofs" ] || [ "$FS" = "f2fs" ]; then
    META_DIR="${OUT%/}.romtool-metadata"
    MOVED_METADATA=0
    for META_TYPE in file_contexts fs_config fs_options; do
      META_FILE="$OUT/config/${NAME}_${META_TYPE}"
      if [ -f "$META_FILE" ]; then
        mkdir -p "$META_DIR" || die "falha ao criar diretório de metadados $FS"
        mv -f "$META_FILE" "$META_DIR/" || die "falha ao preservar metadados $FS"
        MOVED_METADATA=1
      fi
    done
    if [ "$MOVED_METADATA" = 1 ] && [ -d "$OUT/config" ] &&
      [ -z "$(find "$OUT/config" -mindepth 1 -print -quit)" ]; then
      rmdir "$OUT/config" || die "falha ao remover diretório de metadados $FS vazio"
    fi

    WRAPPED_ROOT=""
    if [ -d "$OUT/$MOUNT_POINT" ]; then
      WRAPPED_ROOT="$OUT/$MOUNT_POINT"
    elif [ "$NAME" != "$MOUNT_POINT" ] && [ -d "$OUT/$NAME" ]; then
      WRAPPED_ROOT="$OUT/$NAME"
    fi
    if [ -n "$WRAPPED_ROOT" ]; then
      OTHER_ENTRY="$(find "$OUT" -mindepth 1 -maxdepth 1 ! -path "$WRAPPED_ROOT" -print -quit)"
      if [ -z "$OTHER_ENTRY" ] && ! { [ "$MOUNT_POINT" = "system" ] && [ "$WRAPPED_ROOT" = "$OUT/system" ] && is_sar_tree "$OUT"; }; then
        STAGED_ROOT="${OUT%/}.romtool-root.$$"
        if [ -e "$STAGED_ROOT" ] || [ -L "$STAGED_ROOT" ]; then
          die "caminho temporário de normalização já existe: $STAGED_ROOT"
        fi
        mv "$WRAPPED_ROOT" "$STAGED_ROOT" ||
          die "falha ao preparar a raiz $FS para normalização"
        cp -a "$STAGED_ROOT"/. "$OUT"/ ||
          die "falha ao normalizar a raiz extraída; conteúdo preservado em $STAGED_ROOT"
        rm -rf "$STAGED_ROOT" || die "falha ao remover raiz $FS temporária"
      else
        info "mantendo diretório $WRAPPED_ROOT: a extração também contém conteúdo na raiz"
      fi
    fi
  fi
  if [ "${ROMTOOL_ROOTLESS:-0}" = 1 ]; then
    find "$OUT" -type d -exec chmod u+rwx {} + 2>/dev/null || true
    find "$OUT" -type f -exec chmod u+rw {} + 2>/dev/null || true
  fi
  info_i18n "extraído em: $OUT" "unpacked to: $OUT" "extraído en: $OUT"
}

# ---------- validação de boot ---------------------------------------------
do_validate_boot() {
  DIR="$1"; FS="$2"; IMG="$3"
  [ -d "$DIR" ] || die "diretório de boot inválido: $DIR"
  [ -f "$IMG" ] || die "imagem recompilada não encontrada: $IMG"
  [ "$(detect_fs "$IMG")" = "$FS" ] || die "filesystem recompilado não corresponde a $FS"
  [ -s "$IMG" ] || die "imagem recompilada vazia"
  IMAGE_SIZE="$(wc -c < "$IMG")" || die "não foi possível ler o tamanho da imagem recompilada"
  IMAGE_SIZE="$(printf '%s' "$IMAGE_SIZE" | tr -d '[:space:]')"
  case "$IMAGE_SIZE" in
    ''|*[!0-9]*) die "tamanho inválido para a imagem recompilada" ;;
  esac
  [ $((IMAGE_SIZE % 4096)) -eq 0 ] || die "imagem recompilada não está alinhada a 4096 bytes"

  VERIFY="$TMP/validate-$(basename "$DIR")"
  rm -rf "$VERIFY"
  do_unpack "$IMG" "$VERIFY" >/dev/null

  for ROOT in "$DIR" "$VERIFY"; do
    case "$(basename "$DIR")" in
      system)
        if [ ! -x "$ROOT/bin/init" ] && [ ! -x "$ROOT/system/bin/init" ]; then
          die "partição system não contém init executável após recompilação"
        fi
        if [ ! -f "$ROOT/build.prop" ] && [ ! -f "$ROOT/system/build.prop" ]; then
          die "partição system não contém build.prop após recompilação"
        fi ;;
      product)
        if [ ! -f "$ROOT/etc/build.prop" ] && [ ! -f "$ROOT/build.prop" ]; then
          die "partição product não contém build.prop após recompilação"
        fi ;;
    esac
  done

  ( cd "$DIR" && find . -mindepth 1 ! -type d -print | LC_ALL=C sort ) > "$TMP/source.manifest"
  ( cd "$VERIFY" && find . -mindepth 1 ! -type d -print | LC_ALL=C sort ) > "$TMP/image.manifest"
  if ! cmp -s "$TMP/source.manifest" "$TMP/image.manifest"; then
    MISSING_COUNT="$(LC_ALL=C comm -23 "$TMP/source.manifest" "$TMP/image.manifest" | wc -l | tr -d ' ')"
    EXTRA_COUNT="$(LC_ALL=C comm -13 "$TMP/source.manifest" "$TMP/image.manifest" | wc -l | tr -d ' ')"
    LC_ALL=C comm -23 "$TMP/source.manifest" "$TMP/image.manifest" | head -n 10 |
      while IFS= read -r ENTRY; do echo "ERRO: caminho ausente na imagem: $ENTRY" >&2; done
    LC_ALL=C comm -13 "$TMP/source.manifest" "$TMP/image.manifest" | head -n 10 |
      while IFS= read -r ENTRY; do echo "ERRO: caminho extra na imagem: $ENTRY" >&2; done
    die "conteúdo da imagem $(basename "$IMG") difere da árvore de origem ($MISSING_COUNT ausente(s), $EXTRA_COUNT extra(s))"
  fi

  ( cd "$DIR" && find . -mindepth 1 -type d -print | LC_ALL=C sort ) > "$TMP/source.directories"
  while IFS= read -r ENTRY; do
    SOURCE="$DIR/$ENTRY"
    IMAGE_ENTRY="$VERIFY/$ENTRY"
    [ -d "$IMAGE_ENTRY" ] || continue
    if [ "${ROMTOOL_ROOTLESS:-0}" != 1 ]; then
      SOURCE_META="$(stat -c '%u:%g:%a' "$SOURCE")"
      IMAGE_META="$(stat -c '%u:%g:%a' "$IMAGE_ENTRY")"
      [ "$SOURCE_META" = "$IMAGE_META" ] ||
        die "proprietário ou permissões alterados após recompilação: $ENTRY ($SOURCE_META != $IMAGE_META)"
    fi
  done < "$TMP/source.directories"

  while IFS= read -r ENTRY; do
    SOURCE="$DIR/$ENTRY"
    IMAGE_ENTRY="$VERIFY/$ENTRY"
    if [ -L "$SOURCE" ]; then
      [ -L "$IMAGE_ENTRY" ] || die "link simbólico ausente após recompilação: $ENTRY"
      [ "$(readlink "$SOURCE")" = "$(readlink "$IMAGE_ENTRY")" ] ||
        die "destino de link simbólico alterado após recompilação: $ENTRY"
    elif [ -f "$SOURCE" ]; then
      [ -f "$IMAGE_ENTRY" ] || die "arquivo ausente após recompilação: $ENTRY"
      cmp -s "$SOURCE" "$IMAGE_ENTRY" || die "conteúdo alterado após recompilação: $ENTRY"
    elif [ -d "$SOURCE" ]; then
      [ -d "$IMAGE_ENTRY" ] || die "diretório ausente após recompilação: $ENTRY"
    else
      [ "$(stat -c '%F' "$SOURCE")" = "$(stat -c '%F' "$IMAGE_ENTRY")" ] ||
        die "tipo de arquivo alterado após recompilação: $ENTRY"
    fi
    if [ "${ROMTOOL_ROOTLESS:-0}" = 1 ]; then
      if [ -f "$SOURCE" ] && [ ! -L "$SOURCE" ]; then
        if [ -x "$SOURCE" ]; then
          case "$(printf '%s' "$ENTRY" | tr 'A-Z' 'a-z')" in
            *.apk|*.jar|*.xml|*.prop|*.rc|*.so|*.odex|*.vdex|*.art|*.prof|*.dm|*.idsig|*.json|*.conf|*.cfg|*.txt|*.png|*.jpg|*.jpeg|*.webp|*.svg|*.ogg|*.mp3|*.wav|*.flac|*.ttf|*.otf|*.ttc|*.zip|*.gz|*.pb|*.dat|*.pem|*.der|*.crt|*.key|*.db|*.sql|*.bin|*.img|*.mbn|*.fw|*.lic|*.md|*.html|*.css|*.js) ;;
            *) [ -x "$IMAGE_ENTRY" ] || die "permissão de execução perdida após recompilação: $ENTRY" ;;
          esac
        else
          case "$(printf '/%s' "$ENTRY" | tr 'A-Z' 'a-z')" in
            */bin/*|*/sbin/*|*/xbin/*|*/etc/init.d/*|*.sh) ;;
            */app/*/lib/*/*|*/priv-app/*/lib/*/*)
              case "$(basename "$ENTRY" | tr 'A-Z' 'a-z')" in
                lib7z.so|libandroid-selinux.so|libandroid-support.so|libblkid.so|libbusybox.so|libbusybox_core.so|libbz2.so|libc++_shared.so|libdebugfs.so|libe2fsck.so|libe2fsdroid.so|libextract.erofs.so|libextract.f2fs.so|libimg2simg.so|liblpmake.so|liblpunpack.so|libmke2fs.so|libmkfs.erofs.so|libmkfs.f2fs.so|libpcre2-8.so|libpcre2-16.so|libpcre2-32.so|libpcre2-posix.so|libresize2fs.so|libsimg2img.so|libsload.f2fs.so|libuuid.so|libz.so|libzip.so) ;;
                *) [ ! -x "$IMAGE_ENTRY" ] || die "permissão de execução inesperada após recompilação: $ENTRY" ;;
              esac
              ;;
            *) [ ! -x "$IMAGE_ENTRY" ] || die "permissão de execução inesperada após recompilação: $ENTRY" ;;
          esac
        fi
      fi
    else
      SOURCE_META="$(stat -c '%u:%g:%a' "$SOURCE")"
      IMAGE_META="$(stat -c '%u:%g:%a' "$IMAGE_ENTRY")"
      [ "$SOURCE_META" = "$IMAGE_META" ] ||
        die "proprietário ou permissões alterados após recompilação: $ENTRY ($SOURCE_META != $IMAGE_META)"
    fi
  done < "$TMP/source.manifest"

  COUNT="$(wc -l < "$TMP/source.manifest" | tr -d ' ')"
  [ "$COUNT" -gt 0 ] || die "partição $(basename "$DIR") recompilada está vazia"
  printf 'ROMTOOL_VALIDATE=OK\n'
  info_i18n "imagem $(basename "$IMG") reextraída e validada: $FS, $COUNT entradas" "image $(basename "$IMG") re-unpacked and validated: $FS, $COUNT entries" "imagen $(basename "$IMG") reextraída y validada: $FS, $COUNT entradas"
}

# ---------- PACK -----------------------------------------------------------
do_pack() {
  SRC="$1"; FST="$2"; OUTIMG="$3"; shift 3
  [ -d "$SRC" ] || die_i18n "pasta não encontrada: $SRC" "folder not found: $SRC" "carpeta no encontrada: $SRC"
  FORMAT=raw; MODE=ro; SIZE=""; SHRINK=0; COMP=lz4hc; LEVEL=8
  FSCONF=""; CTX=""; UUID=""; TS=1230768000; SRC_NAME=""
  WORKERS="$(detect_threads)"
  PART="$(basename "$OUTIMG")"; PART="${PART%.img}"
  while [ $# -gt 0 ]; do
    case "$1" in
      --raw) FORMAT=raw;; --sparse) FORMAT=sparse;;
      --rw) MODE=rw;; --ro) MODE=ro;;
      --size) SIZE="$2"; shift;; --shrink) SHRINK=1;;
      --comp) COMP="$2"; shift;; --level) LEVEL="$2"; shift;;
      --workers) WORKERS="$2"; shift;;
      --fsconfig) FSCONF="$2"; shift;; --contexts) CTX="$2"; shift;;
      --uuid) UUID="$2"; shift;;
      --mountpoint) PART="$2"; shift;;
      --source-name) SRC_NAME="$2"; shift;;
      --ts) TS="$2"; shift;;
      *) die "opção desconhecida: $1";;
    esac; shift
  done
  if [ -n "$UUID" ]; then
    case "$UUID" in
      ????????-????-????-????-????????????) ;;
      *) die "UUID EROFS inválido: $UUID" ;;
    esac
    UUID_HEX="$(printf '%s' "$UUID" | tr -d '-')"
    [ "${#UUID_HEX}" -eq 32 ] || die "UUID EROFS inválido: $UUID"
    case "$UUID_HEX" in
      *[!0-9a-fA-F]*) die "UUID EROFS inválido: $UUID" ;;
    esac
  fi

  # Normaliza mountpoint e detecta System-as-Root (SAR) automaticamente
  CLEAN_PART="$(printf '%s' "$PART" | sed 's|^/*||;s|/*$||')"
  if [ "$PART" = "/" ] || [ -z "$CLEAN_PART" ] ||
     { [ "$CLEAN_PART" = "system" ] && is_sar_tree "$SRC"; }; then
    MOUNT_ARG="/"
    FS_PREFIX=""
    VOL_LABEL="/"
    F2FS_LABEL="system"
    info_i18n "System-as-Root (SAR) detectado -> mountpoint=/" "System-as-Root (SAR) detected -> mountpoint=/" "System-as-Root (SAR) detectado -> mountpoint=/"
  else
    MOUNT_ARG="/$CLEAN_PART"
    FS_PREFIX="$CLEAN_PART"
    VOL_LABEL="$CLEAN_PART"
    F2FS_LABEL="$CLEAN_PART"
  fi

  if [ -n "$FSCONF" ]; then
    if [ -z "$SRC_NAME" ]; then
      BN="$(basename "$FSCONF")"
      SRC_NAME="${BN%_fs_config}"
    fi
    ORIGINAL_FSCONF="$FSCONF"
    FSCONF="$TMP/fs_config.complete"
    info_i18n "mesclando fs_config original (origem=$SRC_NAME, prefixo=${FS_PREFIX:-/})" "merging original fs_config (source=$SRC_NAME, prefix=${FS_PREFIX:-/})" "fusionando fs_config original (origen=$SRC_NAME, prefijo=${FS_PREFIX:-/})"
    complete_fsconfig "$ORIGINAL_FSCONF" "$SRC" "$FS_PREFIX" "$SRC_NAME" "$FSCONF"
  else
    FSCONF="$TMP/fs_config"
    info_i18n "gerando fs_config em lote" "generating fs_config in batch" "generando fs_config en lote"
    gen_fsconfig "$SRC" "$FS_PREFIX" "$FSCONF" || die "falha ao gerar fs_config"
  fi

  USED="$(measure_tree_bytes "$SRC")"
  RAWOUT="$TMP/out.img"

  case "$FST" in
    erofs)
      need mkfs.erofs
      case "$COMP" in lz4hc|lz4|lzma) ;; *) die "compressor EROFS inválido: $COMP";; esac
      case "$LEVEL" in ''|*[!0-9]*) die "nível EROFS inválido: $LEVEL";; esac
      [ "$LEVEL" -le 9 ] || die "nível EROFS fora do intervalo 0..9: $LEVEL"
      case "$WORKERS" in ''|*[!0-9]*) WORKERS=4 ;; esac
      [ "$WORKERS" -lt 1 ] && WORKERS=1
      EXTRA=""
      [ -f "$CTX" ] && EXTRA="$EXTRA --file-contexts=$CTX"
      if [ -n "$UUID" ]; then
        mkfs.erofs --workers="$WORKERS" -z"$COMP,$LEVEL" -T "$TS" -U "$UUID" --mount-point="$MOUNT_ARG" \
          --fs-config-file="$FSCONF" $EXTRA "$RAWOUT" "$SRC" || die "mkfs.erofs falhou"
      else
        mkfs.erofs --workers="$WORKERS" -z"$COMP,$LEVEL" -T "$TS" --mount-point="$MOUNT_ARG" \
          --fs-config-file="$FSCONF" $EXTRA "$RAWOUT" "$SRC" || die "mkfs.erofs falhou"
      fi ;;

    ext4)
      need mke2fs e2fsdroid e2fsck
      CANNED_FSCONF="$TMP/fs_config.canned"
      to_canned_fsconfig "$FSCONF" "$CANNED_FSCONF"
      if [ "$MODE" = ro ]; then
        MIN_SIZE=$(( USED + USED/8 + 32*1024*1024 ))
        MKE2FS_FEATURES="-O ext_attr,dir_index,filetype,extent,sparse_super,^has_journal"
      else
        MIN_SIZE=$(( USED + USED/7 + 64*1024*1024 ))
        MKE2FS_FEATURES="-O ext_attr,dir_index,filetype,extent,sparse_super,has_journal"
      fi
      if [ -z "$SIZE" ]; then
        SIZE="$MIN_SIZE"
      elif [ "$USED" -ge 1048576 ] && [ "$SIZE" -lt "$MIN_SIZE" ]; then
        warn_i18n "--size ($SIZE) menor que o mínimo seguro para EXT4 ($MIN_SIZE); ajustando automaticamente." "--size ($SIZE) is smaller than safe EXT4 minimum ($MIN_SIZE); adjusting automatically." "--size ($SIZE) es menor que el mínimo seguro para EXT4 ($MIN_SIZE); ajustando automáticamente."
        SIZE="$MIN_SIZE"
      fi
      BLOCKS=$(( (SIZE + 4095) / 4096 ))
      INODES=$(( $(find "$SRC" | wc -l) + 1024 ))
      mke2fs -t ext4 -b 4096 -m 0 -N "$INODES" $MKE2FS_FEATURES -L "$VOL_LABEL" -M "$MOUNT_ARG" \
        "$RAWOUT" "$BLOCKS" >"$TMP/mke2fs.log" 2>&1 || {
          cat "$TMP/mke2fs.log" >&2
          die "mke2fs falhou"
        }
      CT=""; [ -f "$CTX" ] && CT="-S $CTX"
      e2fsdroid -e -T "$TS" -C "$CANNED_FSCONF" $CT -f "$SRC" -a "$MOUNT_ARG" "$RAWOUT" \
        || die "e2fsdroid falhou"
      e2fsck -fy "$RAWOUT" >"$TMP/e2fsck.log" 2>&1
      FSCK_STATUS=$?
      [ "$FSCK_STATUS" -le 3 ] || {
        cat "$TMP/e2fsck.log" >&2
        die "e2fsck falhou com código $FSCK_STATUS"
      }
      if [ "$SHRINK" = 1 ]; then
        need resize2fs
        resize2fs -M "$RAWOUT" >"$TMP/resize2fs.log" 2>&1 || {
          cat "$TMP/resize2fs.log" >&2
          die "resize2fs falhou"
        }
        e2fsck -fy "$RAWOUT" >"$TMP/e2fsck2.log" 2>&1
        FSCK_STATUS=$?
        [ "$FSCK_STATUS" -le 3 ] || {
          cat "$TMP/e2fsck2.log" >&2
          die "e2fsck após resize2fs falhou com código $FSCK_STATUS"
        }
      fi ;;

    f2fs)
      need mkfs.f2fs
      if command -v sload.f2fs >/dev/null 2>&1; then
        SLOAD_BIN="sload.f2fs"
      elif command -v sload_f2fs >/dev/null 2>&1; then
        SLOAD_BIN="sload_f2fs"
      else
        die "ferramenta ausente: sload.f2fs (coloque em $TOOLS)"
      fi
      CANNED_FSCONF="$TMP/fs_config.canned"
      to_canned_fsconfig "$FSCONF" "$CANNED_FSCONF"
      MIN_SIZE=$(( USED + USED/4 + 128*1024*1024 ))
      if [ -z "$SIZE" ]; then
        SIZE="$MIN_SIZE"
      elif [ "$USED" -ge 1048576 ] && [ "$SIZE" -lt "$MIN_SIZE" ]; then
        warn_i18n "--size ($SIZE) menor que o mínimo seguro para F2FS ($MIN_SIZE); ajustando automaticamente." "--size ($SIZE) is smaller than safe F2FS minimum ($MIN_SIZE); adjusting automatically." "--size ($SIZE) es menor que el mínimo seguro para F2FS ($MIN_SIZE); ajustando automáticamente."
        SIZE="$MIN_SIZE"
      fi
      # Alinha ao segmento de 2 MiB (múltiplo exato de 4096 bytes) exigido pelo F2FS
      SEG_BYTES=$(( 2 * 1024 * 1024 ))
      SIZE=$(( (SIZE + SEG_BYTES - 1) / SEG_BYTES * SEG_BYTES ))
      : > "$RAWOUT"; dd if=/dev/zero of="$RAWOUT" bs=1 count=0 seek="$SIZE" 2>/dev/null ||
        die "falha ao alocar imagem F2FS de $SIZE bytes"
      mkfs.f2fs -f -g android -l "$F2FS_LABEL" -O extra_attr,inode_checksum,sb_checksum,project_quota -T "$TS" \
        "$RAWOUT" >"$TMP/mkfs_f2fs.log" 2>&1 || {
          cat "$TMP/mkfs_f2fs.log" >&2
          die "mkfs.f2fs falhou"
        }
      CT=""; [ -f "$CTX" ] && CT="-s $CTX"
      "$SLOAD_BIN" -f "$SRC" -C "$CANNED_FSCONF" $CT -T "$TS" -t "$MOUNT_ARG" "$RAWOUT" \
        || die "$SLOAD_BIN falhou"
      if command -v fsck.f2fs >/dev/null 2>&1; then
        fsck.f2fs -f "$RAWOUT" >"$TMP/fsck_f2fs.log" 2>&1 || {
          cat "$TMP/fsck_f2fs.log" >&2
          die "fsck.f2fs falhou"
        }
      fi ;;

    *) die "tipo inválido: $FST (use erofs, ext4 ou f2fs)";;
  esac

  if [ "$FORMAT" = sparse ]; then
    need img2simg; img2simg "$RAWOUT" "$OUTIMG" || die "img2simg falhou"
  else mv "$RAWOUT" "$OUTIMG"; fi
  info_i18n "gerado: $OUTIMG ($(du -h "$OUTIMG" | awk '{print $1}'))" "built: $OUTIMG ($(du -h "$OUTIMG" | awk '{print $1}'))" "generado: $OUTIMG ($(du -h "$OUTIMG" | awk '{print $1}'))"
}

# ---------- VBMETA ---------------------------------------------------------
do_vbmeta() {
  KIND="$1"; shift
  case "$KIND" in verity) ADD=1;; verification) ADD=2;; both) ADD=3;; *) die "use verity|verification|both";; esac
  for F in "$@"; do
    [ -f "$F" ] || { info_i18n "ignorado (não existe): $F" "skipped (not found): $F" "omitido (no existe): $F"; continue; }
    [ "$(stat -c '%s' "$F")" -ge 256 ] || { info_i18n "ignorado (vbmeta incompleto): $F" "skipped (incomplete vbmeta): $F" "omitido (vbmeta incompleto): $F"; continue; }
    [ "$(bytes_at "$F" 0 4)" = "65 86 66 48" ] || { info_i18n "ignorado (não é vbmeta AVB0): $F" "skipped (not AVB0 vbmeta): $F" "omitido (no es vbmeta AVB0): $F"; continue; }
    BACKUP=""
    if [ "${ROMTOOL_NO_BACKUP:-0}" != 1 ]; then
      cp "$F" "$F.bak"
      BACKUP=" (backup: $F.bak)"
    fi
    CUR=$(bytes_at "$F" 123 1)
    NEW=$(( CUR | ADD ))
    printf "$(printf '\\%03o' "$NEW")" | dd of="$F" bs=1 seek=123 count=1 conv=notrunc 2>/dev/null
    info "$F: flags $CUR -> $NEW$BACKUP"
  done
}

# ---------- main -----------------------------------------------------------
CMD="$1"; [ $# -gt 0 ] && shift
case "$CMD" in
  unpack) [ $# -ge 1 ] || die "uso: unpack <img> [saida]"; do_unpack "$@";;
  pack)   [ $# -ge 3 ] || die "uso: pack <pasta> <erofs|ext4|f2fs> <saida.img> [opções]"; do_pack "$@";;
  validate) [ $# -ge 3 ] || die "uso: validate <pasta> <erofs|ext4|f2fs> <imagem>"; do_validate_boot "$@";;
  vbmeta) [ $# -ge 2 ] || die "uso: vbmeta <verity|verification|both> <img>..."; do_vbmeta "$@";;
  detect) R="$(to_raw "$1")"; detect_fs "$R";;
  *) sed -n '2,25p' "$0"; exit 1;;
esac
