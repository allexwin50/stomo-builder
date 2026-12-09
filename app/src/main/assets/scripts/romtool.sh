#!/system/bin/sh
# romtool.sh - desempacotar/empacotar EroFS, Ext4, F2FS e patch de vbmeta
# Compatível com mksh/ash do Android (terminal, Termux, MT Manager).
#
# Dependências (binários ARM64 estáticos em $TOOLS):
#   busybox        (od, dd, stat, find, du, awk, tr)
#   simg2img       (libsparse)   img2simg
#   mkfs.erofs     extract.erofs (ou fsck.erofs)   -> erofs-utils
#   mke2fs  e2fsck  resize2fs  debugfs  e2fsdroid  -> e2fsprogs + AOSP
#   mkfs.f2fs  sload_f2fs  extract.f2fs (ou dump.f2fs) -> f2fs-tools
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
#   --cluster-size <bytes>     erofs: tamanho do cluster (padrão: 16384, DNA Tools)
#   --fsconfig <arquivo>       fs_config (uid gid modo) já pronto
#   --contexts <arquivo>       file_contexts para rótulos SELinux
#   --uuid <uuid>              erofs: UUID da imagem de origem
#   --mountpoint <nome>        nome da partição (padrão: nome do arquivo de saída)
#   --ts <epoch>               timestamp fixo (padrão: 1230768000)

TOOLS="${TOOLS:-$(cd "$(dirname "$0")" && pwd)/tools}"
export PATH="$TOOLS:$PATH"
TMP="${TMPDIR:-/data/local/tmp}/romtool.$$"
mkdir -p "$TMP" || { echo "Sem permissão para criar $TMP"; exit 1; }
trap 'rm -rf "$TMP"' EXIT INT TERM

die()  { echo "ERRO: $*" >&2; exit 1; }
info() { echo "- $*"; }
need() { for t in "$@"; do command -v "$t" >/dev/null 2>&1 || die "ferramenta ausente: $t (coloque em $TOOLS)"; done; }

# ---------- detecção -------------------------------------------------------
# bytes em decimal a partir de um offset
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

# ---------- fs_config a partir de uma árvore -------------------------------
# formato: caminho uid gid modo   (como o fs_config do AOSP)
gen_fsconfig() {  # <pasta> <nome_particao> <saida>
  source_dir="$1"
  partition="$2"
  ( cd "$source_dir" || exit 1
    printf '/ 0 0 0755\n'
    printf '/%s 0 0 0755\n' "$partition"
    find . -mindepth 1 -print | sed 's|^\./||' | while IFS= read -r p; do
      [ -n "$p" ] || continue
      set -f
      stat_values="$(stat -c '%u %g %a' "$p" 2>/dev/null)" || {
        echo "ERRO: não foi possível ler proprietário e permissões de $p" >&2
        exit 1
      }
      set -- $stat_values
      [ "$#" -eq 3 ] || {
        echo "ERRO: metadados inválidos para $p: $stat_values" >&2
        exit 1
      }
      uid="$1"
      gid="$2"
      mode="$3"
      case "$uid" in ''|*[!0-9]*)
        echo "ERRO: UID inválido para $p: $uid" >&2
        exit 1 ;;
      esac
      case "$gid" in ''|*[!0-9]*)
        echo "ERRO: GID inválido para $p: $gid" >&2
        exit 1 ;;
      esac
      case "$mode" in
        755|775|777|700|750|711|555|444|000) mode="0$mode" ;;
        ''|*[!0-9]*)
          echo "ERRO: permissões inválidas para $p: $mode" >&2
          exit 1 ;;
        *) mode="0$mode" ;;
      esac
      printf '/%s/%s %s %s %s\n' "$partition" "$p" "$uid" "$gid" "$mode"
    done ) > "$3"
}

complete_fsconfig() {  # <config original> <pasta> <partição> <saída>
  ORIGINAL="$1"
  SOURCE="$2"
  PARTITION="$3"
  GENERATED="$TMP/fs_config.generated"
  [ -r "$ORIGINAL" ] || die "fs_config original não pode ser lido: $ORIGINAL"
  gen_fsconfig "$SOURCE" "$PARTITION" "$GENERATED" ||
    die "falha ao gerar metadados padrão para caminhos ausentes no fs_config"
  awk -v partition="$PARTITION" '
    function path_key(path) {
      sub(/^\/+/, "", path)
      return path
    }
    function mount_path(path) {
      path = path_key(path)
      if (path == "") return "/" partition
      if (path == partition || index(path, partition "/") == 1) return "/" path
      return "/" partition "/" path
    }
    FILENAME == ARGV[1] {
      original[++original_count] = $0
      if ($0 !~ /^[[:space:]]*#/ && NF >= 4) {
        key = path_key($1)
        present[key] = 1
      }
      next
    }
    FILENAME == ARGV[2] {
      generated[++generated_count] = $0
      next
    }
    END {
      for (i = 1; i <= original_count; i++) print original[i]
      for (i = 1; i <= original_count; i++) {
        line = original[i]
        if (line ~ /^[[:space:]]*#/ || split(line, fields) < 4) continue
        alias = mount_path(fields[1])
        key = path_key(alias)
        if (!(key in present)) {
          sub(/^[^[:space:]]+[[:space:]]*/, "", line)
          print alias " " line
          present[key] = 1
        }
      }
      for (i = 1; i <= generated_count; i++) {
        split(generated[i], fields)
        key = path_key(fields[1])
        if (!(key in present)) {
          print generated[i]
          present[key] = 1
        }
      }
    }
  ' "$ORIGINAL" "$GENERATED" > "$4" || die "falha ao completar fs_config original"
}

# ---------- UNPACK ---------------------------------------------------------
do_unpack() {
  IMG="$1"; [ -f "$IMG" ] || die "arquivo não encontrado: $IMG"
  NAME="$(basename "$IMG")"; NAME="${NAME%.img}"
  MOUNT_POINT="${3:-$NAME}"
  OUT="${2:-$(dirname "$IMG")/$NAME}"
  while [ "$OUT" != "/" ] && [ "${OUT%/}" != "$OUT" ]; do OUT="${OUT%/}"; done
  RAW="$(to_raw "$IMG")"
  FS="$(detect_fs "$RAW")"
  info "$NAME: sistema de arquivos detectado = $FS"
  printf 'ROMTOOL_FS=%s\n' "$FS"
  mkdir -p "$OUT"

  case "$FS" in
    erofs)
      if command -v extract.erofs >/dev/null 2>&1; then
        extract.erofs -i "$RAW" -x -o "$OUT" || die "extract.erofs falhou"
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
        need debugfs      # sem root: rdump (perde uid/gid/xattr/rótulos)
        debugfs -R "rdump / $OUT" "$RAW" >/dev/null 2>&1 || die "debugfs rdump falhou"
      fi ;;
    f2fs)
      if command -v extract.f2fs >/dev/null 2>&1; then
        extract.f2fs -o "$OUT" "$RAW" || die "extract.f2fs falhou"
      elif command -v dump.f2fs >/dev/null 2>&1; then
        dump.f2fs -r -o "$OUT" "$RAW" || die "dump.f2fs falhou"
      else die "precisa de extract.f2fs ou dump.f2fs"; fi ;;
    *) die "formato não reconhecido (pode ser boot/vbmeta/super: use lpunpack para super)";;
  esac

    # EROFS tools can wrap the extracted tree in either the logical mountpoint
    # or the image's physical partition name (for example, product_a).
    if [ "$FS" = "erofs" ]; then
      # Keep extractor-generated filesystem metadata outside the partition tree.
      META_DIR="${OUT%/}.romtool-metadata"
      MOVED_METADATA=0
      for META_TYPE in file_contexts fs_config fs_options; do
        META_FILE="$OUT/config/${NAME}_${META_TYPE}"
        if [ -f "$META_FILE" ]; then
          mkdir -p "$META_DIR" || die "falha ao criar diretório de metadados EROFS"
          mv -f "$META_FILE" "$META_DIR/" || die "falha ao preservar metadados EROFS"
          MOVED_METADATA=1
        fi
      done
      if [ "$MOVED_METADATA" = 1 ] && [ -d "$OUT/config" ] &&
        [ -z "$(find "$OUT/config" -mindepth 1 -print -quit)" ]; then
        rmdir "$OUT/config" || die "falha ao remover diretório de metadados EROFS vazio"
      fi

      WRAPPED_ROOT=""
      if [ -d "$OUT/$MOUNT_POINT" ]; then
        WRAPPED_ROOT="$OUT/$MOUNT_POINT"
      elif [ "$NAME" != "$MOUNT_POINT" ] && [ -d "$OUT/$NAME" ]; then
        WRAPPED_ROOT="$OUT/$NAME"
      fi
      if [ -n "$WRAPPED_ROOT" ]; then
        OTHER_ENTRY="$(find "$OUT" -mindepth 1 -maxdepth 1 ! -path "$WRAPPED_ROOT" -print -quit)"
        if [ -z "$OTHER_ENTRY" ]; then
          STAGED_ROOT="${OUT%/}.romtool-root.$$"
          if [ -e "$STAGED_ROOT" ] || [ -L "$STAGED_ROOT" ]; then
            die "caminho temporário de normalização já existe: $STAGED_ROOT"
          fi
          mv "$WRAPPED_ROOT" "$STAGED_ROOT" ||
            die "falha ao preparar a raiz EROFS para normalização"
          cp -a "$STAGED_ROOT"/. "$OUT"/ ||
            die "falha ao normalizar a raiz extraída; conteúdo preservado em $STAGED_ROOT"
          rm -rf "$STAGED_ROOT" || die "falha ao remover raiz EROFS temporária"
        else
          info "mantendo diretório $WRAPPED_ROOT: a extração também contém conteúdo na raiz"
        fi
      fi
    fi
  info "extraído em: $OUT"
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
    SOURCE_META="$(stat -c '%u:%g:%a' "$SOURCE")"
    IMAGE_META="$(stat -c '%u:%g:%a' "$IMAGE_ENTRY")"
    [ "$SOURCE_META" = "$IMAGE_META" ] ||
      die "proprietário ou permissões alterados após recompilação: $ENTRY ($SOURCE_META != $IMAGE_META)"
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
    SOURCE_META="$(stat -c '%u:%g:%a' "$SOURCE")"
    IMAGE_META="$(stat -c '%u:%g:%a' "$IMAGE_ENTRY")"
    [ "$SOURCE_META" = "$IMAGE_META" ] ||
      die "proprietário ou permissões alterados após recompilação: $ENTRY ($SOURCE_META != $IMAGE_META)"
  done < "$TMP/source.manifest"

  COUNT="$(wc -l < "$TMP/source.manifest" | tr -d ' ')"
  [ "$COUNT" -gt 0 ] || die "partição $(basename "$DIR") recompilada está vazia"
  printf 'ROMTOOL_VALIDATE=OK\n'
  info "imagem $(basename "$IMG") reextraída e validada: $FS, $COUNT entradas"
}

# ---------- PACK -----------------------------------------------------------
do_pack() {
  SRC="$1"; FST="$2"; OUTIMG="$3"; shift 3
  [ -d "$SRC" ] || die "pasta não encontrada: $SRC"
  FORMAT=raw; MODE=ro; SIZE=""; SHRINK=0; COMP=lz4hc; LEVEL=8
  FSCONF=""; CTX=""; UUID=""; TS=1230768000; CLUSTER_SIZE=""
  PART="$(basename "$OUTIMG")"; PART="${PART%.img}"
  while [ $# -gt 0 ]; do
    case "$1" in
      --raw) FORMAT=raw;; --sparse) FORMAT=sparse;;
      --rw) MODE=rw;; --ro) MODE=ro;;
      --size) SIZE="$2"; shift;; --shrink) SHRINK=1;;
      --comp) COMP="$2"; shift;; --level) LEVEL="$2"; shift;;
      --cluster-size) CLUSTER_SIZE="$2"; shift;;
      --fsconfig) FSCONF="$2"; shift;; --contexts) CTX="$2"; shift;;
      --uuid) UUID="$2"; shift;;
      --mountpoint) PART="$2"; shift;; --ts) TS="$2"; shift;;
      *) die "opção desconhecida: $1";;
    esac; shift
  done
  if [ "$FST" = "erofs" ] && [ -z "$CLUSTER_SIZE" ]; then
    CLUSTER_SIZE=16384
  fi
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

  if [ -n "$FSCONF" ]; then
    ORIGINAL_FSCONF="$FSCONF"
    FSCONF="$TMP/fs_config.complete"
    info "preservando metadados originais e completando caminhos ausentes no fs_config"
    complete_fsconfig "$ORIGINAL_FSCONF" "$SRC" "$PART" "$FSCONF"
  else
    FSCONF="$TMP/fs_config"
    info "gerando fs_config"
    gen_fsconfig "$SRC" "$PART" "$FSCONF" || die "falha ao gerar fs_config"
  fi
  USED=$(du -sb "$SRC" | awk '{print $1}')
  RAWOUT="$TMP/out.img"
  if [ -n "$CLUSTER_SIZE" ] && [ "$FST" != "erofs" ]; then
    die "--cluster-size só pode ser usado com EROFS"
  fi
  case "$FST" in
    erofs)
      need mkfs.erofs
      case "$COMP" in lz4hc|lz4|lzma) ;; *) die "compressor EROFS inválido: $COMP";; esac
      case "$LEVEL" in ''|*[!0-9]*) die "nível EROFS inválido: $LEVEL";; esac
      [ "$LEVEL" -le 9 ] || die "nível EROFS fora do intervalo 0..9: $LEVEL"
      MKFS_CLUSTER_ARGS=""
      if [ -n "$CLUSTER_SIZE" ]; then
        case "$CLUSTER_SIZE" in ''|*[!0-9]*) die "tamanho de cluster EROFS inválido: $CLUSTER_SIZE";; esac
        [ "$CLUSTER_SIZE" -ge 4096 ] && [ "$CLUSTER_SIZE" -le 1048576 ] ||
          die "tamanho de cluster EROFS fora do intervalo 4096..1048576: $CLUSTER_SIZE"
        [ $((CLUSTER_SIZE & (CLUSTER_SIZE - 1))) -eq 0 ] ||
          die "tamanho de cluster EROFS deve ser potência de 2: $CLUSTER_SIZE"
        MKFS_CLUSTER_ARGS="-C $CLUSTER_SIZE"
      fi
      EXTRA=""
      [ -f "$CTX" ] && EXTRA="$EXTRA --file-contexts=$CTX"
      if [ -n "$UUID" ]; then
        mkfs.erofs -z"$COMP,$LEVEL" $MKFS_CLUSTER_ARGS -T "$TS" -U "$UUID" --mount-point="/$PART" \
          --fs-config-file="$FSCONF" $EXTRA "$RAWOUT" "$SRC" || die "mkfs.erofs falhou"
      else
        mkfs.erofs -z"$COMP,$LEVEL" $MKFS_CLUSTER_ARGS -T "$TS" --mount-point="/$PART" \
          --fs-config-file="$FSCONF" $EXTRA "$RAWOUT" "$SRC" || die "mkfs.erofs falhou"
      fi ;;

    ext4)
      need mke2fs e2fsdroid e2fsck
      if [ -z "$SIZE" ]; then   # +8% de folga + 16 MiB para metadados/inodes
        SIZE=$(( USED + USED/12 + 16*1024*1024 ))
      fi
      BLOCKS=$(( (SIZE + 4095) / 4096 ))
      INODES=$(( $(find "$SRC" | wc -l) + 512 ))
      MKE2FS_FEATURES=""
      [ "$MODE" = ro ] && MKE2FS_FEATURES="-O ^has_journal"
      mke2fs -t ext4 -b 4096 -m 0 -N "$INODES" $MKE2FS_FEATURES -L "$PART" -M "/$PART" \
        "$RAWOUT" "$BLOCKS" >/dev/null 2>&1 || die "mke2fs falhou"
      CT=""; [ -f "$CTX" ] && CT="-S $CTX"
      e2fsdroid -e -T "$TS" -C "$FSCONF" $CT -f "$SRC" -a "/$PART" "$RAWOUT" \
        || die "e2fsdroid falhou"
      e2fsck -fy "$RAWOUT" >/dev/null 2>&1
      FSCK_STATUS=$?
      [ "$FSCK_STATUS" -le 3 ] || die "e2fsck falhou com código $FSCK_STATUS"
      if [ "$SHRINK" = 1 ]; then need resize2fs; resize2fs -M "$RAWOUT" >/dev/null 2>&1; fi ;;

    f2fs)
      need mkfs.f2fs sload_f2fs
      [ -n "$SIZE" ] || SIZE=$(( USED + USED/4 + 96*1024*1024 ))  # f2fs exige mais folga
      SIZE=$(( (SIZE + 4095) / 4096 * 4096 ))
      : > "$RAWOUT"; dd if=/dev/zero of="$RAWOUT" bs=1 count=0 seek="$SIZE" 2>/dev/null
      mkfs.f2fs -f -l "$PART" -O extra_attr,inode_checksum,sb_checksum,project_quota \
        "$RAWOUT" >/dev/null 2>&1 || die "mkfs.f2fs falhou"
      CT=""; [ -f "$CTX" ] && CT="-s $CTX"
      sload_f2fs -f "$SRC" -C "$FSCONF" $CT -T "$TS" -t "/$PART" "$RAWOUT" \
        || die "sload_f2fs falhou" ;;

    *) die "tipo inválido: $FST (use erofs, ext4 ou f2fs)";;
  esac

  if [ "$FORMAT" = sparse ]; then
    need img2simg; img2simg "$RAWOUT" "$OUTIMG" || die "img2simg falhou"
  else mv "$RAWOUT" "$OUTIMG"; fi
  info "gerado: $OUTIMG ($(du -h "$OUTIMG" | awk '{print $1}'))"
}

# ---------- VBMETA ---------------------------------------------------------
# Cabeçalho AVB: "AVB0" no início; campo "flags" (uint32 big-endian) em 120..123.
#   bit0 (0x01) = HASHTREE_DISABLED     -> desativa dm-verity
#   bit1 (0x02) = VERIFICATION_DISABLED -> desativa a verificação
do_vbmeta() {
  KIND="$1"; shift
  case "$KIND" in verity) ADD=1;; verification) ADD=2;; both) ADD=3;; *) die "use verity|verification|both";; esac
  for F in "$@"; do
    [ -f "$F" ] || { echo "ignorado (não existe): $F"; continue; }
    [ "$(stat -c '%s' "$F")" -ge 256 ] || { echo "ignorado (vbmeta incompleto): $F"; continue; }
    [ "$(bytes_at "$F" 0 4)" = "65 86 66 48" ] || { echo "ignorado (não é vbmeta AVB0): $F"; continue; }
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
