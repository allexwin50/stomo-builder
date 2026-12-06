#!/system/bin/sh
set -e

if [ "$#" -ne 3 ]; then
    echo "[ERRO] Uso: 04-export_decompiled.sh <extraído> <temporário> <destino>" >&2
    exit 2
fi

SOURCE_ROOT="$1"
STAGING_DIR="$2"
OUTPUT_DIR="$3"
PARTITIONS="product system system_ext vendor"

for partition in $PARTITIONS; do
    if [ ! -d "$SOURCE_ROOT/$partition" ]; then
        echo "[ERRO] Partição extraída ausente: $partition" >&2
        exit 1
    fi
done

copy_tree() {
    source="$1"
    destination="$2"
    mkdir -p "$destination"
    find "$source" -type d | while IFS= read -r path; do
        relative=${path#"$source"/}
        [ "$path" = "$source" ] || mkdir -p "$destination/$relative"
    done
    find "$source" -type f | while IFS= read -r file; do
        relative=${file#"$source"/}
        parent=${relative%/*}
        [ "$parent" = "$relative" ] && parent=
        mkdir -p "$destination/$parent"
        cp "$file" "$destination/$relative"
    done

    unsupported=$(find "$source" ! -type d ! -type f | wc -l)
    if [ "$unsupported" -gt 0 ]; then
        echo "[AVISO] $unsupported links/arquivos especiais ignorados em $source."
    fi
}

mkdir -p "$(dirname "$STAGING_DIR")"
rm -rf "$STAGING_DIR"
for partition in $PARTITIONS; do
    copy_tree "$SOURCE_ROOT/$partition" "$STAGING_DIR/$partition"
done

rm -rf "$OUTPUT_DIR"
mv "$STAGING_DIR" "$OUTPUT_DIR"
echo "[OK] Partições extraídas disponíveis em $OUTPUT_DIR"
