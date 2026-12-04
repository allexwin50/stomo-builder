#!/system/bin/sh

TARGET_DIR="${STOMO_WORK_DIR:-$1}"
if [ -z "$TARGET_DIR" ] || [ ! -d "$TARGET_DIR" ]; then
    echo "[ERRO] Diretorio de trabalho invalido: '$TARGET_DIR'"
    exit 1
fi

OPT_BUILD_PROP="${OPT_BUILD_PROP:-1}"
OPT_SYSCONFIG="${OPT_SYSCONFIG:-1}"
OPT_XML_GAMES="${OPT_XML_GAMES:-1}"
OPT_REMOVE_OEMCRYPTO="${OPT_REMOVE_OEMCRYPTO:-1}"

if [ "$OPT_BUILD_PROP" = "1" ]; then
    echo "ETAPA 1: Injecao no build.prop"
    find "$TARGET_DIR" -type f -name "build.prop" | while read -r target_file; do
        chmod 644 "$target_file" 2>/dev/null
        sed -i '/# === Tweaks de UI e transições ===/,/# === Tweaks de UI e transições ===/d' "$target_file"
        [ -n "$(tail -c 1 "$target_file")" ] && echo "" >> "$target_file"

        cat << 'EOF' >> "$target_file"
# === Tweaks de UI e transições ===
ro.boot.vendor.overlay.theme=com.android.internal.systemui.navbar.gestural
ro.config.alarm_alert=Fresh_start.ogg
ro.config.notification_sound=Tining.ogg
ro.config.ringtone=Your_new_adventure.ogg
ro.config.ringtone_2=Your_new_adventure.ogg
ro.control_privapp_permissions=disable
ro.product.locale=pt-BR
ro.setupwizard.mode=OPTIONAL
ro.com.google.ime.number_row=true
ro.com.google.ime.emoji_key=true
ro.com.google.ime.vibration=true
setupwizard.feature.baseline_setupwizard_enabled=true
setupwizard.feature.day_night_mode_enabled=true
setupwizard.feature.default_locale_enhancement_enabled=true
setupwizard.feature.device_info_icon_enabled=true
setupwizard.feature.enable_gil=
setupwizard.feature.enable_gil_logging=true
setupwizard.feature.enable_minors_setup_flow=true
setupwizard.feature.enable_parental_notice_activity=true
setupwizard.feature.enable_parental_setup=true
setupwizard.feature.enhanced_setup_design_metrics=true
setupwizard.feature.is_suw_onboarding_contract_enabled=true
setupwizard.feature.joined_up_loading=true
setupwizard.feature.locale_agnostic_enabled=true
setupwizard.feature.enable_quick_start_flow=true
setupwizard.feature.enable_restore_anytime=true
setupwizard.feature.enable_wifi_tracker=true
setupwizard.feature.lifecycle_refactoring=true
setupwizard.feature.notification_refactoring=true
setupwizard.feature.portal_notification=true
setupwizard.feature.provisioning_profile_mode=true
ro.surface_flinger.supports_background_blur=1
ro.sf.blurs_are_expensive=1
ro.oem_unlock_supported=0
persist.sys.usb.config=mtp,adb
# === Tweaks de UI e transições ===
EOF
        echo " -> [INJETADO] ${target_file#$TARGET_DIR/}"
    done
fi

if [ "$OPT_SYSCONFIG" = "1" ]; then
    echo "ETAPA 2: Limpeza sysconfig"
    find "$TARGET_DIR" -type f -path "*/sysconfig/*" -name "*.xml" | while read -r target_file; do
        grep -q "com.google.android.gms" "$target_file" || continue
        sed -i -e 's///g'                -e '/allow-in-power-save.*com\.google\.android\.gms/d'                -e '/allow-in-data-usage-save.*com\.google\.android\.gms/d' "$target_file" 2>/dev/null
        echo " -> [LIMPO] $(basename "$target_file")"
    done
fi

if [ "$OPT_XML_GAMES" = "1" ]; then
    echo "ETAPA 3: Otimizacao XML"
    find "$TARGET_DIR" -type f -path "*/product/etc/*.xml" 2>/dev/null | while read -r target_file; do
        filename=$(basename "$target_file")
        case "$filename" in
            game_opt_config-common*)
                printf '<?xml version="1.0" encoding="utf-8"?>
<game-optimization version="1">
</game-optimization>
' > "$target_file"
                echo " -> [LIMPO] $filename" ;;
            game_opt_config-*)
                printf '<?xml version="1.0" encoding="utf-8"?>
<game-optimization version="1">
    <devconfig>
        <wifi-llm>true</wifi-llm>
    </devconfig>
</game-optimization>
' > "$target_file"
                echo " -> [LIMPO] $filename" ;;
            app_opt_config-*)
                printf '<?xml version="1.0" encoding="utf-8"?>
<app-optimization version="1">
</app-optimization>
' > "$target_file"
                echo " -> [LIMPO] $filename" ;;
            boost_opt_config-*)
                printf '<?xml version="1.0" encoding="utf-8"?>
<BoostConfigs version="1">
</BoostConfigs>
' > "$target_file"
                echo " -> [LIMPO] $filename" ;;
        esac
    done
fi

if [ "$OPT_REMOVE_OEMCRYPTO" = "1" ]; then
    echo "ETAPA 4: Remocao do liboemcrypto.so"
    find "$TARGET_DIR" -type f -name "liboemcrypto.so" | while read -r target_file; do
        if echo "$target_file" | grep -qE "/vendor/lib/|/vendor/lib64/"; then
            rm -f "$target_file"
            echo " -> [REMOVIDO] ${target_file#$TARGET_DIR/}"
        fi
    done
fi
