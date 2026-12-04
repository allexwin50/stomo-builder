#!/system/bin/sh

TARGET_DIR="${STOMO_WORK_DIR:-$1}"
if [ -z "$TARGET_DIR" ] || [ ! -d "$TARGET_DIR" ]; then
    echo "[ERRO] Diretorio de trabalho invalido: '$TARGET_DIR'"
    exit 1
fi

echo "Padronizacao de Wallpapers"

find "$TARGET_DIR" -type d -path "*/product/wallpaper/image" | while read -r target_wp_dir; do
    root_dir="${target_wp_dir%/product/wallpaper/image}"
    base_wp_dir="$root_dir/product/media/wallpapers"

    [ ! -d "$base_wp_dir" ] && continue

    source_wallpaper=$(find "$base_wp_dir" -maxdepth 1 -type f | head -n 1)
    [ -z "$source_wallpaper" ] && continue

    folder_date=$(stat -c %y "$target_wp_dir" 2>/dev/null)

    find "$target_wp_dir" -type f | while read -r target_wp; do
        wp_name=$(basename "$target_wp")
        temp_file="${target_wp}.tmp"
        cp -f "$source_wallpaper" "$temp_file"
        touch -r "$target_wp" "$temp_file" 2>/dev/null
        mv -f "$temp_file" "$target_wp"
        echo " -> [CLONADO] $wp_name"
    done

    [ -n "$folder_date" ] && touch -d "$folder_date" "$target_wp_dir" 2>/dev/null
done

echo "Padronizacao de wallpapers concluida!"
