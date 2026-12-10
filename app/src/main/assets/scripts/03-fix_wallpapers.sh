#!/system/bin/sh

stomo_msg() {
    case "${STOMO_LANG:-pt}" in
        pt*) printf '%s\n' "$1" ;;
        es*) printf '%s\n' "$3" ;;
        *)   printf '%s\n' "$2" ;;
    esac
}

TARGET_DIR="${STOMO_WORK_DIR:-$1}"
if [ -z "$TARGET_DIR" ] || [ ! -d "$TARGET_DIR" ]; then
    stomo_msg "[ERRO] Diretorio de trabalho invalido: '$TARGET_DIR'" "[ERROR] Invalid work directory: '$TARGET_DIR'" "[ERROR] Directorio de trabajo invalido: '$TARGET_DIR'"
    exit 1
fi

stomo_msg "Padronizacao de Wallpapers" "Standardizing Wallpapers" "Estandarizacion de Wallpapers"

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
        stomo_msg " -> [CLONADO] $wp_name" " -> [CLONED] $wp_name" " -> [CLONADO] $wp_name"
    done

    [ -n "$folder_date" ] && touch -d "$folder_date" "$target_wp_dir" 2>/dev/null
done

stomo_msg "Padronizacao de wallpapers concluida!" "Wallpaper standardization complete!" "Estandarizacion de wallpapers completada!"
