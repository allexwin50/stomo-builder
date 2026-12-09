#!/system/bin/sh
# romtool.sh - desempacotar/empacotar EroFS, Ext4, F2FS e patch de vbmeta
# Compatível com mksh/ash do Android (terminal, Termux, MT Manager).
# Corrigido para System-as-Root (SAR) no padrão DNA Android Tools.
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
#   --fsconfig <arquivo>       fs_config original (preserva capabilities=0x...)
#   --contexts <arquivo>       file_contexts para rótulos SELinux
#   --uuid <uuid>              erofs: UUID da imagem de origem
#   --mountpoint <nome|/>      ponto de montagem ("/" para system SAR)
#   --source-name <nome>       nome físico da origem (ex.: system_a) para normalizar fs_config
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
bytes_at() { od -An -tu1 -j"$2" -N"$3" "$1" 2>/dev/null | tr -s ' \n' ' ' | sed 's/^ //;s/ $//'; }

is_sparse() { [ "$(bytes_at "$1" 0 4)" = "58 255 38 237" ]; }   # 3a ff 26 ed

detect_fs() {  # imagem RAW
  if   [ "$(bytes_at "$1" 1024 4)" = "226 225 245 224" ]; then echo erofs   # E0F5E1E2 (LE)
  elif [ "$(bytes_at "$1" 1080 2)" = "83 239" ];          then echo ext4    # EF53
  elif [ "$(bytes_at "$1" 1024 4)" = "16 32 245 242" ];   then echo f2fs    # F2F52010 (LE)
  else echo unknown; fi
}

to_raw() {
  if is_sparse "$1"; then
    need simg2img
    simg2img "$1" "$TMP/raw.img" >/dev/null || die "simg2img falhou"
    echo "$TMP/raw.img"
  else echo "$1"; fi
}

# Detecta automaticamente árvore System-as-Root (Android 10+ system.img)
is_sar_tree() {  # <pasta>
  [ -d "$1/system" ] && (
    [ -f "$1/system/build.prop" ] ||
    [ -e "$1/system/bin/init" ] ||
    [ -L "$1/init" ] ||
    [ -f "$1/init" ]
  )
}

# Normaliza modo octal para exatamente 4 dígitos (ex.: 755 -> 0755, 4755 -> 4755)
normalize_mode() {
  m="$1"
  case "$m" in
    ''|*[!0-7]*) return 1 ;;
    ?)    printf '000%s' "$m" ;;
    ??)   printf '00%s' "$m" ;;
    ???)  printf '0%s' "$m" ;;
    ????) printf '%s' "$m" ;;
    *)    return 1 ;;
  esac
}

# ---------- fs_config a partir de uma árvore -------------------------------
# Formato AOSP/DNA:
#   SAR (prefixo vazio):  / 0 0 0755  e  system/bin/init 0 2000 0755
#   Demais partições:     / 0 0 0755, product 0 0 0755 e product/etc/build.prop 0 0 0644
gen_fsconfig() {  # <pasta> <prefixo_ou_vazio> <saida>
  source_dir="$1"
  prefix="$2"
  ( cd "$source_dir" || exit 1
    printf '/ 0 0 0755\n'
    if [ -n "$prefix" ]; then
      printf '%s 0 0 0755\n' "$prefix"
    fi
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
      mode="$(normalize_mode "$3")" || {
        echo "ERRO: permissões inválidas para $p: $3" >&2
        exit 1
      }
      case "$uid" in ''|*[!0-9]*) echo "ERRO: UID inválido para $p: $uid" >&2; exit 1 ;; esac
      case "$gid" in ''|*[!0-9]*) echo "ERRO: GID inválido para $p: $gid" >&2; exit 1 ;; esac
      if [ -n "$prefix" ]; then
        printf '%s/%s %s %s %s\n' "$prefix" "$p" "$uid" "$gid" "$mode"
      else
        printf '%s %s %s %s\n' "$p" "$uid" "$gid" "$mode"
      fi
    done ) > "$3"
}

# Mescla fs_config original do extract.erofs (preservando capabilities=0x...)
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
    function norm_entry(raw,   p) {
      p = raw
      sub(/^\/+/, "", p)
      # Remove prefixo físico gerado pelo extract.erofs (ex.: system_a ou system_a/...)
      if (src_name != "") {
        if (p == src_name) {
          p = ""
        } else if (index(p, src_name "/") == 1) {
          p = substr(p, length(src_name) + 2)
        }
      }
      # Se não for SAR (prefix != ""), garante o prefixo da partição (ex.: product/...)
      if (prefix != "") {
        if (p == "") return prefix
        if (p == prefix || index(p, prefix "/") == 1) return p
        return prefix "/" p
      }
      # Para SAR (prefix == ""), raiz é "/" e subcaminhos ficam sem barra inicial
      if (p == "") return "/"
      return p
    }
    FILENAME == ARGV[1] {
      if ($0 ~ /^[[:space:]]*$/ || $0 ~ /^[[:space:]]*#/) next
      if (NF < 4) next
      path = norm_entry($1)
      rest = $0
      sub(/^[^[:space:]]+[[:space:]]+/, "", rest)
      if (!(path in seen)) {
        seen[path] = 1
        print path " " rest
      }
      next
    }
    FILENAME == ARGV[2] {
      if ($0 ~ /^[[:space:]]*$/ || $0 ~ /^[[:space:]]*#/) next
      path = $1
      if (!(path in seen)) {
        seen[path] = 1
        print $0
      }
    }
  ' "$ORIGINAL" "$GENERATED" > "$OUT_FILE" || die "falha ao mesclar fs_config original"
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
        need debugfs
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

  if [ "$FS" = "erofs" ]; then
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
    if [ -d "$OUT/$NAME" ] && [ "$NAME" != "$MOUNT_POINT" ]; then
      WRAPPED_ROOT="$OUT/$NAME"
    elif [ -d "$OUT/$MOUNT_POINT" ]; then
      WRAPPED_ROOT="$OUT/$MOUNT_POINT"
    fi
    if [ -n "$WRAPPED_ROOT" ]; then
      OTHER_ENTRY="$(find "$OUT" -mindepth 1 -maxdepth 1 ! -path "$WRAPPED_ROOT" -print -quit)"
      if [ -z "$OTHER_ENTRY" ]; then
        STAGED_ROOT="${OUT%/}.romtool-root.$$"
        [ -e "$STAGED_ROOT" ] || [ -L "$STAGED_ROOT" ] &&
          die "caminho temporário de normalização já existe: $STAGED_ROOT"
        mv "$WRAPPED_ROOT" "$STAGED_ROOT" || die "falha ao preparar raiz EROFS"
        cp -a "$STAGED_ROOT"/. "$OUT"/ || die "falha ao normalizar raiz extraída"
        rm -rf "$STAGED_ROOT" || die "falha ao remover raiz temporária"
      else
        info "mantendo diretório $WRAPPED_ROOT: extração já contém raiz completa (SAR)"
      fi
    fi
  fi
  info "extraído em: $OUT"
}

# ---------- PACK -----------------------------------------------------------
do_pack() {
  SRC="$1"; FST="$2"; OUTIMG="$3"; shift 3
  [ -d "$SRC" ] || die "pasta não encontrada: $SRC"
  FORMAT=raw; MODE=ro; SIZE=""; SHRINK=0; COMP=lz4hc; LEVEL=8
  FSCONF=""; CTX=""; UUID=""; TS=1230768000; SRC_NAME=""
  PART="$(basename "$OUTIMG")"; PART="${PART%.img}"
  while [ $# -gt 0 ]; do
    case "$1" in
      --raw) FORMAT=raw;; --sparse) FORMAT=sparse;;
      --rw) MODE=rw;; --ro) MODE=ro;;
      --size) SIZE="$2"; shift;; --shrink) SHRINK=1;;
      --comp) COMP="$2"; shift;; --level) LEVEL="$2"; shift;;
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
    case "$UUID_HEX" in *[!0-9a-fA-F]*) die "UUID EROFS inválido: $UUID" ;; esac
  fi

  # Normaliza mountpoint e detecta System-as-Root (SAR) automaticamente
  CLEAN_PART="$(printf '%s' "$PART" | sed 's|^/*||;s|/*$||')"
  if [ "$PART" = "/" ] || [ -z "$CLEAN_PART" ] ||
     { [ "$CLEAN_PART" = "system" ] && is_sar_tree "$SRC"; }; then
    MOUNT_ARG="/"
    FS_PREFIX=""
    VOL_LABEL="/"
    F2FS_LABEL="system"
    info "System-as-Root (SAR) detectado -> mountpoint=/"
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
    info "mesclando fs_config original (origem=$SRC_NAME, prefixo=${FS_PREFIX:-/})"
    complete_fsconfig "$ORIGINAL_FSCONF" "$SRC" "$FS_PREFIX" "$SRC_NAME" "$FSCONF"
  else
    FSCONF="$TMP/fs_config"
    info "gerando fs_config (prefixo=${FS_PREFIX:-/})"
    gen_fsconfig "$SRC" "$FS_PREFIX" "$FSCONF" || die "falha ao gerar fs_config"
  fi

  USED=$(du -sb "$SRC" | awk '{print $1}')
  RAWOUT="$TMP/out.img"

  case "$FST" in
    erofs)
      need mkfs.erofs
      case "$COMP" in lz4hc|lz4|lzma) ;; *) die "compressor EROFS inválido: $COMP";; esac
      case "$LEVEL" in ''|*[!0-9]*) die "nível EROFS inválido: $LEVEL";; esac
      [ "$LEVEL" -le 9 ] || die "nível EROFS fora do intervalo 0..9: $LEVEL"
      EXTRA=""
      [ -f "$CTX" ] && EXTRA="$EXTRA --file-contexts=$CTX"
      if [ -n "$UUID" ]; then
        mkfs.erofs -z"$COMP,$LEVEL" -T "$TS" -U "$UUID" --mount-point="$MOUNT_ARG" \
          --fs-config-file="$FSCONF" $EXTRA "$RAWOUT" "$SRC" || die "mkfs.erofs falhou"
      else
        mkfs.erofs -z"$COMP,$LEVEL" -T "$TS" --mount-point="$MOUNT_ARG" \
          --fs-config-file="$FSCONF" $EXTRA "$RAWOUT" "$SRC" || die "mkfs.erofs falhou"
      fi ;;

    ext4)
      need mke2fs e2fsdroid e2fsck
      if [ -z "$SIZE" ]; then
        SIZE=$(( USED + USED/12 + 16*1024*1024 ))
      fi
      BLOCKS=$(( (SIZE + 4095) / 4096 ))
      INODES=$(( $(find "$SRC" | wc -l) + 512 ))
      MKE2FS_FEATURES=""
      [ "$MODE" = ro ] && MKE2FS_FEATURES="-O ^has_journal"
      mke2fs -t ext4 -b 4096 -m 0 -N "$INODES" $MKE2FS_FEATURES -L "$VOL_LABEL" -M "$MOUNT_ARG" \
        "$RAWOUT" "$BLOCKS" >/dev/null 2>&1 || die "mke2fs falhou"
      CT=""; [ -f "$CTX" ] && CT="-S $CTX"
      e2fsdroid -e -T "$TS" -C "$FSCONF" $CT -f "$SRC" -a "$MOUNT_ARG" "$RAWOUT" \
        || die "e2fsdroid falhou"
      e2fsck -fy "$RAWOUT" >/dev/null 2>&1
      FSCK_STATUS=$?
      [ "$FSCK_STATUS" -le 3 ] || die "e2fsck falhou com código $FSCK_STATUS"
      if [ "$SHRINK" = 1 ]; then need resize2fs; resize2fs -M "$RAWOUT" >/dev/null 2>&1; fi ;;

    f2fs)
      need mkfs.f2fs sload_f2fs
      [ -n "$SIZE" ] || SIZE=$(( USED + USED/4 + 96*1024*1024 ))
      SIZE=$(( (SIZE + 4095) / 4096 * 4096 ))
      : > "$RAWOUT"; dd if=/dev/zero of="$RAWOUT" bs=1 count=0 seek="$SIZE" 2>/dev/null
      mkfs.f2fs -f -l "$F2FS_LABEL" -O extra_attr,inode_checksum,sb_checksum,project_quota \
        "$RAWOUT" >/dev/null 2>&1 || die "mkfs.f2fs falhou"
      CT=""; [ -f "$CTX" ] && CT="-s $CTX"
      sload_f2fs -f "$SRC" -C "$FSCONF" $CT -T "$TS" -t "$MOUNT_ARG" "$RAWOUT" \
        || die "sload_f2fs falhou" ;;

    *) die "tipo inválido: $FST (use erofs, ext4 ou f2fs)";;
  esac

  if [ "$FORMAT" = sparse ]; then
    need img2simg; img2simg "$RAWOUT" "$OUTIMG" || die "img2simg falhou"
  else mv "$RAWOUT" "$OUTIMG"; fi
  info "gerado: $OUTIMG ($(du -h "$OUTIMG" | awk '{print $1}'))"
}

# ---------- VBMETA ---------------------------------------------------------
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
  vbmeta) [ $# -ge 2 ] || die "uso: vbmeta <verity|verification|both> <img>..."; do_vbmeta "$@";;
  detect) R="$(to_raw "$1")"; detect_fs "$R";;
  *) sed -n '2,25p' "$0"; exit 1;;
esac
#!/system/bin/sh
# romtool.sh - desempacotar/empacotar EroFS, Ext4, F2FS e patch de vbmeta
# Compatível com mksh/ash do Android (terminal, Termux, MT Manager).
# Corrigido para System-as-Root (SAR) no padrão DNA Android Tools.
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
#   --fsconfig <arquivo>       fs_config original (preserva capabilities=0x...)
#   --contexts <arquivo>       file_contexts para rótulos SELinux
#   --uuid <uuid>              erofs: UUID da imagem de origem
#   --mountpoint <nome|/>      ponto de montagem ("/" para system SAR)
#   --source-name <nome>       nome físico da origem (ex.: system_a) para normalizar fs_config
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
bytes_at() { od -An -tu1 -j"$2" -N"$3" "$1" 2>/dev/null | tr -s ' \n' ' ' | sed 's/^ //;s/ $//'; }

is_sparse() { [ "$(bytes_at "$1" 0 4)" = "58 255 38 237" ]; }   # 3a ff 26 ed

detect_fs() {  # imagem RAW
  if   [ "$(bytes_at "$1" 1024 4)" = "226 225 245 224" ]; then echo erofs   # E0F5E1E2 (LE)
  elif [ "$(bytes_at "$1" 1080 2)" = "83 239" ];          then echo ext4    # EF53
  elif [ "$(bytes_at "$1" 1024 4)" = "16 32 245 242" ];   then echo f2fs    # F2F52010 (LE)
  else echo unknown; fi
}

to_raw() {
  if is_sparse "$1"; then
    need simg2img
    simg2img "$1" "$TMP/raw.img" >/dev/null || die "simg2img falhou"
    echo "$TMP/raw.img"
  else echo "$1"; fi
}

# Detecta automaticamente árvore System-as-Root (Android 10+ system.img)
is_sar_tree() {  # <pasta>
  [ -d "$1/system" ] && (
    [ -f "$1/system/build.prop" ] ||
    [ -e "$1/system/bin/init" ] ||
    [ -L "$1/init" ] ||
    [ -f "$1/init" ]
  )
}

# Normaliza modo octal para exatamente 4 dígitos (ex.: 755 -> 0755, 4755 -> 4755)
normalize_mode() {
  m="$1"
  case "$m" in
    ''|*[!0-7]*) return 1 ;;
    ?)    printf '000%s' "$m" ;;
    ??)   printf '00%s' "$m" ;;
    ???)  printf '0%s' "$m" ;;
    ????) printf '%s' "$m" ;;
    *)    return 1 ;;
  esac
}

# ---------- fs_config a partir de uma árvore -------------------------------
# Formato AOSP/DNA:
#   SAR (prefixo vazio):  / 0 0 0755  e  system/bin/init 0 2000 0755
#   Demais partições:     / 0 0 0755, product 0 0 0755 e product/etc/build.prop 0 0 0644
gen_fsconfig() {  # <pasta> <prefixo_ou_vazio> <saida>
  source_dir="$1"
  prefix="$2"
  ( cd "$source_dir" || exit 1
    printf '/ 0 0 0755\n'
    if [ -n "$prefix" ]; then
      printf '%s 0 0 0755\n' "$prefix"
    fi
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
      mode="$(normalize_mode "$3")" || {
        echo "ERRO: permissões inválidas para $p: $3" >&2
        exit 1
      }
      case "$uid" in ''|*[!0-9]*) echo "ERRO: UID inválido para $p: $uid" >&2; exit 1 ;; esac
      case "$gid" in ''|*[!0-9]*) echo "ERRO: GID inválido para $p: $gid" >&2; exit 1 ;; esac
      if [ -n "$prefix" ]; then
        printf '%s/%s %s %s %s\n' "$prefix" "$p" "$uid" "$gid" "$mode"
      else
        printf '%s %s %s %s\n' "$p" "$uid" "$gid" "$mode"
      fi
    done ) > "$3"
}

# Mescla fs_config original do extract.erofs (preservando capabilities=0x...)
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
    function norm_entry(raw,   p) {
      p = raw
      sub(/^\/+/, "", p)
      # Remove prefixo físico gerado pelo extract.erofs (ex.: system_a ou system_a/...)
      if (src_name != "") {
        if (p == src_name) {
          p = ""
        } else if (index(p, src_name "/") == 1) {
          p = substr(p, length(src_name) + 2)
        }
      }
      # Se não for SAR (prefix != ""), garante o prefixo da partição (ex.: product/...)
      if (prefix != "") {
        if (p == "") return prefix
        if (p == prefix || index(p, prefix "/") == 1) return p
        return prefix "/" p
      }
      # Para SAR (prefix == ""), raiz é "/" e subcaminhos ficam sem barra inicial
      if (p == "") return "/"
      return p
    }
    FILENAME == ARGV[1] {
      if ($0 ~ /^[[:space:]]*$/ || $0 ~ /^[[:space:]]*#/) next
      if (NF < 4) next
      path = norm_entry($1)
      rest = $0
      sub(/^[^[:space:]]+[[:space:]]+/, "", rest)
      if (!(path in seen)) {
        seen[path] = 1
        print path " " rest
      }
      next
    }
    FILENAME == ARGV[2] {
      if ($0 ~ /^[[:space:]]*$/ || $0 ~ /^[[:space:]]*#/) next
      path = $1
      if (!(path in seen)) {
        seen[path] = 1
        print $0
      }
    }
  ' "$ORIGINAL" "$GENERATED" > "$OUT_FILE" || die "falha ao mesclar fs_config original"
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
        need debugfs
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

  if [ "$FS" = "erofs" ]; then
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
    if [ -d "$OUT/$NAME" ] && [ "$NAME" != "$MOUNT_POINT" ]; then
      WRAPPED_ROOT="$OUT/$NAME"
    elif [ -d "$OUT/$MOUNT_POINT" ]; then
      WRAPPED_ROOT="$OUT/$MOUNT_POINT"
    fi
    if [ -n "$WRAPPED_ROOT" ]; then
      OTHER_ENTRY="$(find "$OUT" -mindepth 1 -maxdepth 1 ! -path "$WRAPPED_ROOT" -print -quit)"
      if [ -z "$OTHER_ENTRY" ]; then
        STAGED_ROOT="${OUT%/}.romtool-root.$$"
        [ -e "$STAGED_ROOT" ] || [ -L "$STAGED_ROOT" ] &&
          die "caminho temporário de normalização já existe: $STAGED_ROOT"
        mv "$WRAPPED_ROOT" "$STAGED_ROOT" || die "falha ao preparar raiz EROFS"
        cp -a "$STAGED_ROOT"/. "$OUT"/ || die "falha ao normalizar raiz extraída"
        rm -rf "$STAGED_ROOT" || die "falha ao remover raiz temporária"
      else
        info "mantendo diretório $WRAPPED_ROOT: extração já contém raiz completa (SAR)"
      fi
    fi
  fi
  info "extraído em: $OUT"
}

# ---------- PACK -----------------------------------------------------------
do_pack() {
  SRC="$1"; FST="$2"; OUTIMG="$3"; shift 3
  [ -d "$SRC" ] || die "pasta não encontrada: $SRC"
  FORMAT=raw; MODE=ro; SIZE=""; SHRINK=0; COMP=lz4hc; LEVEL=8
  FSCONF=""; CTX=""; UUID=""; TS=1230768000; SRC_NAME=""
  PART="$(basename "$OUTIMG")"; PART="${PART%.img}"
  while [ $# -gt 0 ]; do
    case "$1" in
      --raw) FORMAT=raw;; --sparse) FORMAT=sparse;;
      --rw) MODE=rw;; --ro) MODE=ro;;
      --size) SIZE="$2"; shift;; --shrink) SHRINK=1;;
      --comp) COMP="$2"; shift;; --level) LEVEL="$2"; shift;;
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
    case "$UUID_HEX" in *[!0-9a-fA-F]*) die "UUID EROFS inválido: $UUID" ;; esac
  fi

  # Normaliza mountpoint e detecta System-as-Root (SAR) automaticamente
  CLEAN_PART="$(printf '%s' "$PART" | sed 's|^/*||;s|/*$||')"
  if [ "$PART" = "/" ] || [ -z "$CLEAN_PART" ] ||
     { [ "$CLEAN_PART" = "system" ] && is_sar_tree "$SRC"; }; then
    MOUNT_ARG="/"
    FS_PREFIX=""
    VOL_LABEL="/"
    F2FS_LABEL="system"
    info "System-as-Root (SAR) detectado -> mountpoint=/"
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
    info "mesclando fs_config original (origem=$SRC_NAME, prefixo=${FS_PREFIX:-/})"
    complete_fsconfig "$ORIGINAL_FSCONF" "$SRC" "$FS_PREFIX" "$SRC_NAME" "$FSCONF"
  else
    FSCONF="$TMP/fs_config"
    info "gerando fs_config (prefixo=${FS_PREFIX:-/})"
    gen_fsconfig "$SRC" "$FS_PREFIX" "$FSCONF" || die "falha ao gerar fs_config"
  fi

  USED=$(du -sb "$SRC" | awk '{print $1}')
  RAWOUT="$TMP/out.img"

  case "$FST" in
    erofs)
      need mkfs.erofs
      case "$COMP" in lz4hc|lz4|lzma) ;; *) die "compressor EROFS inválido: $COMP";; esac
      case "$LEVEL" in ''|*[!0-9]*) die "nível EROFS inválido: $LEVEL";; esac
      [ "$LEVEL" -le 9 ] || die "nível EROFS fora do intervalo 0..9: $LEVEL"
      EXTRA=""
      [ -f "$CTX" ] && EXTRA="$EXTRA --file-contexts=$CTX"
      if [ -n "$UUID" ]; then
        mkfs.erofs -z"$COMP,$LEVEL" -T "$TS" -U "$UUID" --mount-point="$MOUNT_ARG" \
          --fs-config-file="$FSCONF" $EXTRA "$RAWOUT" "$SRC" || die "mkfs.erofs falhou"
      else
        mkfs.erofs -z"$COMP,$LEVEL" -T "$TS" --mount-point="$MOUNT_ARG" \
          --fs-config-file="$FSCONF" $EXTRA "$RAWOUT" "$SRC" || die "mkfs.erofs falhou"
      fi ;;

    ext4)
      need mke2fs e2fsdroid e2fsck
      if [ -z "$SIZE" ]; then
        SIZE=$(( USED + USED/12 + 16*1024*1024 ))
      fi
      BLOCKS=$(( (SIZE + 4095) / 4096 ))
      INODES=$(( $(find "$SRC" | wc -l) + 512 ))
      MKE2FS_FEATURES=""
      [ "$MODE" = ro ] && MKE2FS_FEATURES="-O ^has_journal"
      mke2fs -t ext4 -b 4096 -m 0 -N "$INODES" $MKE2FS_FEATURES -L "$VOL_LABEL" -M "$MOUNT_ARG" \
        "$RAWOUT" "$BLOCKS" >/dev/null 2>&1 || die "mke2fs falhou"
      CT=""; [ -f "$CTX" ] && CT="-S $CTX"
      e2fsdroid -e -T "$TS" -C "$FSCONF" $CT -f "$SRC" -a "$MOUNT_ARG" "$RAWOUT" \
        || die "e2fsdroid falhou"
      e2fsck -fy "$RAWOUT" >/dev/null 2>&1
      FSCK_STATUS=$?
      [ "$FSCK_STATUS" -le 3 ] || die "e2fsck falhou com código $FSCK_STATUS"
      if [ "$SHRINK" = 1 ]; then need resize2fs; resize2fs -M "$RAWOUT" >/dev/null 2>&1; fi ;;

    f2fs)
      need mkfs.f2fs sload_f2fs
      [ -n "$SIZE" ] || SIZE=$(( USED + USED/4 + 96*1024*1024 ))
      SIZE=$(( (SIZE + 4095) / 4096 * 4096 ))
      : > "$RAWOUT"; dd if=/dev/zero of="$RAWOUT" bs=1 count=0 seek="$SIZE" 2>/dev/null
      mkfs.f2fs -f -l "$F2FS_LABEL" -O extra_attr,inode_checksum,sb_checksum,project_quota \
        "$RAWOUT" >/dev/null 2>&1 || die "mkfs.f2fs falhou"
      CT=""; [ -f "$CTX" ] && CT="-s $CTX"
      sload_f2fs -f "$SRC" -C "$FSCONF" $CT -T "$TS" -t "$MOUNT_ARG" "$RAWOUT" \
        || die "sload_f2fs falhou" ;;

    *) die "tipo inválido: $FST (use erofs, ext4 ou f2fs)";;
  esac

  if [ "$FORMAT" = sparse ]; then
    need img2simg; img2simg "$RAWOUT" "$OUTIMG" || die "img2simg falhou"
  else mv "$RAWOUT" "$OUTIMG"; fi
  info "gerado: $OUTIMG ($(du -h "$OUTIMG" | awk '{print $1}'))"
}

# ---------- VBMETA ---------------------------------------------------------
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
  vbmeta) [ $# -ge 2 ] || die "uso: vbmeta <verity|verification|both> <img>..."; do_vbmeta "$@";;
  detect) R="$(to_raw "$1")"; detect_fs "$R";;
  *) sed -n '2,25p' "$0"; exit 1;;
esac
