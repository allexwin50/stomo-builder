#!/system/bin/sh

BASE_DIR="${STOMO_WORK_DIR:-$1}"
if [ -z "$BASE_DIR" ] || [ ! -d "$BASE_DIR" ]; then
    echo "[ERRO] Diretorio de trabalho invalido: '$BASE_DIR'"
    exit 1
fi

HEAP_SERVICES="${HEAP_SERVICES:--Xmx512m}"
HEAP_FRAMEWORK="${HEAP_FRAMEWORK:--Xmx768m}"

PATCH_CAPTURA_TELA="${PATCH_CAPTURA_TELA:-1}"
PATCH_GAMES_SPOOF="${PATCH_GAMES_SPOOF:-1}"
PATCH_DOWNGRADE="${PATCH_DOWNGRADE:-1}"
PATCH_ASSINATURA="${PATCH_ASSINATURA:-1}"
PATCH_ASSINATURA_FRAMEWORK="${PATCH_ASSINATURA_FRAMEWORK:-0}"
PATCH_CONFIANCA_RUNTIME="${PATCH_CONFIANCA_RUNTIME:-1}"
BYPASS_PACKAGES="${BYPASS_PACKAGES:-}"
PATCH_REINSTALL_SIG_AUTO="${PATCH_REINSTALL_SIG_AUTO:-1}"
LIMPAR_CACHE_COMPILADA="${LIMPAR_CACHE_COMPILADA:-0}"
LIMPAR_CACHE_FRAMEWORK="${LIMPAR_CACHE_FRAMEWORK:-0}"
EXCLUDE_CAPTURA="${EXCLUDE_CAPTURA:-motorola/wrap/}"

case "$0" in
    */*) DIR="${0%/*}" ;;
    *)   DIR="." ;;
esac
DIR=$(cd "$DIR" 2>/dev/null && pwd)

APKTOOL="${STOMO_APKTOOL_JAR:-$DIR/apktool.jar}"
WORK="$BASE_DIR/TMP_PATCH"
BACKUP_DIR="$BASE_DIR/.BACKUP_ORIGINAL"
JAR_LIST="$BASE_DIR/.lista_jars.tmp"
STAGED_JAR=""
CLS_LIST="$WORK/.lista_classes.tmp"
IDX_ALL="$WORK/.indice_smali_todos.tmp"

limpar() {
    rm -rf "$WORK" 2>/dev/null
    [ -z "$JAR_LIST" ] || rm -f "$JAR_LIST"
    [ -z "$STAGED_JAR" ] || rm -f "$STAGED_JAR"
}
trap limpar EXIT
trap 'exit 1' INT TERM

if [ ! -f "$APKTOOL" ]; then
    echo "[ERRO] apktool.jar nao encontrado em $APKTOOL!"
    exit 1
fi

if [ -n "$STOMO_ZIP_BIN" ] && [ -x "$STOMO_ZIP_BIN" ]; then
    ZIP_CMD="$STOMO_ZIP_BIN"
elif [ -x "$DIR/zip" ]; then
    ZIP_CMD="$DIR/zip"
elif command -v zip >/dev/null 2>&1; then
    ZIP_CMD=$(command -v zip)
else
    echo "[ERRO] Binario 'zip' nao encontrado."
    exit 1
fi

run_apktool() {
    (
        unset LD_LIBRARY_PATH
        if [ -n "$STOMO_DALVIKVM" ] && [ -x "$STOMO_DALVIKVM" ]; then
            DALVIKVM="$STOMO_DALVIKVM"
        elif command -v dalvikvm >/dev/null 2>&1; then
            DALVIKVM=$(command -v dalvikvm)
        else
            DALVIKVM=""
            for candidate in \
                /system/bin/dalvikvm \
                /apex/com.android.art/bin/dalvikvm \
                /apex/com.android.runtime/bin/dalvikvm \
                /apex/*/bin/dalvikvm; do
                if [ -x "$candidate" ]; then
                    DALVIKVM="$candidate"
                    break
                fi
            done
        fi
        if [ -z "$DALVIKVM" ]; then
            echo "[ERRO] dalvikvm nao encontrado; procure o Android Runtime em /system/bin ou /apex/*/bin." >&2
            return 127
        fi
        "$DALVIKVM" $_heap -cp "$APKTOOL" brut.apktool.Main "$@"
    )
}

AWK_PROG='
function trim(s) {
    sub(/^[ 	]+/, "", s)
    sub(/[ 	]+$/, "", s)
    return s
}
BEGIN {
    if (val == "true") {
        ns = 3; st[1] = ".locals 1"; st[2] = "const/4 v0, 0x1"; st[3] = "return v0"
    } else if (val == "false") {
        ns = 3; st[1] = ".locals 1"; st[2] = "const/4 v0, 0x0"; st[3] = "return v0"
    } else if (val == "list") {
        ns = 4
        st[1] = ".locals 1"
        st[2] = "new-instance v0, Ljava/util/ArrayList;"
        st[3] = "invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V"
        st[4] = "return-object v0"
    } else {
        ns = 2; st[1] = ".locals 0"; st[2] = "return-void"
    }
    inm = 0; n_patched = 0; n_already = 0; n_mismatch = 0
}
inm == 0 && $1 == ".method" {
    sig = $NF
    p = index(sig, "(")
    q = index(sig, ")")
    nm = substr(sig, 1, p - 1)
    rt = substr(sig, q + 1)
    skip = 0
    for (i = 2; i < NF; i++) if ($i == "abstract" || $i == "native") skip = 1
    if (p > 0 && nm == mname && skip == 0) {
        if (rt != mret) { n_mismatch++; print; next }
        inm = 1; hdr = $0; nb = 0
        next
    }
    print
    next
}
inm == 1 {
    if ($1 == ".end" && $2 == "method") {
        k = 0; same = 1
        for (i = 1; i <= nb; i++) {
            t = trim(body[i])
            if (t == "") continue
            k++
            if (k > ns || t != st[k]) { same = 0; break }
        }
        if (k != ns) same = 0
        if (same == 1) {
            print hdr
            for (i = 1; i <= nb; i++) print body[i]
            print $0
            n_already++
        } else {
            print hdr
            for (i = 1; i <= ns; i++) print "    " st[i]
            print ".end method"
            n_patched++
        }
        inm = 0
        next
    }
    body[++nb] = $0
    next
}
{ print }
END {
    if (n_patched > 0) exit 10
    if (n_already > 0) exit 11
    if (n_mismatch > 0) exit 12
    exit 0
}
'

AWK_HOOK='
BEGIN { inm = 0; done = 0; bad = 0 }
$1 == ".method" {
    if (index($0, " newApplication(Ljava/lang/ClassLoader;Ljava/lang/String;Landroid/content/Context;)Landroid/app/Application;") > 0) inm = 1
    else inm = 0
}
{
    print
    if (inm == 1 && done == 0 && index($0, "invoke-virtual") > 0 && index($0, "Landroid/app/Application;->attach(Landroid/content/Context;)V") > 0) {
        a = index($0, "{"); b = index($0, "}")
        n = split(substr($0, a + 1, b - a - 1), r, ",")
        ctx = r[2]
        gsub(/[ 	]/, "", ctx)
        if (n == 2 && ctx ~ /^[vp]([0-9]|1[0-5])$/) {
            print ""
            print "    invoke-static {" ctx "}, Lcom/android/internal/util/GamesPropsUtils;->setProps(Landroid/content/Context;)V"
            done = 1
        } else {
            bad = 1
        }
    }
}
$1 == ".end" && $2 == "method" { inm = 0 }
END {
    if (done == 1) exit 10
    if (bad == 1) exit 12
    exit 0
}
'

AWK_INJECT_DIRECT='
BEGIN {
    n = split(regs, R, " ")
    in_target = 0; nb = 0; done = 0; already = 0; has_marker = 0
}
$1 == ".method" && index($0, msig) > 0 {
    in_target = 1; hdr = $0; nb = 0; has_marker = 0
    next
}
in_target == 1 && $1 == ".end" && $2 == "method" {
    print hdr
    if (has_marker == 1) {
        for (i = 1; i <= nb; i++) print body[i]
        already = 1
    } else {
        split(body[1], lw, " ")
        oldlocals = lw[2] + 0
        tmp = "v" oldlocals
        print "    .locals " (oldlocals + 1)
        for (k = 1; k <= n; k++) {
            print "    invoke-static {" R[k] "}, Lcom/android/server/pm/StomoBypassList;->contains(Ljava/lang/String;)Z"
            print "    move-result " tmp
            print "    if-nez " tmp ", :stomo_bypass_match_" k
        }
        print "    goto :stomo_bypass_continue"
        for (k = 1; k <= n; k++) print "    :stomo_bypass_match_" k
        print "    const/4 " tmp ", " retlit
        print "    return " tmp
        print "    :stomo_bypass_continue"
        for (i = 2; i <= nb; i++) print body[i]
        done = 1
    }
    print $0
    in_target = 0
    next
}
in_target == 1 {
    nb++
    body[nb] = $0
    if (index($0, "StomoBypassList;->contains(") > 0) has_marker = 1
    next
}
{ print }
END {
    if (done == 1) exit 10
    if (already == 1) exit 11
    exit 0
}
'

AWK_INJECT_UID='
BEGIN { in_target=0; nb=0; done=0; already=0; has_marker=0 }
$1 == ".method" && index($0, msig) > 0 {
    in_target = 1; hdr = $0; nb = 0; has_marker = 0
    next
}
in_target == 1 && $1 == ".end" && $2 == "method" {
    print hdr
    if (has_marker == 1) {
        for (i = 1; i <= nb; i++) print body[i]
        already = 1
    } else {
        split(body[1], lw, " ")
        oldlocals = lw[2] + 0
        a = "v" oldlocals; b = "v" (oldlocals + 1)
        print "    .locals " (oldlocals + 2)
        print "    invoke-virtual {p0, p1}, L" selfclass ";->getNameForUid(I)Ljava/lang/String;"
        print "    move-result-object " a
        print "    invoke-static {" a "}, Lcom/android/server/pm/StomoBypassList;->contains(Ljava/lang/String;)Z"
        print "    move-result " b
        print "    if-nez " b ", :stomo_uid_bypass_match"
        print "    invoke-virtual {p0, p2}, L" selfclass ";->getNameForUid(I)Ljava/lang/String;"
        print "    move-result-object " a
        print "    invoke-static {" a "}, Lcom/android/server/pm/StomoBypassList;->contains(Ljava/lang/String;)Z"
        print "    move-result " b
        print "    if-eqz " b ", :stomo_uid_bypass_continue"
        print "    :stomo_uid_bypass_match"
        print "    const/4 " b ", " retlit
        print "    return " b
        print "    :stomo_uid_bypass_continue"
        for (i = 2; i <= nb; i++) print body[i]
        done = 1
    }
    print $0
    in_target = 0
    next
}
in_target == 1 { nb++; body[nb] = $0; if (index($0,"StomoBypassList;->contains(")>0) has_marker=1; next }
{ print }
END { if (done==1) exit 10; if (already==1) exit 11; exit 0 }
'

AWK_INJECT_PREPARE_SIG='
BEGIN { nb = 0; in_m = 0; done = 0; already = 0 }
$1 == ".method" {
    in_m = 1; hdr = $0; nb = 0
    next
}
in_m == 1 && $1 == ".end" && $2 == "method" {
    has_err = 0
    for (i = 1; i <= nb; i++) {
        if (index(body[i], errstr) > 0) { has_err = 1; break }
    }
    if (has_err == 0) {
        print hdr
        for (i = 1; i <= nb; i++) print body[i]
        print $0
        in_m = 0
        next
    }
    msg_idx = 0
    for (i = 1; i <= nb; i++) {
        if (index(body[i], errstr) > 0) { msg_idx = i; break }
    }
    label_idx = 0
    for (i = msg_idx; i >= 1; i--) {
        t = body[i]; gsub(/^[ 	]+/, "", t); gsub(/[ 	]+$/, "", t)
        if (t ~ /^:[A-Za-z0-9_]+$/) { label_idx = i; break }
    }
    psreg = ""
    if (label_idx > 0) {
        for (i = label_idx - 1; i >= 1; i--) {
            t = body[i]; gsub(/^[ 	]+/, "", t); gsub(/[ 	]+$/, "", t)
            if (t ~ /^invoke-virtual \{v[0-9]+\}, Lcom\/android\/server\/pm\/PackageSetting;->getSigningDetails\(\)Landroid\/content\/pm\/SigningDetails;$/) {
                tt = t
                sub(/^invoke-virtual \{/, "", tt)
                sub(/\}.*/, "", tt)
                psreg = tt
                break
            }
        }
    }
    has_marker = 0
    if (psreg != "") {
        for (i = 1; i <= nb; i++) {
            t = body[i]; gsub(/^[ 	]+/, "", t); gsub(/[ 	]+$/, "", t)
            if (t == "invoke-virtual {" psreg "}, Lcom/android/server/pm/PackageSetting;->hasSharedUser()Z") { has_marker = 1; break }
        }
    }
    print hdr
    if (has_marker == 1) {
        for (i = 1; i <= nb; i++) print body[i]
        already = 1
        print $0
        in_m = 0
        next
    }
    succ_label = ""
    if (label_idx > 0) {
        for (i = label_idx - 1; i >= 1; i--) {
            t = body[i]; gsub(/^[ 	]+/, "", t)
            if (t ~ /^if-nez v[0-9]+, :[A-Za-z0-9_]+$/) {
                split(t, parts, ":")
                succ_label = ":" parts[2]
                break
            }
        }
    }
    if (psreg != "" && label_idx > 0 && succ_label != "") {
        split(body[1], lw, " ")
        oldlocals = lw[2] + 0
        tmp = "v" oldlocals
        print "    .locals " (oldlocals + 1)
        for (i = 2; i <= nb; i++) {
            print body[i]
            if (i == label_idx) {
                print "    invoke-virtual {" psreg "}, Lcom/android/server/pm/PackageSetting;->isSystem()Z"
                print "    move-result " tmp
                print "    if-nez " tmp ", :stomo_prep_sig_skip"
                print "    invoke-virtual {" psreg "}, Lcom/android/server/pm/PackageSetting;->hasSharedUser()Z"
                print "    move-result " tmp
                print "    if-nez " tmp ", :stomo_prep_sig_skip"
                print "    goto " succ_label
                print "    :stomo_prep_sig_skip"
            }
        }
        done = 1
    } else {
        for (i = 1; i <= nb; i++) print body[i]
    }
    print $0
    in_m = 0
    next
}
in_m == 1 { nb++; body[nb] = $0; next }
{ print }
END { if (done==1) exit 10; if (already==1) exit 11; exit 0 }
'

hash() { set -- $(md5sum "$1" 2>/dev/null); echo "$1"; }
dir_de() { _rel="${1#$WORK/jar/}"; echo "${_rel%%/*}"; }
marcar_dir() { [ "$patch_type" = "framework" ] && touch "$WORK/jar/$1/patched" 2>/dev/null; return 0; }

_patch_one_file() {
    _f="$1"; _method="$2"; _ret="$3"; _val="$4"
    grep -q "^\.method.* $_method(" "$_f" 2>/dev/null || return 1
    awk -v mname="$_method" -v mret="$_ret" -v val="$_val" "$AWK_PROG" "$_f" > "$_f.tmp"
    _rc=$?
    case "$_rc" in
        10) mv -f "$_f.tmp" "$_f"; marcar_dir "$(dir_de "$_f")"; J_PATCHED=$((J_PATCHED + 1))
            echo "   [OK] ${_f##*/} :: $_method() -> $_val"; return 0 ;;
        11) rm -f "$_f.tmp"; J_ALREADY=$((J_ALREADY + 1))
            echo "   [==] ${_f##*/} :: $_method() ja aplicado"; return 0 ;;
        *)  rm -f "$_f.tmp"; return 1 ;;
    esac
}

apply_patch() {
    _method="$1"; _ret="$2"; _val="$3"
    grep "	$_method$" "$IDX_ALL" 2>/dev/null | cut -f1 | grep -E '/com/android/server/pm/[^/]+\.smali$' > "$CLS_LIST"
    while read -r _f; do
        [ -n "$_f" ] && _patch_one_file "$_f" "$_method" "$_ret" "$_val"
    done < "$CLS_LIST"
}

apply_patch_any() {
    _method="$1"; _ret="$2"; _val="$3"
    grep "	$_method$" "$IDX_ALL" 2>/dev/null | cut -f1 > "$CLS_LIST"
    while read -r _f; do
        [ -n "$_f" ] || continue
        skip=0
        for _ex in $EXCLUDE_CAPTURA; do
            case "$_f" in *"$_ex"*) skip=1 ;; esac
        done
        [ "$skip" = "1" ] && continue
        _patch_one_file "$_f" "$_method" "$_ret" "$_val"
    done < "$CLS_LIST"
}

gera_bypass_helper() {
    echo ".class public Lcom/android/server/pm/StomoBypassList;"
    echo ".super Ljava/lang/Object;"
    echo ".method public constructor <init>()V"
    echo "    .locals 0"
    echo "    invoke-direct {p0}, Ljava/lang/Object;-><init>()V"
    echo "    return-void"
    echo ".end method"
    echo ".method public static contains(Ljava/lang/String;)Z"
    echo "    .locals 1"
    echo "    if-nez p0, :stomo_bl_notnull"
    echo "    const/4 v0, 0x0"
    echo "    return v0"
    echo "    :stomo_bl_notnull"
    _n=0
    for _pkg in $BYPASS_PACKAGES; do
        _n=$((_n + 1))
        echo "    const-string v0, "$_pkg""
        echo "    invoke-virtual {v0, p0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z"
        echo "    move-result v0"
        echo "    if-eqz v0, :stomo_bl_next_$_n"
        echo "    const/4 v0, 0x1"
        echo "    return v0"
        echo "    :stomo_bl_next_$_n"
    done
    echo "    const/4 v0, 0x0"
    echo "    return v0"
    echo ".end method"
}

monta_bypass_helper() {
    _anchor=$(grep "	/com/android/server/pm/PackageManagerServiceUtils\.smali$" "$IDX_ALL" 2>/dev/null | head -n1 | cut -f1)
    [ -z "$_anchor" ] && _anchor=$(grep "	/com/android/server/pm/ComputerEngine\.smali$" "$IDX_ALL" 2>/dev/null | head -n1 | cut -f1)
    [ -z "$_anchor" ] && return 2
    _helper="$(dirname "$_anchor")/StomoBypassList.smali"
    gera_bypass_helper > "$_helper"
    marcar_dir "$(dir_de "$_helper")"
    return 0
}

_inject_direct() {
    _f="$1"; _msig="$2"; _regs="$3"; _retlit="$4"; _label="$5"
    grep -q "$_msig" "$_f" 2>/dev/null || return 1
    awk -v msig="$_msig" -v regs="$_regs" -v retlit="$_retlit" -v label="$_label" "$AWK_INJECT_DIRECT" "$_f" > "$_f.tmp"
    if [ "$?" = "10" ]; then
        mv -f "$_f.tmp" "$_f"; marcar_dir "$(dir_de "$_f")"; J_PATCHED=$((J_PATCHED + 1))
        echo "   [OK] ${_f##*/} :: $_label()"
    else
        rm -f "$_f.tmp"
    fi
}

_inject_uid() {
    _f="$1"; _msig="$2"; _selfclass="$3"; _retlit="$4"; _label="$5"
    grep -q "$_msig" "$_f" 2>/dev/null || return 1
    awk -v msig="$_msig" -v selfclass="$_selfclass" -v retlit="$_retlit" -v label="$_label" "$AWK_INJECT_UID" "$_f" > "$_f.tmp"
    if [ "$?" = "10" ]; then
        mv -f "$_f.tmp" "$_f"; marcar_dir "$(dir_de "$_f")"; J_PATCHED=$((J_PATCHED + 1))
        echo "   [OK] ${_f##*/} :: $_label()"
    else
        rm -f "$_f.tmp"
    fi
}

_inject_prepare_sig() {
    _f="$1"
    grep -qF "New package has a different signature" "$_f" 2>/dev/null || return 1
    awk -v errstr="New package has a different signature" "$AWK_INJECT_PREPARE_SIG" "$_f" > "$_f.tmp"
    if [ "$?" = "10" ]; then
        mv -f "$_f.tmp" "$_f"; marcar_dir "$(dir_de "$_f")"; J_PATCHED=$((J_PATCHED + 1))
        echo "   [OK] ${_f##*/} :: preparePackage() auto-bypass"
    else
        rm -f "$_f.tmp"
    fi
}

inject_runtime_bypass() {
    _ce=$(grep "	/com/android/server/pm/ComputerEngine\.smali$" "$IDX_ALL" 2>/dev/null | head -n1 | cut -f1)
    _pmu=$(grep "	/com/android/server/pm/PackageManagerServiceUtils\.smali$" "$IDX_ALL" 2>/dev/null | head -n1 | cut -f1)
    _iph=$(grep "	/com/android/server/pm/InstallPackageHelper\.smali$" "$IDX_ALL" 2>/dev/null | head -n1 | cut -f1)
    monta_bypass_helper
    [ -n "$_ce" ] && _inject_direct "$_ce" " checkSignatures(Ljava/lang/String;Ljava/lang/String;I)I" "p1 p2" "0x0" "checkSignatures"
    [ -n "$_ce" ] && _inject_uid "$_ce" " checkUidSignatures(II)I" "com/android/server/pm/ComputerEngine" "0x0" "checkUidSignatures"
    [ -n "$_pmu" ] && _inject_direct "$_pmu" " canJoinSharedUserId(Ljava/lang/String;Landroid/content/pm/SigningDetails;Lcom/android/server/pm/SharedUserSetting;I)Z" "p0" "0x1" "canJoinSharedUserId"
    [ "$PATCH_REINSTALL_SIG_AUTO" = "1" ] && [ -n "$_iph" ] && _inject_prepare_sig "$_iph"
}

gerar_smali_games_spoof() {
    cat > "$WORK/novo_GamesPropsUtils.smali" <<'EOF'
.class public final Lcom/android/internal/util/GamesPropsUtils;
.super Ljava/lang/Object;
.method private constructor <init>()V
    .locals 0
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    return-void
.end method
.method public static setProps(Landroid/content/Context;)V
    .locals 2
    if-eqz p0, :cond_end
    invoke-virtual {p0}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
    move-result-object v0
    if-eqz v0, :cond_end
    :try_start_0
    invoke-static {v0}, Lcom/android/internal/util/GamesPropsConfig;->apply(Ljava/lang/String;)Z
    :try_end_0
    .catch Ljava/lang/Throwable; {:try_start_0 .. :try_end_0} :catch_0
    :cond_end
    :goto_end
    return-void
    :catch_0
    move-exception v1
    goto :goto_end
.end method
EOF

    cat > "$WORK/novo_GamesPropsConfig.smali" <<'EOF'
.class public final Lcom/android/internal/util/GamesPropsConfig;
.super Ljava/lang/Object;
.field private static final CFG:Ljava/lang/String; = "/product/etc/assets/games_spoof.prop"
.field private static final TAG:Ljava/lang/String; = "GamesProps"
.method private constructor <init>()V
    .locals 0
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    return-void
.end method
.method public static apply(Ljava/lang/String;)Z
    .locals 5
    invoke-static {}, Lcom/android/internal/util/GamesPropsConfig;->load()Ljava/util/HashMap;
    move-result-object v0
    if-nez v0, :cond_loaded
    const/4 v0, 0x0
    return v0
    :cond_loaded
    invoke-virtual {p0}, Ljava/lang/String;->toLowerCase()Ljava/lang/String;
    move-result-object p0
    const-string v1, "map."
    invoke-virtual {v1, p0}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;
    move-result-object v1
    invoke-virtual {v0, v1}, Ljava/util/HashMap;->get(Ljava/lang/Object;)Ljava/lang/Object;
    move-result-object v1
    if-nez v1, :cond_hasprof
    const/4 v0, 0x1
    return v0
    :cond_hasprof
    check-cast v1, Ljava/lang/String;
    const-string v2, "profile."
    invoke-virtual {v2, v1}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;
    move-result-object v2
    const-string v3, "."
    invoke-virtual {v2, v3}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;
    move-result-object v1
    const-class v4, Landroid/os/Build;
    const-string v2, "MANUFACTURER"
    const-string v3, "manufacturer"
    invoke-static {v0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    const-string v2, "BRAND"
    const-string v3, "brand"
    invoke-static {v0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    const-string v2, "DEVICE"
    const-string v3, "device"
    invoke-static {v0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    const-string v2, "MODEL"
    const-string v3, "model"
    invoke-static {v0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    const-string v2, "PRODUCT"
    const-string v3, "name"
    invoke-static {v0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    const-string v2, "BOARD"
    const-string v3, "board"
    invoke-static {v0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    const-string v2, "FINGERPRINT"
    const-string v3, "fingerprint"
    invoke-static {v0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    const-string v2, "ID"
    const-string v3, "id"
    invoke-static {v0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    const-string v2, "TYPE"
    const-string v3, "type"
    invoke-static {v0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    const-string v2, "TAGS"
    const-string v3, "tags"
    invoke-static {v0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    const-class v4, Landroid/os/Build$VERSION;
    const-string v2, "SECURITY_PATCH"
    const-string v3, "security_patch"
    invoke-static {v0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    const-string v2, "RELEASE"
    const-string v3, "release"
    invoke-static {v0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    const-string v2, "RELEASE_OR_CODENAME"
    invoke-static {v0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    const-string v2, "INCREMENTAL"
    const-string v3, "incremental"
    invoke-static {v0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    const-string v2, "DEVICE_INITIAL_SDK_INT"
    const-string v3, "device_initial_sdk_int"
    invoke-static {v0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyIntKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    const/4 v0, 0x1
    return v0
.end method
.method private static applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    .locals 2
    invoke-virtual {p1, p4}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;
    move-result-object v0
    invoke-virtual {p0, v0}, Ljava/util/HashMap;->get(Ljava/lang/Object;)Ljava/lang/Object;
    move-result-object v0
    if-eqz v0, :cond_end
    check-cast v0, Ljava/lang/String;
    invoke-virtual {v0}, Ljava/lang/String;->isEmpty()Z
    move-result v1
    if-nez v1, :cond_end
    invoke-static {p2, p3, v0}, Lcom/android/internal/util/GamesPropsConfig;->setField(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    :cond_end
    return-void
.end method
.method private static applyIntKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    .locals 2
    invoke-virtual {p1, p4}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;
    move-result-object v0
    invoke-virtual {p0, v0}, Ljava/util/HashMap;->get(Ljava/lang/Object;)Ljava/lang/Object;
    move-result-object v0
    if-eqz v0, :cond_end
    check-cast v0, Ljava/lang/String;
    invoke-virtual {v0}, Ljava/lang/String;->isEmpty()Z
    move-result v1
    if-nez v1, :cond_end
    invoke-static {p2, p3, v0}, Lcom/android/internal/util/GamesPropsConfig;->setIntField(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    :cond_end
    return-void
.end method
.method private static load()Ljava/util/HashMap;
    .locals 8
    new-instance v0, Ljava/io/File;
    const-string v1, "/product/etc/assets/games_spoof.prop"
    invoke-direct {v0, v1}, Ljava/io/File;-><init>(Ljava/lang/String;)V
    invoke-virtual {v0}, Ljava/io/File;->isFile()Z
    move-result v1
    if-nez v1, :cond_file
    const/4 v0, 0x0
    return-object v0
    :cond_file
    new-instance v2, Ljava/util/HashMap;
    invoke-direct {v2}, Ljava/util/HashMap;-><init>()V
    new-instance v3, Ljava/io/FileReader;
    invoke-direct {v3, v0}, Ljava/io/FileReader;-><init>(Ljava/io/File;)V
    new-instance v1, Ljava/io/BufferedReader;
    invoke-direct {v1, v3}, Ljava/io/BufferedReader;-><init>(Ljava/io/Reader;)V
    const-string v4, ""
    :goto_read
    invoke-virtual {v1}, Ljava/io/BufferedReader;->readLine()Ljava/lang/String;
    move-result-object v3
    if-eqz v3, :cond_done
    invoke-virtual {v3}, Ljava/lang/String;->trim()Ljava/lang/String;
    move-result-object v3
    invoke-virtual {v3}, Ljava/lang/String;->isEmpty()Z
    move-result v5
    if-nez v5, :goto_read
    const/4 v5, 0x0
    invoke-virtual {v3, v5}, Ljava/lang/String;->charAt(I)C
    move-result v5
    const/16 v6, 0x23
    if-eq v5, v6, :goto_read
    const/16 v6, 0x5b
    if-ne v5, v6, :cond_kv
    invoke-virtual {v3}, Ljava/lang/String;->length()I
    move-result v5
    add-int/lit8 v5, v5, -0x1
    const/4 v6, 0x1
    invoke-virtual {v3, v6, v5}, Ljava/lang/String;->substring(II)Ljava/lang/String;
    move-result-object v4
    invoke-virtual {v4}, Ljava/lang/String;->trim()Ljava/lang/String;
    move-result-object v4
    goto :goto_read
    :cond_kv
    const/16 v5, 0x3d
    invoke-virtual {v3, v5}, Ljava/lang/String;->indexOf(I)I
    move-result v5
    if-lez v5, :goto_read
    const/4 v6, 0x0
    invoke-virtual {v3, v6, v5}, Ljava/lang/String;->substring(II)Ljava/lang/String;
    move-result-object v6
    invoke-virtual {v6}, Ljava/lang/String;->trim()Ljava/lang/String;
    move-result-object v6
    invoke-virtual {v6}, Ljava/lang/String;->toLowerCase()Ljava/lang/String;
    move-result-object v6
    add-int/lit8 v5, v5, 0x1
    invoke-virtual {v3, v5}, Ljava/lang/String;->substring(I)Ljava/lang/String;
    move-result-object v7
    invoke-virtual {v7}, Ljava/lang/String;->trim()Ljava/lang/String;
    move-result-object v7
    const-string v5, "."
    invoke-virtual {v4, v5}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;
    move-result-object v5
    invoke-virtual {v5, v6}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;
    move-result-object v5
    invoke-virtual {v2, v5, v7}, Ljava/util/HashMap;->put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
    goto :goto_read
    :cond_done
    invoke-virtual {v1}, Ljava/io/BufferedReader;->close()V
    return-object v2
.end method
.method private static setField(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    .locals 2
    :try_start_0
    invoke-virtual {p0, p1}, Ljava/lang/Class;->getDeclaredField(Ljava/lang/String;)Ljava/lang/reflect/Field;
    move-result-object v0
    const/4 v1, 0x1
    invoke-virtual {v0, v1}, Ljava/lang/reflect/Field;->setAccessible(Z)V
    const/4 v1, 0x0
    invoke-virtual {v0, v1, p2}, Ljava/lang/reflect/Field;->set(Ljava/lang/Object;Ljava/lang/Object;)V
    :try_end_0
    .catch Ljava/lang/Throwable; {:try_start_0 .. :try_end_0} :catch_0
    :goto_0
    return-void
    :catch_0
    move-exception v0
    goto :goto_0
.end method
.method private static setIntField(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    .locals 3
    :try_start_0
    invoke-static {p2}, Ljava/lang/Integer;->parseInt(Ljava/lang/String;)I
    move-result v0
    invoke-static {v0}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;
    move-result-object v0
    invoke-virtual {p0, p1}, Ljava/lang/Class;->getDeclaredField(Ljava/lang/String;)Ljava/lang/reflect/Field;
    move-result-object v1
    const/4 v2, 0x1
    invoke-virtual {v1, v2}, Ljava/lang/reflect/Field;->setAccessible(Z)V
    const/4 v2, 0x0
    invoke-virtual {v1, v2, v0}, Ljava/lang/reflect/Field;->set(Ljava/lang/Object;Ljava/lang/Object;)V
    :try_end_0
    .catch Ljava/lang/Throwable; {:try_start_0 .. :try_end_0} :catch_0
    :goto_0
    return-void
    :catch_0
    move-exception v0
    goto :goto_0
.end method
EOF
}

escolher_dex_destino() {
    unzip -l "$1" 2>/dev/null | awk '
        $NF ~ /^classes[0-9]*\.dex$/ {
            if (nome == "" || ($1 + 0) < (min + 0)) { min = $1; nome = $NF }
        }
        END { print nome }'
}

dex_para_dir() {
    _n="${1#classes}"
    _n="${_n%.dex}"
    if [ -z "$_n" ]; then echo "smali"; else echo "smali_classes$_n"; fi
}

aplicar_games_spoof() {
    [ "$PATCH_GAMES_SPOOF" = "1" ] || return 0
    _instr=$(find "$WORK/jar" -type f -path "*/android/app/Instrumentation.smali" 2>/dev/null | head -n 1)
    [ -z "$_instr" ] && return 0
    GS_INSTR_DIR=$(dir_de "$_instr")

    gerar_smali_games_spoof
    awk "$AWK_HOOK" "$_instr" > "$_instr.tmp"
    if [ "$?" = "10" ]; then
        mv -f "$_instr.tmp" "$_instr"
        marcar_dir "$GS_INSTR_DIR"
        J_PATCHED=$((J_PATCHED + 1))
        echo "   [OK] Games Spoof v5 hook aplicado"
    else
        rm -f "$_instr.tmp"
    fi

    _dex_dest=$(escolher_dex_destino "$jar_path")
    GS_CLS_DIR=$(dex_para_dir "$_dex_dest")
    _dest="$WORK/jar/$GS_CLS_DIR/com/android/internal/util"
    mkdir -p "$_dest"
    cp -f "$WORK/novo_GamesPropsUtils.smali" "$_dest/GamesPropsUtils.smali"
    cp -f "$WORK/novo_GamesPropsConfig.smali" "$_dest/GamesPropsConfig.smali"
    marcar_dir "$GS_CLS_DIR"
    J_PATCHED=$((J_PATCHED + 2))
    return 0
}

process_jar() {
    jar_path="$1"; label="$2"; patch_type="$3"
    STAGED_JAR=""
    _heap="$HEAP_SERVICES"
    [ "$patch_type" = "framework" ] && _heap="$HEAP_FRAMEWORK"

    echo "[ENCONTRADO] $label em $jar_path"
    if ! unzip -l "$jar_path" 2>/dev/null | grep -q "classes[0-9]*\.dex"; then
        echo "[PULADO] Sem classes.dex."
        return 0
    fi
    echo "[MEMORIA] $label: dalvikvm com $_heap."

    rm -rf "$WORK"
    mkdir -p "$WORK"
    run_apktool d -f "$jar_path" -o "$WORK/jar" >"$WORK/decompile.log" 2>&1 </dev/null
    _decompile_status=$?
    if [ "$_decompile_status" -ne 0 ] || [ ! -d "$WORK/jar" ]; then
        echo "[ERRO] Falha ao descompilar $label."
        [ ! -s "$WORK/decompile.log" ] || tail -n 40 "$WORK/decompile.log"
        rm -rf "$WORK"
        return 1
    fi
    echo "[DECOMPILACAO] $label concluida."
    [ ! -s "$WORK/decompile.log" ] || sed "s/^/[DECOMPILACAO][$label] /" "$WORK/decompile.log"

    _n_dex=$(unzip -l "$jar_path" 2>/dev/null | grep -c "classes[0-9]*\.dex")
    _n_smalidirs=0
    for _d in "$WORK/jar"/smali*; do
        [ -d "$_d" ] && _n_smalidirs=$((_n_smalidirs + 1))
    done
    _n_smali=$(find "$WORK/jar" -type f -name "*.smali" 2>/dev/null | wc -l | tr -d ' ')
    _jar_kb=$(( $(wc -c < "$jar_path" | tr -d ' ') / 1024 ))
    _min_smali=$(( _jar_kb / 20 ))
    [ "$_min_smali" -lt 50 ] && _min_smali=50
    if [ "$_n_smalidirs" -lt "$_n_dex" ] || [ "$_n_smali" -lt "$_min_smali" ]; then
        echo "[ERRO] Descompilacao incompleta/suspeita para $label:"
        echo "       dex no jar original: $_n_dex   pastas smali* geradas: $_n_smalidirs"
        echo "       arquivos .smali encontrados: $_n_smali (esperado pelo menos ~$_min_smali)"
        echo "       Jar original mantido intacto."
        rm -rf "$WORK"
        return 1
    fi
    echo "[DECOMPILACAO] $label: $_n_dex dex -> $_n_smalidirs pastas smali*, $_n_smali arquivos .smali."

    J_PATCHED=0; J_ALREADY=0
    GS_INSTR_DIR=""; GS_CLS_DIR=""; GS_HOOK_FALTAVA=0
    find "$WORK/jar" -type f -name "*.smali" -print0 2>/dev/null         | xargs -0 grep -H "^\.method" 2>/dev/null         | awk -F: -v OFS="	" '{
            path = $1; sig = $0; sub(/^[^:]*:/, "", sig)
            n = split(sig, w, " "); last = w[n]; p = index(last, "(")
            if (p > 0) print path, substr(last, 1, p - 1)
        }' > "$IDX_ALL"
    find "$WORK/jar" -type f -name "*.smali" 2>/dev/null         | awk -v OFS="	" '{ n=$0; sub(/.*\/com\/android\/server\/pm\//, "/com/android/server/pm/", n); if (n != $0) print $0, n }' >> "$IDX_ALL"

    if [ "$patch_type" = "services" ]; then
        if [ "$PATCH_CAPTURA_TELA" = "1" ]; then
            apply_patch_any "isSecureLocked" "Z" "false"
            apply_patch_any "getDisableSecureWindows" "Z" "true"
            apply_patch_any "hasSecureWindowOnScreen" "Z" "false"
            apply_patch_any "notifyScreenshotListeners" "Ljava/util/List;" "list"
            apply_patch_any "isScreenCaptureAllowed" "Z" "true"
            apply_patch_any "getScreenCaptureDisabled" "Z" "false"
            apply_patch_any "shouldBlockScreenCaptureForApp" "Z" "false"
        fi
        if [ "$PATCH_DOWNGRADE" = "1" ]; then
            apply_patch "checkDowngrade" "V" "void"
            apply_patch "isDowngradePermitted" "Z" "true"
        fi
        if [ "$PATCH_ASSINATURA" = "1" ]; then
            apply_patch "verifySignatures" "Z" "false"
            apply_patch "shouldCheckUpgradeKeySetLocked" "Z" "false"
            apply_patch "doesSignatureMatchForPermissions" "Z" "true"
            apply_patch "matchSignatureInSystem" "Z" "true"
        fi
        [ "$PATCH_CONFIANCA_RUNTIME" = "1" ] && inject_runtime_bypass
    fi

    if [ "$patch_type" = "framework" ]; then
        if [ "$PATCH_ASSINATURA_FRAMEWORK" = "1" ]; then
            apply_patch_any "checkCapability" "Z" "true"
            apply_patch_any "hasAncestorOrSelf" "Z" "true"
        fi
        if [ "$PATCH_GAMES_SPOOF" = "1" ] && ! aplicar_games_spoof; then
            rm -rf "$WORK"
            return 1
        fi
    fi

    if [ "$J_PATCHED" -eq 0 ]; then
        if [ "$J_ALREADY" -gt 0 ]; then
            echo "[OK] $label ja estava totalmente patchado. Nada a fazer."
            limpar_cache_compilada "$jar_path"
        else
            echo "[PULADO] Nenhum metodo compativel encontrado em $label. Jar mantido intacto."
        fi
        rm -rf "$WORK"
        return 0
    fi

    if [ "$patch_type" = "framework" ]; then
        for _smali_dir in "$WORK/jar"/smali*; do
            [ -d "$_smali_dir" ] && [ ! -f "$_smali_dir/patched" ] && rm -rf "$_smali_dir"
        done
        rm -f "$WORK/jar"/smali*/patched 2>/dev/null
    fi

    echo " [*] Recompilando..."
    # Apktool 3.1 can fail smali assembly on high-core devices with its default 8 workers.
    run_apktool b --jobs 4 -f "$WORK/jar" -o "$WORK/rebuilt.jar" >"$WORK/build.log" 2>&1 </dev/null
    _build_status=$?
    if [ "$_build_status" = "0" ]; then
        echo "[RECOMPILACAO] $label concluida."
        [ ! -s "$WORK/build.log" ] || sed "s/^/[RECOMPILACAO][$label] /" "$WORK/build.log"
    else
        echo "[ERRO] Falha ao recompilar $label (Apktool exit code $_build_status)."
        [ ! -s "$WORK/build.log" ] || tail -n 40 "$WORK/build.log"
        rm -rf "$WORK"
        return 1
    fi

    _esperados=""
    for _d in "$WORK/jar"/smali*; do
        [ -d "$_d" ] || continue
        _bn=$(basename "$_d")
        if [ "$_bn" = "smali" ]; then
            _esperados="$_esperados classes.dex"
        else
            _esperados="$_esperados classes${_bn#smali_classes}.dex"
        fi
    done
    _esperados=$(printf '%s\n' $_esperados | sort)
    _produzidos=$(ls "$WORK/jar/build/apk" 2>/dev/null | grep -E '^classes[0-9]*\.dex$' | sort)
    if [ -z "$_produzidos" ] || [ "$_esperados" != "$_produzidos" ]; then
        echo "[ERRO] DEX recompilados incompletos para $label. Jar original mantido."
        echo "       esperado:  $(printf '%s ' $_esperados)"
        echo "       produzido: $(printf '%s ' $_produzidos)"
        rm -rf "$WORK"
        return 1
    fi
    echo "[RECOMPILACAO] DEX produzidos: $(printf '%s ' $_produzidos)"

    for dex in "$WORK/jar/build/apk"/*.dex; do
        dn=$(basename "$dex")
        magic=$(head -c 3 "$dex" 2>/dev/null)
        osz=$(unzip -l "$jar_path" 2>/dev/null | awk -v n="$dn" '$NF == n { print $1; exit }')
        nsz=$(wc -c < "$dex" | tr -d ' ')
        if [ "$magic" != "dex" ] || [ -z "$osz" ] || [ "$osz" -le 0 ] \
            || [ $((nsz / 1024)) -lt $((osz / 1024 * 80 / 100)) ]; then
            echo "[ERRO] $dn reprovado (original: ${osz:-?} bytes, novo: $nsz bytes). Jar original mantido."
            rm -rf "$WORK"
            return 1
        fi
        echo "[RECOMPILACAO] $label $dn validado: $osz -> $nsz bytes."
    done

    DEX_DIR="$WORK/rebuilt_dex"
    if ! mkdir -p "$DEX_DIR" || ! cp -f "$WORK/jar/build/apk/"*.dex "$DEX_DIR/"; then
        echo "[ERRO] Falha ao preparar os DEX recompilados de $label."
        rm -rf "$WORK"
        return 1
    fi

    NEWJAR="$WORK/novo.jar"
    if ! cp -f "$jar_path" "$NEWJAR"; then
        echo "[ERRO] Falha ao copiar $label antes de inserir os DEX."
        rm -rf "$WORK"
        return 1
    fi
    if ! ( cd "$DEX_DIR" && "$ZIP_CMD" -0 -q "$NEWJAR" *.dex ) >/dev/null 2>&1 </dev/null; then
        echo "[ERRO] Falha ao inserir os DEX recompilados em $label."
        rm -rf "$WORK"
        return 1
    fi
    mkdir -p "$WORK/verifica"
    for dex in "$DEX_DIR"/*.dex; do
        dn=$(basename "$dex")
        unzip -qo "$NEWJAR" "$dn" -d "$WORK/verifica" >/dev/null 2>&1 </dev/null
        if [ "$(hash "$WORK/verifica/$dn")" != "$(hash "$dex")" ]; then
            echo "[ERRO] $dn nao confere dentro do jar novo. Original mantido."
            rm -rf "$WORK"
            return 1
        fi
    done
    n_old=$(unzip -l "$jar_path" 2>/dev/null | wc -l)
    n_new=$(unzip -l "$NEWJAR" 2>/dev/null | wc -l)
    if [ "$n_old" != "$n_new" ]; then
        echo "[ERRO] Quantidade de entradas do jar mudou ($n_old -> $n_new). Original mantido."
        rm -rf "$WORK"
        return 1
    fi

    if [ "$patch_type" = "framework" ] && [ -n "$GS_CLS_DIR" ]; then
        if [ "$GS_CLS_DIR" = "smali" ]; then
            _cdex="classes.dex"
        else
            _cdex="classes${GS_CLS_DIR#smali_classes}.dex"
        fi
        _gs_ok=1
        grep -q "GamesPropsConfig" "$WORK/verifica/$_cdex" 2>/dev/null || _gs_ok=0
        if [ "$GS_HOOK_FALTAVA" = "1" ] && [ -n "$GS_INSTR_DIR" ]; then
            if [ "$GS_INSTR_DIR" = "smali" ]; then
                _idex="classes.dex"
            else
                _idex="classes${GS_INSTR_DIR#smali_classes}.dex"
            fi
            grep -q "GamesPropsUtils" "$WORK/verifica/$_idex" 2>/dev/null || _gs_ok=0
        fi
        if [ "$_gs_ok" = 0 ]; then
            echo "[ERRO] Games Spoof - classes/hook nao encontrados nos dex do jar novo. Original mantido."
            rm -rf "$WORK"
            return 1
        fi
    fi

    mkdir -p "$BACKUP_DIR"
    bk="$BACKUP_DIR/$(echo "${jar_path#$BASE_DIR/}" | tr '/' '_').$(date +%Y%m%d_%H%M%S).bak"
    if ! cp -f "$jar_path" "$bk" || [ ! -s "$bk" ]; then
        echo "[ERRO] Nao foi possivel criar o backup. Original mantido."
        rm -rf "$WORK"
        return 1
    fi
    echo " [*] Backup do original: $bk"

    STAGED_JAR="$jar_path.stomo.tmp"
    if ! cp -f "$NEWJAR" "$STAGED_JAR" || ! mv -f "$STAGED_JAR" "$jar_path"; then
        echo "[ERRO] Falha ao substituir $label pelo JAR recompilado."
        rm -f "$STAGED_JAR"
        STAGED_JAR=""
        rm -rf "$WORK"
        return 1
    fi
    STAGED_JAR=""
    if [ "$(hash "$jar_path")" != "$(hash "$NEWJAR")" ]; then
        echo "[ERRO] JAR gravado nao confere. Restaurando original..."
        cp -f "$bk" "$jar_path"
        rm -rf "$WORK"
        return 1
    fi
    echo "[SUCESSO] $J_PATCHED patches aplicados em $label."
    limpar_cache_compilada "$jar_path"
    rm -rf "$WORK"
    return 0
}

find "$BASE_DIR" -path "$WORK" -prune -o -type f \( -name "services.jar" -o -name "framework.jar" \) -print > "$JAR_LIST" 2>/dev/null

services_patches_enabled() {
    [ "$PATCH_CAPTURA_TELA" = "1" ] ||
        [ "$PATCH_DOWNGRADE" = "1" ] ||
        [ "$PATCH_ASSINATURA" = "1" ] ||
        [ "$PATCH_CONFIANCA_RUNTIME" = "1" ]
}

framework_patches_enabled() {
    [ "$PATCH_ASSINATURA_FRAMEWORK" = "1" ] ||
        [ "$PATCH_GAMES_SPOOF" = "1" ]
}

PATCH_FAILURE=0
while read -r found_jar <&3; do
    [ -n "$found_jar" ] || continue
    case "$(basename "$found_jar")" in
        services.jar)
            if services_patches_enabled; then
                process_jar "$found_jar" "services.jar" "services" || PATCH_FAILURE=1
            else
                echo "[PULADO] services.jar: patches correspondentes desativados."
            fi
            ;;
        framework.jar)
            if framework_patches_enabled; then
                process_jar "$found_jar" "framework.jar" "framework" || PATCH_FAILURE=1
            else
                echo "[PULADO] framework.jar: patches correspondentes desativados."
            fi
            ;;
    esac
done 3< "$JAR_LIST"
rm -f "$JAR_LIST"
if [ "$PATCH_FAILURE" -ne 0 ]; then
    echo "[ERRO] Falha ao processar um ou mais JARs do framework."
    exit 1
fi
