#!/system/bin/sh

# ==========================================================================
#  PATCH STOMO UNIFICADO - services.jar + framework.jar (A15/A16/A17)
#
#  Base = 00-patch_framework_services.sh (versao mais atual/correta):
#    - Captura/gravacao de tela (services.jar): isSecureLocked,
#      getDisableSecureWindows, hasSecureWindowOnScreen, notifyScreenshotListeners,
#      isScreenCaptureAllowed, getScreenCaptureDisabled, shouldBlockScreenCaptureForApp.
#    - Games Spoof v7 (framework.jar): hook em Instrumentation.newApplication +
#      classes GamesPropsUtils/GamesPropsConfig, lendo
#      /product/etc/assets/games_spoof.prop (campos: manufacturer, brand, device,
#      model, name/product, board, fingerprint, id/build_id, type, tags,
#      security_patch, release, release_or_codename, incremental,
#      device_initial_sdk_int).
#  Nenhum dos dois pontos acima foi alterado nesta fusao - sao tratados como
#  corretos e definitivos, exatamente como estavam no script mais moderno.
#
#  Fundido de 00-patch_unificado_moto_games.sh (metodos QUE NAO EXISTEM no
#  script acima, trazidos sem alteracao de logica):
#    - Downgrade de apps (services.jar): checkDowngrade/isDowngradePermitted,
#      sem lista de excecao.
#    - Assinatura diferente ao sobrescrever app, install-time (services.jar):
#      verifySignatures / shouldCheckUpgradeKeySetLocked /
#      doesSignatureMatchForPermissions / matchSignatureInSystem, sem excecao
#      (cada um e' um gate por-pacote/por-instalacao, risco contido).
#    - Confianca de assinatura/sharedUserId em runtime/instalacao
#      (services.jar), ESCOPADA por lista embutida (BYPASS_PACKAGES, sem
#      arquivo externo): checkSignatures, checkUidSignatures,
#      canJoinSharedUserId. So' afeta quem esta' na lista; o resto do sistema
#      (Google, Motorola, etc.) mantem a checagem 100% original.
#    - Bypass AUTOMATICO de assinatura ao REINSTALAR um app
#      (preparePackage()/preparePackageLI(), services.jar): libera para
#      qualquer app que NAO seja de sistema E NAO tenha sharedUserId, checado
#      em bytecode (PackageSetting.isSystem()/hasSharedUser()), sem precisar
#      listar pacote. So' tem efeito quando PATCH_CONFIANCA_RUNTIME=1.
#    - Assinatura diferente via SigningDetails no PROPRIO framework.jar
#      (checkCapability/hasAncestorOrSelf) - DESLIGADA por padrao
#      (PATCH_ASSINATURA_FRAMEWORK=0): pode corromper a reconciliacao de
#      sharedUserId gravada no boot (ex.: com.google.uid.shared) e quebrar
#      atualizacoes de apps do Google pela Play Store. So' ligue se o
#      bypass escopado acima nao resolver.
#  matchSignatureInSystem fica SO' no patch incondicional (PATCH_ASSINATURA);
#  NAO recebe tambem o bypass escopado de canJoinSharedUserId - os dois
#  mecanismos reescrevendo o mesmo metodo se desfaziam um ao outro a cada
#  execucao (confirmado com rebuild real antes de ser corrigido no script
#  original).
#
#  apktool.jar + zip na mesma pasta deste script. Uso: via MT Manager
#  (shell local, dalvikvm do proprio Android roda o apktool.jar).
#     sh 00-patch_stomo_unificado.sh          (aplica)
#     sh 00-patch_stomo_unificado.sh --check  (so' informa o estado, nao altera nada)
# ==========================================================================

# ---------- Configuracao ----------
BASE_DIR="/data/DNA"      # ROM extraida
HEAP_SERVICES="-Xmx512m"  # heap para descompilar/recompilar services.jar
HEAP_FRAMEWORK="-Xmx768m" # heap para framework.jar (maior, multidex - aumente se der OutOfMemory)

# ---- Metodos do script mais moderno (framework_services) - inalterados ----
PATCH_CAPTURA_TELA=1      # 1 = libera captura/gravacao de tela (services.jar)
PATCH_GAMES_SPOOF=1       # 1 = aplica o Games Spoof v7 no framework.jar. Prioridade: Settings.Global
                           #     -> ContentProvider (Stomo Spoof) -> /product/etc/assets/games_spoof.prop.
                           #     o hook fica instalado mas inerte.

# ---- Metodos fundidos do patch Motorola (unificado_moto_games) ----
PATCH_DOWNGRADE=1            # 1 = libera downgrade de apps (services.jar, sem excecao)
PATCH_ASSINATURA=1           # 1 = libera instalar POR CIMA com assinatura diferente,
                              #     install-time (services.jar, sem excecao) - cobre
                              #     verifySignatures / shouldCheckUpgradeKeySetLocked /
                              #     doesSignatureMatchForPermissions / matchSignatureInSystem.
PATCH_ASSINATURA_FRAMEWORK=0 # DESLIGADO POR PADRAO - leia o aviso no cabecalho acima.
                              # 1 = forca SigningDetails.checkCapability()/hasAncestorOrSelf()
                              #     do PROPRIO framework.jar a sempre aceitar, SEM excecao -
                              #     vale pra QUALQUER par de pacotes, inclusive Google/Motorola.
PATCH_CONFIANCA_RUNTIME=1    # 1 = injeta bypass EM TEMPO DE EXECUCAO/INSTALACAO, mas so'
                              #     para os pacotes listados em BYPASS_PACKAGES - qualquer
                              #     pacote fora da lista (Google, Motorola, qualquer outro)
                              #     continua com a comparacao 100% original. Cobre:
                              #       - checkSignatures(String,String,int)   [runtime API]
                              #       - checkUidSignatures(int,int)          [runtime API]
                              #       - canJoinSharedUserId(...)             [install/boot,
                              #         decide sobre TODO o grupo de sharedUserId]
BYPASS_PACKAGES=""           # Pacotes (separados por espaco) que recebem o bypass acima.
                              # Embutido DIRETO no bytecode do patch - nao ha arquivo externo.
                              # Exemplo: BYPASS_PACKAGES="com.meuapp.exemplo com.outro.app"
                              # NAO coloque pacotes do Google/Motorola aqui.
PATCH_REINSTALL_SIG_AUTO=1   # 1 = libera REINSTALAR um app com assinatura diferente
                              #     (preparePackage()/preparePackageLI()) para QUALQUER app
                              #     QUE NAO SEJA de sistema E QUE NAO TENHA sharedUserId -
                              #     automatico, sem precisar listar pacote em BYPASS_PACKAGES.
                              #     So' tem efeito quando PATCH_CONFIANCA_RUNTIME=1 (ver acima).

LIMPAR_CACHE_COMPILADA=0  # 1 = depois de gravar um jar patchado, apaga o .odex/.vdex/.art
                           #     (e os .fsv_meta, incluindo o do proprio .jar) desse jar em
                           #     qualquer lugar da ROM, pra forcar o Android a reotimizar.
LIMPAR_CACHE_FRAMEWORK=0  # 1 = tambem limpa framework.odex/.vdex/.art e as imagens de boot
                           #     boot-framework*.oat/.vdex/.art/.odex (+ .fsv_meta).

# Falsos-positivos conhecidos para os metodos de captura de tela (mesmo nome,
# classe sem relacao com bloqueio de tela). Separados por espaco.
EXCLUDE_CAPTURA="motorola/wrap/"

MODO_CHECK=0

stomo_msg() {
    case "${STOMO_LANG:-pt}" in
        pt*) printf '%s\n' "$1" ;;
        es*) printf '%s\n' "$3" ;;
        *)   printf '%s\n' "$2" ;;
    esac
}
[ "$1" = "--check" ] && MODO_CHECK=1

# ---------- Caminhos ----------
case "$0" in
    */*) DIR="${0%/*}" ;;
    *)   DIR="." ;;
esac
DIR=$(cd "$DIR" 2>/dev/null && pwd)

APKTOOL="$DIR/apktool.jar"
WORK="$BASE_DIR/TMP_PATCH"
BACKUP_DIR="$DIR/BACKUP_ORIGINAL"
CLS_LIST="$DIR/.lista_classes.tmp"
IDX_ALL="$DIR/.indice_smali_todos.tmp"

limpar() { rm -rf "$WORK" "$CLS_LIST" "$IDX_ALL" 2>/dev/null; }
trap limpar EXIT
trap 'exit 1' INT TERM

# ==========================================
# 1. VERIFICACAO DAS FERRAMENTAS
# ==========================================
if [ ! -f "$APKTOOL" ]; then
    stomo_msg "[ERRO] apktool.jar não encontrado em $DIR." "[ERROR] apktool.jar not found in $DIR." "[ERROR] No se encontró apktool.jar en $DIR."
    stomo_msg "Coloque o apktool.jar na mesma pasta deste script." "Place apktool.jar in the same directory as this script." "Coloca apktool.jar en la misma carpeta que este script."
    exit 1
fi

[ -f "$DIR/zip" ] && chmod +x "$DIR/zip" 2>/dev/null
if [ -x "$DIR/zip" ]; then
    ZIP_CMD="$DIR/zip"
elif command -v zip >/dev/null 2>&1; then
    ZIP_CMD=$(command -v zip)
else
    stomo_msg "[ERRO] O binário zip não foi encontrado ou não possui permissão de execução." "[ERROR] zip binary not found or not executable." "[ERROR] No se encontró el binario zip o no tiene permisos de ejecución."
    stomo_msg "Coloque o binário zip na mesma pasta deste script." "Place the zip binary in the same directory as this script." "Coloca el binario zip en la misma carpeta que este script."
    exit 1
fi

for cmd in dalvikvm unzip awk grep find sed head wc tr md5sum cp cat date basename touch mkdir mv rm sort xargs; do
    if ! command -v "$cmd" >/dev/null 2>&1; then
        stomo_msg "[ERRO] Comando '$cmd' não encontrado neste ambiente." "[ERROR] Command '$cmd' not found in this environment." "[ERROR] No se encontró el comando '$cmd' en este entorno."
        exit 1
    fi
done

if [ ! -d "$BASE_DIR" ]; then
    stomo_msg "[ERRO] O diretório $BASE_DIR não foi encontrado." "[ERROR] Directory $BASE_DIR was not found." "[ERROR] No se encontró el directorio $BASE_DIR."
    exit 1
fi

# ==========================================
# 2. PROGRAMAS AWK
# ==========================================

# ---- 2a. Troca o CORPO de um metodo (captura de tela) ----
# So altera se o nome bater E o tipo de retorno for o esperado.
# Codigos de saida: 10 = alterado, 11 = ja estava aplicado,
# 12 = retorno diferente (ignorado), 0 = nao achou.
AWK_PROG='
function trim(s) {
    sub(/^[ \t]+/, "", s)
    sub(/[ \t\r]+$/, "", s)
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
    # Contadores: um arquivo pode ter varias sobrecargas do mesmo metodo.
    if (n_patched > 0) exit 10
    if (n_already > 0) exit 11
    if (n_mismatch > 0) exit 12
    exit 0
}
'

# ---- 2b. Hook em Instrumentation.newApplication (Games Spoof v5) ----
# Procura, dentro de
#   Instrumentation.newApplication(ClassLoader, String, Context)
# a chamada Application.attach(Context) e insere logo depois
#   invoke-static {<registrador do Context>}, ...GamesPropsUtils;->setProps(Context)V
# Codigos de saida: 10 = inserido, 12 = nao deu pra inserir com seguranca,
# 0 = ponto do hook nao encontrado.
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
        gsub(/[ \t]/, "", ctx)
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

# ---- 2b. Injeta bypass de confianca (parametro string JA disponivel, 1 ou 2
#      registradores) usando nomes simbolicos p0/p1/p2 - robusto a qualquer
#      ".locals" de origem, pois o montador smali recalcula os registradores
#      de parametro automaticamente a partir do novo total de .locals.
#      Usado em: checkSignatures (p1,p2), canJoinSharedUserId (p0).
#      Testado com rebuild real via apktool.
#      Codigos de saida: 10 = injetado, 11 = ja estava injetado, 0 = metodo
#      nao encontrado neste arquivo.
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
    # Deteccao de "ja aplicado" por INSTRUCAO real (nao por comentario): um
    # comentario smali e apenas texto-fonte e nao sobrevive a um ciclo real
    # de recompilar+descompilar (confirmado: o dex nao guarda comentarios).
    # Apenas uma instrucao de verdade, como este invoke-static, persiste.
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

# ---- 2c. Mesma ideia, mas para metodos que recebem UID (int), nao nome de
#      pacote - resolve cada UID pra nome via getNameForUid() (metodo da
#      propria classe, chamado em p0) antes de consultar a StomoBypassList.
#      Usado em: checkUidSignatures(int,int).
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

# ---- 2d. Bypass AUTOMATICO de assinatura ao REINSTALAR um app (preparePackage/
#      preparePackageLI, InstallPackageHelper) ----
#      CONFIRMADO POR TESTE REAL NUM APARELHO (motorola edge 50 ultra, A17):
#      instalar um app comum (nao-sistema, sem sharedUserId) com assinatura
#      diferente por cima de uma instalacao existente falhava com
#      "INSTALL_FAILED_UPDATE_INCOMPATIBLE: New package has a different
#      signature: <pacote>", mesmo com PATCH_ASSINATURA=1 e
#      PATCH_CONFIANCA_RUNTIME=1 ligados. Decompilando os 3 services.jar de
#      verdade, achei a causa exata: esse erro vem de dentro de
#      InstallPackageHelper (metodo chamado preparePackage() no A16/A17, mas
#      preparePackageLI() no A15 - mais um caso real de metodo renomeado
#      entre versoes, por isso a busca abaixo NAO depende do nome do metodo),
#      que decide aceitar ou nao a troca de assinatura chamando
#      SigningDetails.checkCapability()/hasAncestorOrSelf() - exatamente os
#      MESMOS metodos do framework.jar que o aviso do PATCH_ASSINATURA_FRAMEWORK
#      alerta nao dar pra forcar incondicionalmente (sharedUserId/Google).
#      A diferenca aqui: este e' o UNICO ponto de chamada relevante para uma
#      reinstalacao comum (install-time, pacote por pacote) - entao, em vez
#      de mexer no framework.jar (afetando TODO mundo, risco documentado),
#      o bypass e' injetado so' AQUI, dentro do services.jar.
#      DIFERENTE dos outros 3 pontos de PATCH_CONFIANCA_RUNTIME (que exigem
#      listar o pacote em BYPASS_PACKAGES), este aqui e' AUTOMATICO
#      (PATCH_REINSTALL_SIG_AUTO, ver config no topo do script): em vez de
#      comparar o nome do pacote com uma lista, o bytecode injetado chama
#      PackageSetting.isSystem()/hasSharedUser() diretamente no objeto do
#      app JA instalado (o mesmo objeto que o metodo original ja usa pra
#      pegar a assinatura antiga - nada novo e' lido do disco). Se qualquer
#      um dos dois for true (app de sistema OU com sharedUserId), o bypass
#      NAO entra e a checagem original continua 100% intacta - e' assim que
#      Google, Motorola e qualquer coisa com sharedUserId ficam de fora
#      sempre, sem precisar listar nome nenhum. NAO toca framework.jar, NAO
#      afeta reconciliacao de sharedUserId (que roda em outro metodo,
#      ReconcilePackageUtils, nao tocado).
#      Como o metodo e' enorme (36 .locals no A17) e o ponto de injecao fica
#      no MEIO do metodo (nao no topo, como os outros injetores), a busca
#      localiza tudo dinamicamente a partir da MENSAGEM DE ERRO (unica no
#      arquivo, confirmada nas 3 versoes) em vez de nomes de metodo/registrador/
#      label fixos:
#        1) acha o metodo que contem a string "New package has a different
#           signature" (nao pelo nome do metodo - resolve o caso A15 vs A16/A17);
#        2) acha o label imediatamente antes da mensagem de erro (onde o
#           bloco de falha comeca - :cond_4f no A15, :cond_51 no A16, :cond_53
#           no A17, nomes tambem variam);
#        3) a partir dali, acha pra tras o registrador do PackageSetting do
#           app JA instalado, procurando a chamada
#           "PackageSetting;->getSigningDetails()" mais proxima ANTES do
#           label (e' a mesma chamada que alimenta o checkCapability()/
#           hasAncestorOrSelf() que acabou de falhar - confirmado que o
#           NUMERO do registrador muda entre versoes: v3 no A15, v7 no A16,
#           v6 no A17, por isso e' descoberto, nunca fixo);
#        4) acha o label de sucesso olhando o "if-nez vN, :LABEL" mais proximo
#           ANTES desse ponto (e' o mesmo destino que os 2 checkCapability()
#           bem-sucedidos usam - confirmado, nas 3 versoes, que esse label e'
#           o MESMO endereco do goto de sucesso logo acima dele, ou seja,
#           pular pra la' e' equivalente a "assinatura aceita, continue o
#           resto do metodo" de verdade, nao um return-void que pularia o
#           resto do trabalho de instalacao).
#      Se qualquer uma dessas coisas nao for encontrada exatamente como
#      esperado (OTA futura muda a estrutura), o injetor NAO altera nada e
#      reporta "nao encontrado" - nunca tenta adivinhar.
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
        t = body[i]; gsub(/^[ \t]+/, "", t); gsub(/[ \t]+$/, "", t)
        if (t ~ /^:[A-Za-z0-9_]+$/) { label_idx = i; break }
    }
    psreg = ""
    if (label_idx > 0) {
        for (i = label_idx - 1; i >= 1; i--) {
            t = body[i]; gsub(/^[ \t]+/, "", t); gsub(/[ \t]+$/, "", t)
            if (t ~ /^invoke-virtual \{v[0-9]+\}, Lcom\/android\/server\/pm\/PackageSetting;->getSigningDetails\(\)Landroid\/content\/pm\/SigningDetails;$/) {
                tt = t
                sub(/^invoke-virtual \{/, "", tt)
                sub(/\}.*/, "", tt)
                psreg = tt
                break
            }
        }
    }
    # Marcador de idempotencia: NAO usa o nome do label injetado (o baksmali
    # renomeia labels a cada ciclo real de recompilar+descompilar - ja visto
    # acontecer com StomoBypassList - entao um label fixo nunca sobreviveria a
    # um round-trip real). Em vez disso, verifica se o metodo JA chama
    # PackageSetting;->hasSharedUser() no MESMO registrador do PackageSetting
    # (psreg) - confirmado, no metodo ORIGINAL (sem patch), que isso nunca
    # acontece aqui (hasSharedUser() so passa a existir dentro deste metodo
    # depois da nossa injecao), entao e um marcador estrutural seguro.
    has_marker = 0
    if (psreg != "") {
        for (i = 1; i <= nb; i++) {
            t = body[i]; gsub(/^[ \t]+/, "", t); gsub(/[ \t]+$/, "", t)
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
            t = body[i]; gsub(/^[ \t]+/, "", t)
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


# ==========================================
# 3. FUNCOES
# ==========================================
hash() { set -- $(md5sum "$1" 2>/dev/null); echo "$1"; }

# dir_de arquivo -> primeiro componente do caminho dentro de $WORK/jar (smali, smali_classesN)
dir_de() { _rel="${1#$WORK/jar/}"; echo "${_rel%%/*}"; }

# marcar_dir smali_dir
# Marca uma pasta smali* como "tocada nesta execucao"; as demais preservam o
# DEX original ao reconstruir qualquer JAR multidex.
marcar_dir() { touch "$WORK/jar/$1/patched" 2>/dev/null; return 0; }

# _patch_one_file arquivo metodo retorno valor
_patch_one_file() {
    _f="$1"; _method="$2"; _ret="$3"; _val="$4"
    grep -q "^\.method.* $_method(" "$_f" 2>/dev/null || return 1
    awk -v mname="$_method" -v mret="$_ret" -v val="$_val" "$AWK_PROG" "$_f" > "$_f.tmp"
    _rc=$?
    case "$_rc" in
        10)
            mv -f "$_f.tmp" "$_f"
            marcar_dir "$(dir_de "$_f")"
            J_PATCHED=$((J_PATCHED + 1))
            echo "   [OK] ${_f##*/} :: $_method() -> $_val"
            return 0
            ;;
        11)
            rm -f "$_f.tmp"
            J_ALREADY=$((J_ALREADY + 1))
            echo "   [==] ${_f##*/} :: $_method() ja estava aplicado"
            return 0
            ;;
        12)
            rm -f "$_f.tmp"
            echo "   [!!] ${_f##*/} :: $_method() tem retorno diferente de $_ret - ignorado"
            return 1
            ;;
        *)
            rm -f "$_f.tmp"
            return 1
            ;;
    esac
}

# apply_patch metodo retorno valor
# Busca o metodo em QUALQUER classe diretamente dentro de com/android/server/pm/
# (escopo = raiz do servico de pacotes), sem depender de uma lista fixa de nomes
# de classe. E' o que faz a localizacao se auto-ajustar entre versoes/OTAs onde
# o metodo pode ter sido movido de classe (confirmado que isto realmente ocorre
# entre as 3 ROMs testadas - ver notas no cabecalho).
apply_patch() {
    _method="$1"; _ret="$2"; _val="$3"
    _hit=0
    grep "	$_method$" "$IDX_ALL" 2>/dev/null \
        | cut -f1 \
        | grep -E '/com/android/server/pm/[^/]+\.smali$' > "$CLS_LIST"
    while read -r _f; do
        [ -n "$_f" ] || continue
        if _patch_one_file "$_f" "$_method" "$_ret" "$_val"; then
            _hit=1
        fi
    done < "$CLS_LIST"
    if [ "$_hit" -eq 0 ]; then
        echo "   [--] $_method nao aplicado (metodo ausente em com/android/server/pm/, ou assinatura diferente)"
    fi
}

# apply_patch_any metodo retorno valor
# Busca em QUALQUER classe do jar decompilado, ignorando EXCLUDE_CAPTURA.
apply_patch_any() {
    _method="$1"; _ret="$2"; _val="$3"
    _hit=0
    grep "	$_method$" "$IDX_ALL" 2>/dev/null | cut -f1 > "$CLS_LIST"
    while read -r _f; do
        [ -n "$_f" ] || continue
        skip=0
        for _ex in $EXCLUDE_CAPTURA; do
            case "$_f" in
                *"$_ex"*) skip=1 ;;
            esac
        done
        [ "$skip" = "1" ] && continue
        if _patch_one_file "$_f" "$_method" "$_ret" "$_val"; then
            _hit=1
        fi
    done < "$CLS_LIST"
    if [ "$_hit" -eq 0 ]; then
        echo "   [--] $_method nao aplicado (nao existe nesta ROM, ou so' em caminho excluido)"
    fi
}

# conta_lista texto -> numero de palavras (compat POSIX, sem arrays)
conta_lista() {
    _c=0
    for _w in $1; do _c=$((_c + 1)); done
    echo "$_c"
}

# gera_bypass_helper -> escreve no stdout o smali completo da classe auxiliar
# StomoBypassList, com a lista de BYPASS_PACKAGES embutida como bytecode puro
# (cadeia de String.equals). Sem File/IO, sem depender de nenhuma particao.
# Se BYPASS_PACKAGES estiver vazio, contains() sempre devolve false (no-op).
gera_bypass_helper() {
    echo ".class public Lcom/android/server/pm/StomoBypassList;"
    echo ".super Ljava/lang/Object;"
    echo
    echo ".method public constructor <init>()V"
    echo "    .locals 0"
    echo "    invoke-direct {p0}, Ljava/lang/Object;-><init>()V"
    echo "    return-void"
    echo ".end method"
    echo
    echo ".method public static contains(Ljava/lang/String;)Z"
    echo "    .locals 1"
    echo "    if-nez p0, :stomo_bl_notnull"
    echo "    const/4 v0, 0x0"
    echo "    return v0"
    echo "    :stomo_bl_notnull"
    _n=0
    for _pkg in $BYPASS_PACKAGES; do
        _n=$((_n + 1))
        _esc=$(printf '%s' "$_pkg" | sed 's/\\/\\\\/g; s/"/\\"/g')
        echo "    const-string v0, \"$_esc\""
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

# monta_bypass_helper
# Grava (ou atualiza) StomoBypassList.smali ao lado de PackageManagerServiceUtils
# (ou de ComputerEngine, se aquele nao existir nesta ROM).
#
# A comparacao NAO e' por hash/texto do arquivo inteiro: um StomoBypassList.smali
# que ja' passou por um ciclo real de instalar -> reiniciar -> descompilar de
# novo vem reformatado pelo baksmali (linhas em branco diferentes, labels
# renomeados de :stomo_bl_next_1 para :cond_0, comentario "# direct methods"
# adicionado, etc. - confirmado comparando um arquivo gerado por este script
# com o mesmo arquivo depois de um rebuild+decompile real neste ambiente).
# Comparar o texto bruto SEMPRE acharia "diferente" mesmo com a lista igual.
# Por isso a comparacao e' SEMANTICA: extrai os pacotes que JA ESTAO
# embutidos no contains() existente (via const-string dentro do metodo) e
# compara esse conjunto com BYPASS_PACKAGES atual - so' regrava se a LISTA
# de verdade mudou.
# Devolve 0 se gravou/criou/alterou, 1 se a lista ja' estava igual, 2 se nao
# achou onde colocar.
monta_bypass_helper() {
    _anchor=$(grep "	/com/android/server/pm/PackageManagerServiceUtils\.smali$" "$IDX_ALL" 2>/dev/null | head -n1 | cut -f1)
    [ -z "$_anchor" ] && _anchor=$(grep "	/com/android/server/pm/ComputerEngine\.smali$" "$IDX_ALL" 2>/dev/null | head -n1 | cut -f1)
    if [ -z "$_anchor" ]; then
        return 2
    fi
    _dir=$(dirname "$_anchor")
    _helper="$_dir/StomoBypassList.smali"

    _desejado=$(for _p in $BYPASS_PACKAGES; do printf '%s\n' "$_p"; done | sort)

    if [ -f "$_helper" ]; then
        _existente=$(awk '
            /^\.method public static contains\(Ljava\/lang\/String;\)Z/ { f = 1; next }
            f && /^\.end method/ { exit }
            f && /const-string v[0-9]+, "/ {
                s = $0
                sub(/.*const-string v[0-9]+, "/, "", s)
                sub(/".*/, "", s)
                print s
            }
        ' "$_helper" | sort)
        if [ "$_existente" = "$_desejado" ]; then
            return 1
        fi
    fi

    gera_bypass_helper > "$_helper.novo"
    mv -f "$_helper.novo" "$_helper"
    marcar_dir "$(dir_de "$_helper")"
    return 0
}

# _inject_direct arquivo assinatura_metodo registradores retorno rotulo
_inject_direct() {
    _f="$1"; _msig="$2"; _regs="$3"; _retlit="$4"; _label="$5"
    grep -q "$_msig" "$_f" 2>/dev/null || return 1
    awk -v msig="$_msig" -v regs="$_regs" -v retlit="$_retlit" -v label="$_label" "$AWK_INJECT_DIRECT" "$_f" > "$_f.tmp"
    _rc=$?
    case "$_rc" in
        10) mv -f "$_f.tmp" "$_f"; marcar_dir "$(dir_de "$_f")"; J_PATCHED=$((J_PATCHED + 1))
            echo "   [OK] ${_f##*/} :: $_label() - bypass injetado" ;;
        11) rm -f "$_f.tmp"; J_ALREADY=$((J_ALREADY + 1))
            echo "   [==] ${_f##*/} :: $_label() - bypass ja estava injetado" ;;
        *)  rm -f "$_f.tmp"
            echo "   [--] $_label() nao encontrado em ${_f##*/} - bypass NAO aplicado."
            return 1 ;;
    esac
    return 0
}

# _inject_uid arquivo assinatura_metodo classe_propria retorno rotulo
_inject_uid() {
    _f="$1"; _msig="$2"; _selfclass="$3"; _retlit="$4"; _label="$5"
    grep -q "$_msig" "$_f" 2>/dev/null || return 1
    awk -v msig="$_msig" -v selfclass="$_selfclass" -v retlit="$_retlit" -v label="$_label" "$AWK_INJECT_UID" "$_f" > "$_f.tmp"
    _rc=$?
    case "$_rc" in
        10) mv -f "$_f.tmp" "$_f"; marcar_dir "$(dir_de "$_f")"; J_PATCHED=$((J_PATCHED + 1))
            echo "   [OK] ${_f##*/} :: $_label() - bypass por UID injetado" ;;
        11) rm -f "$_f.tmp"; J_ALREADY=$((J_ALREADY + 1))
            echo "   [==] ${_f##*/} :: $_label() - bypass por UID ja estava injetado" ;;
        *)  rm -f "$_f.tmp"
            echo "   [--] $_label() nao encontrado em ${_f##*/} - bypass por UID NAO aplicado."
            return 1 ;;
    esac
    return 0
}

# _inject_prepare_sig arquivo
# Injeta o bypass AUTOMATICO (sem lista de pacotes - ver PATCH_REINSTALL_SIG_AUTO)
# dentro do metodo de InstallPackageHelper que contem a mensagem "New package
# has a different signature" (preparePackage no A16/A17, preparePackageLI no
# A15 - ver nota em AWK_INJECT_PREPARE_SIG). So' entra em vigor para apps que
# NAO sao de sistema E NAO tem sharedUserId (checado em bytecode, via
# PackageSetting.isSystem()/hasSharedUser() do proprio app ja instalado).
_inject_prepare_sig() {
    _f="$1"
    grep -qF "New package has a different signature" "$_f" 2>/dev/null || return 1
    awk -v errstr="New package has a different signature" "$AWK_INJECT_PREPARE_SIG" "$_f" > "$_f.tmp"
    _rc=$?
    case "$_rc" in
        10) mv -f "$_f.tmp" "$_f"; marcar_dir "$(dir_de "$_f")"; J_PATCHED=$((J_PATCHED + 1))
            echo "   [OK] ${_f##*/} :: preparePackage()/preparePackageLI() - bypass automatico de assinatura" \
                 "(reinstalacao, apps nao-sistema/sem sharedUserId) injetado" ;;
        11) rm -f "$_f.tmp"; J_ALREADY=$((J_ALREADY + 1))
            echo "   [==] ${_f##*/} :: preparePackage()/preparePackageLI() - bypass automatico de assinatura" \
                 "ja estava injetado" ;;
        *)  rm -f "$_f.tmp"
            echo "   [--] preparePackage()/preparePackageLI() - estrutura esperada (checkCapability/hasAncestorOrSelf"
            echo "        + mensagem 'different signature') nao encontrada em ${_f##*/} - bypass NAO aplicado nesta ROM."
            return 1 ;;
    esac
    return 0
}

# inject_runtime_bypass
# Localiza ComputerEngine.smali, PackageManagerServiceUtils.smali e
# InstallPackageHelper.smali (ja indexados em $IDX_ALL), monta/atualiza a
# classe auxiliar StomoBypassList, e injeta os pontos de bypass. Se a lista
# de pacotes mudou mas os pontos de
# injecao ja estavam todos marcados como "ja aplicado", forca a regravacao do
# jar mesmo assim - senao a lista nova nunca entraria em vigor. (So' chamado
# para services.jar.)
inject_runtime_bypass() {
    _ce=$(grep "	/com/android/server/pm/ComputerEngine\.smali$" "$IDX_ALL" 2>/dev/null | head -n1 | cut -f1)
    _pmu=$(grep "	/com/android/server/pm/PackageManagerServiceUtils\.smali$" "$IDX_ALL" 2>/dev/null | head -n1 | cut -f1)
    _iph=$(grep "	/com/android/server/pm/InstallPackageHelper\.smali$" "$IDX_ALL" 2>/dev/null | head -n1 | cut -f1)

    if [ -z "$_ce" ] && [ -z "$_pmu" ] && [ -z "$_iph" ]; then
        echo "   [--] ComputerEngine.smali / PackageManagerServiceUtils.smali / InstallPackageHelper.smali nao encontrados - bypass de runtime NAO aplicado nesta ROM."
        return 1
    fi

    _npkgs=$(conta_lista "$BYPASS_PACKAGES")
    monta_bypass_helper
    _helper_rc=$?
    case "$_helper_rc" in
        0) echo "   [OK] StomoBypassList.smali gravada/atualizada ($_npkgs pacote(s) na lista embutida)" ;;
        1) echo "   [==] StomoBypassList.smali - lista embutida sem alteracoes ($_npkgs pacote(s))" ;;
        2) echo "   [--] Nao foi possivel localizar onde colocar StomoBypassList.smali." ;;
    esac

    _antes=$J_PATCHED

    if [ -n "$_ce" ]; then
        _inject_direct "$_ce" " checkSignatures(Ljava/lang/String;Ljava/lang/String;I)I" "p1 p2" "0x0" "checkSignatures"
        _inject_uid    "$_ce" " checkUidSignatures(II)I" "com/android/server/pm/ComputerEngine" "0x0" "checkUidSignatures"
    else
        echo "   [--] ComputerEngine.smali nao encontrado - checkSignatures/checkUidSignatures NAO cobertos nesta ROM."
    fi

    if [ -n "$_pmu" ]; then
        _inject_direct "$_pmu" " canJoinSharedUserId(Ljava/lang/String;Landroid/content/pm/SigningDetails;Lcom/android/server/pm/SharedUserSetting;I)Z" "p0" "0x1" "canJoinSharedUserId"
        # matchSignatureInSystem NAO entra aqui: ja' e' coberto, sem excecao, pelo
        # apply_patch "matchSignatureInSystem" dentro de PATCH_ASSINATURA (mesma
        # categoria de verifySignatures/doesSignatureMatchForPermissions). Injetar
        # o bypass escopado NO MESMO metodo que ja' foi tornado incondicional
        # criava um conflito real: o body-replace desfazia o prepend do injetor
        # (e vice-versa) a cada execucao, nunca estabilizando - confirmado com
        # rebuild real neste ambiente antes de ser corrigido.
    else
        echo "   [--] PackageManagerServiceUtils.smali nao encontrado - canJoinSharedUserId NAO coberto nesta ROM."
    fi

    if [ "$PATCH_REINSTALL_SIG_AUTO" = "1" ]; then
        if [ -n "$_iph" ]; then
            _inject_prepare_sig "$_iph"
        else
            echo "   [--] InstallPackageHelper.smali nao encontrado - preparePackage()/preparePackageLI() NAO coberto nesta ROM."
        fi
    else
        echo "   [--] PATCH_REINSTALL_SIG_AUTO=0 - preparePackage()/preparePackageLI() NAO tocado (desligado na config)."
    fi

    # Lista mudou (helper_rc=0) mas nenhum ponto de injecao novo foi contado
    # (todos ja estavam com o marcador) -> forca regravacao do jar.
    if [ "$_helper_rc" = "0" ] && [ "$J_PATCHED" = "$_antes" ]; then
        J_PATCHED=$((J_PATCHED + 1))
        echo "   [OK] lista de pacotes alterada - jar sera' regravado para a nova lista valer"
    fi
    return 0
}

# ---- Games Spoof v7: geracao das classes e helpers de dex ----

# gerar_smali_games_spoof
# Grava em $WORK os smali das duas classes do Games Spoof.
gerar_smali_games_spoof() {
    cat > "$WORK/novo_GamesPropsUtils.smali" <<'SMALI_UTILS_EOF'
.class public final Lcom/android/internal/util/GamesPropsUtils;
.super Ljava/lang/Object;


# direct methods
.method private constructor <init>()V
    .locals 0

    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method

# Games Spoof v7: delegates Context + packageName to GamesPropsConfig:
# 1) Settings.Global ("stomo_games_spoof_live_prop")
# 2) ContentProvider ("content://com.android.stomo.spoofer.provider", "getPropsForPackage")
# 3) Fallback to /product/etc/assets/games_spoof.prop
# Any error is swallowed so app startup never breaks.
.method public static setProps(Landroid/content/Context;)V
    .locals 2

    if-eqz p0, :cond_end

    invoke-virtual {p0}, Landroid/content/Context;->getPackageName()Ljava/lang/String;

    move-result-object v0

    if-eqz v0, :cond_end

    :try_start_0
    invoke-static {p0, v0}, Lcom/android/internal/util/GamesPropsConfig;->apply(Landroid/content/Context;Ljava/lang/String;)Z
    :try_end_0
    .catch Ljava/lang/Throwable; {:try_start_0 .. :try_end_0} :catch_0

    :cond_end
    :goto_end
    return-void

    :catch_0
    move-exception v1

    goto :goto_end
.end method
SMALI_UTILS_EOF

    cat > "$WORK/novo_GamesPropsConfig.smali" <<'SMALI_CONFIG_EOF'
.class public final Lcom/android/internal/util/GamesPropsConfig;
.super Ljava/lang/Object;


# static fields
.field private static final CFG:Ljava/lang/String; = "/product/etc/assets/games_spoof.prop"

.field private static final GLOBAL_KEY:Ljava/lang/String; = "stomo_games_spoof_live_prop"

.field private static final PROVIDER_METHOD:Ljava/lang/String; = "getPropsForPackage"

.field private static final PROVIDER_PKG:Ljava/lang/String; = "com.android.stomo.spoofer"

.field private static final PROVIDER_URI:Ljava/lang/String; = "content://com.android.stomo.spoofer.provider"

.field private static final TAG:Ljava/lang/String; = "GamesProps"


# direct methods
.method private constructor <init>()V
    .locals 0

    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method

# Games Spoof v7 entry point with Context:
# 1) Settings.Global ("stomo_games_spoof_live_prop"): if non-blank, authoritative.
# 2) ContentProvider ("content://com.android.stomo.spoofer.provider"):
#    skipped for com.android.stomo.spoofer itself and isolated processes.
#    If a non-null Bundle is returned, it is authoritative (even when matched=false).
# 3) Fallback to /product/etc/assets/games_spoof.prop.
# Writes optional live execution telemetry to Settings.Global (fails silently
# when the target process lacks WRITE_SECURE_SETTINGS).
.method public static apply(Landroid/content/Context;Ljava/lang/String;)Z
    .locals 3

    const/4 v0, 0x0

    if-nez p1, :cond_pkg_ok

    return v0

    :cond_pkg_ok
    if-eqz p0, :cond_try_file

    # 1) Settings.Global (instant in-memory cache; authoritative when non-blank)
    invoke-static {p0}, Lcom/android/internal/util/GamesPropsConfig;->loadFromGlobal(Landroid/content/Context;)Ljava/util/HashMap;

    move-result-object v1

    if-eqz v1, :cond_try_provider

    const-string v2, "settings_global"

    invoke-static {v1, p1, p0, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyFromMap(Ljava/util/HashMap;Ljava/lang/String;Landroid/content/Context;Ljava/lang/String;)Z

    const/4 v0, 0x1

    return v0

    # 2) ContentProvider IPC (skipped for self and isolated processes)
    :cond_try_provider
    invoke-static {p0, p1}, Lcom/android/internal/util/GamesPropsConfig;->tryApplyFromProvider(Landroid/content/Context;Ljava/lang/String;)Z

    move-result v1

    if-eqz v1, :cond_try_file

    const/4 v0, 0x1

    return v0

    # 3) Fallback to static /product/etc/assets/games_spoof.prop
    :cond_try_file
    invoke-static {}, Lcom/android/internal/util/GamesPropsConfig;->load()Ljava/util/HashMap;

    move-result-object v1

    if-nez v1, :cond_file_loaded

    const/4 v0, 0x0

    return v0

    :cond_file_loaded
    const-string v2, "product_prop"

    invoke-static {v1, p1, p0, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyFromMap(Ljava/util/HashMap;Ljava/lang/String;Landroid/content/Context;Ljava/lang/String;)Z

    const/4 v0, 0x1

    return v0
.end method

# Legacy overload: reads /product/etc/assets/games_spoof.prop directly.
.method public static apply(Ljava/lang/String;)Z
    .locals 2

    invoke-static {}, Lcom/android/internal/util/GamesPropsConfig;->load()Ljava/util/HashMap;

    move-result-object v0

    if-nez v0, :cond_loaded

    const/4 v0, 0x0

    return v0

    :cond_loaded
    const/4 v1, 0x0

    invoke-static {v0, p0, v1, v1}, Lcom/android/internal/util/GamesPropsConfig;->applyFromMap(Ljava/util/HashMap;Ljava/lang/String;Landroid/content/Context;Ljava/lang/String;)Z

    const/4 v0, 0x1

    return v0
.end method

# Applies profile resolved from a parsed .prop HashMap and optionally records telemetry.
.method private static applyFromMap(Ljava/util/HashMap;Ljava/lang/String;Landroid/content/Context;Ljava/lang/String;)Z
    .locals 7

    if-nez p1, :cond_ok

    const/4 v0, 0x0

    return v0

    :cond_ok
    move-object v5, p1

    invoke-virtual {p1}, Ljava/lang/String;->toLowerCase()Ljava/lang/String;

    move-result-object p1

    const-string v1, "map."

    invoke-virtual {v1, p1}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v1

    invoke-virtual {p0, v1}, Ljava/util/HashMap;->get(Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v1

    if-nez v1, :cond_hasprof

    const/4 v0, 0x1

    return v0

    :cond_hasprof
    check-cast v1, Ljava/lang/String;

    move-object v6, v1

    const-string v2, "GamesProps"

    const-string v3, " -> "

    invoke-virtual {p1, v3}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v3

    invoke-virtual {v3, v1}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v3

    invoke-static {v2, v3}, Landroid/util/Log;->i(Ljava/lang/String;Ljava/lang/String;)I

    const-string v2, "profile."

    invoke-virtual {v2, v1}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v2

    const-string v3, "."

    invoke-virtual {v2, v3}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v1

    const-class v4, Landroid/os/Build;

    const-string v2, "MANUFACTURER"

    const-string v3, "manufacturer"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v2, "BRAND"

    const-string v3, "brand"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v2, "DEVICE"

    const-string v3, "device"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v2, "MODEL"

    const-string v3, "model"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v2, "PRODUCT"

    const-string v3, "name"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v3, "product"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v2, "BOARD"

    const-string v3, "board"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v2, "FINGERPRINT"

    const-string v3, "fingerprint"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v2, "ID"

    const-string v3, "id"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v3, "build_id"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v2, "TYPE"

    const-string v3, "type"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v2, "TAGS"

    const-string v3, "tags"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-class v4, Landroid/os/Build$VERSION;

    const-string v2, "SECURITY_PATCH"

    const-string v3, "security_patch"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v2, "RELEASE"

    const-string v3, "release"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v2, "RELEASE_OR_CODENAME"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v2, "INCREMENTAL"

    const-string v3, "incremental"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v2, "DEVICE_INITIAL_SDK_INT"

    const-string v3, "device_initial_sdk_int"

    invoke-static {p0, v1, v4, v2, v3}, Lcom/android/internal/util/GamesPropsConfig;->applyIntKey(Ljava/util/HashMap;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    invoke-static {p2, p3, v5, v6}, Lcom/android/internal/util/GamesPropsConfig;->recordTelemetry(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V

    const/4 v0, 0x1

    return v0
.end method

# Queries Stomo Spoof ContentProvider safely.
# Returns true when the provider responded authoritatively (even matched=false),
# false when skipped (self/isolated) or unavailable/error (caller falls back to file).
.method private static tryApplyFromProvider(Landroid/content/Context;Ljava/lang/String;)Z
    .locals 5

    const/4 v0, 0x0

    const-string v1, "com.android.stomo.spoofer"

    invoke-virtual {v1, p1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v1

    if-eqz v1, :cond_check_isolated

    return v0

    :cond_check_isolated
    invoke-static {}, Lcom/android/internal/util/GamesPropsConfig;->isIsolatedProcess()Z

    move-result v1

    if-eqz v1, :cond_query

    return v0

    :cond_query
    :try_start_0
    invoke-virtual {p0}, Landroid/content/Context;->getContentResolver()Landroid/content/ContentResolver;

    move-result-object v1

    if-nez v1, :cond_has_cr

    return v0

    :cond_has_cr
    const-string v2, "content://com.android.stomo.spoofer.provider"

    invoke-static {v2}, Landroid/net/Uri;->parse(Ljava/lang/String;)Landroid/net/Uri;

    move-result-object v2

    const-string v3, "getPropsForPackage"

    const/4 v4, 0x0

    invoke-virtual {v1, v2, v3, p1, v4}, Landroid/content/ContentResolver;->call(Landroid/net/Uri;Ljava/lang/String;Ljava/lang/String;Landroid/os/Bundle;)Landroid/os/Bundle;

    move-result-object v1

    if-nez v1, :cond_has_bundle

    return v0

    :cond_has_bundle
    const-string v2, "matched"

    invoke-virtual {v1, v2, v0}, Landroid/os/Bundle;->getBoolean(Ljava/lang/String;Z)Z

    move-result v2

    if-eqz v2, :cond_authoritative

    invoke-static {p0, p1, v1}, Lcom/android/internal/util/GamesPropsConfig;->applyBundle(Landroid/content/Context;Ljava/lang/String;Landroid/os/Bundle;)V

    :cond_authoritative
    const/4 v0, 0x1
    :try_end_0
    .catch Ljava/lang/Throwable; {:try_start_0 .. :try_end_0} :catch_0

    return v0

    :catch_0
    move-exception v1

    return v0
.end method

# True for normal isolated (99000..99999) and app-zygote isolated (90000..98999) UIDs.
.method private static isIsolatedProcess()Z
    .locals 2

    :try_start_0
    invoke-static {}, Landroid/os/Process;->myUid()I

    move-result v0

    const v1, 0x186a0

    rem-int/2addr v0, v1

    const v1, 0x15f90

    if-lt v0, v1, :cond_false

    const v1, 0x1869f

    if-gt v0, v1, :cond_false

    const/4 v0, 0x1
    :try_end_0
    .catch Ljava/lang/Throwable; {:try_start_0 .. :try_end_0} :catch_0

    return v0

    :catch_0
    move-exception v0

    :cond_false
    const/4 v0, 0x0

    return v0
.end method

# Applies Build.* and Build$VERSION.* fields from a Stomo Spoof provider Bundle
# and optionally records live execution telemetry into Settings.Global.
.method private static applyBundle(Landroid/content/Context;Ljava/lang/String;Landroid/os/Bundle;)V
    .locals 5

    const-string v0, "profile"

    invoke-virtual {p2, v0}, Landroid/os/Bundle;->getString(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v4

    if-eqz v4, :cond_skip_log

    invoke-virtual {v4}, Ljava/lang/String;->isEmpty()Z

    move-result v1

    if-nez v1, :cond_skip_log

    const-string v1, "GamesProps"

    const-string v2, " -> "

    invoke-virtual {p1, v2}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v2

    invoke-virtual {v2, v4}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v2

    const-string v3, " (provider)"

    invoke-virtual {v2, v3}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v2

    invoke-static {v1, v2}, Landroid/util/Log;->i(Ljava/lang/String;Ljava/lang/String;)I

    :cond_skip_log
    const-class v0, Landroid/os/Build;

    const-string v1, "MANUFACTURER"

    const-string v2, "manufacturer"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v1, "BRAND"

    const-string v2, "brand"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v1, "DEVICE"

    const-string v2, "device"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v1, "MODEL"

    const-string v2, "model"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v1, "PRODUCT"

    const-string v2, "name"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v2, "product"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v1, "BOARD"

    const-string v2, "board"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v1, "FINGERPRINT"

    const-string v2, "fingerprint"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v1, "ID"

    const-string v2, "id"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v2, "build_id"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v1, "TYPE"

    const-string v2, "type"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v1, "TAGS"

    const-string v2, "tags"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-class v0, Landroid/os/Build$VERSION;

    const-string v1, "SECURITY_PATCH"

    const-string v2, "security_patch"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v1, "RELEASE"

    const-string v2, "release"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v1, "RELEASE_OR_CODENAME"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v1, "INCREMENTAL"

    const-string v2, "incremental"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v1, "DEVICE_INITIAL_SDK_INT"

    const-string v2, "device_initial_sdk_int"

    invoke-static {p2, v0, v1, v2}, Lcom/android/internal/util/GamesPropsConfig;->applyIntBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    const-string v0, "content_provider"

    invoke-static {p0, v0, p1, v4}, Lcom/android/internal/util/GamesPropsConfig;->recordTelemetry(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V

    return-void
.end method

# Records optional live execution telemetry into Settings.Global so the
# Stomo Spoof app ("Provedor" tab) can confirm framework.jar execution and source.
# Fails silently on unprivileged processes lacking WRITE_SECURE_SETTINGS.
.method private static recordTelemetry(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V
    .locals 3

    if-eqz p0, :cond_end

    if-eqz p1, :cond_end

    if-eqz p2, :cond_end

    if-eqz p3, :cond_end

    invoke-virtual {p3}, Ljava/lang/String;->isEmpty()Z

    move-result v0

    if-eqz v0, :cond_do

    return-void

    :cond_do
    :try_start_0
    invoke-virtual {p0}, Landroid/content/Context;->getContentResolver()Landroid/content/ContentResolver;

    move-result-object v0

    if-nez v0, :cond_has_cr

    return-void

    :cond_has_cr
    const-string v1, "stomo_games_spoof_fw_status"

    const-string v2, "active"

    invoke-static {v0, v1, v2}, Landroid/provider/Settings$Global;->putString(Landroid/content/ContentResolver;Ljava/lang/String;Ljava/lang/String;)Z

    const-string v1, "stomo_games_spoof_fw_source"

    invoke-static {v0, v1, p1}, Landroid/provider/Settings$Global;->putString(Landroid/content/ContentResolver;Ljava/lang/String;Ljava/lang/String;)Z

    const-string v1, "stomo_games_spoof_fw_last_pkg"

    invoke-static {v0, v1, p2}, Landroid/provider/Settings$Global;->putString(Landroid/content/ContentResolver;Ljava/lang/String;Ljava/lang/String;)Z

    const-string v1, "stomo_games_spoof_fw_last_profile"

    invoke-static {v0, v1, p3}, Landroid/provider/Settings$Global;->putString(Landroid/content/ContentResolver;Ljava/lang/String;Ljava/lang/String;)Z

    invoke-static {}, Ljava/lang/System;->currentTimeMillis()J

    move-result-wide v1

    invoke-static {v1, v2}, Ljava/lang/String;->valueOf(J)Ljava/lang/String;

    move-result-object v1

    const-string v2, "stomo_games_spoof_fw_last_ts"

    invoke-static {v0, v2, v1}, Landroid/provider/Settings$Global;->putString(Landroid/content/ContentResolver;Ljava/lang/String;Ljava/lang/String;)Z
    :try_end_0
    .catch Ljava/lang/Throwable; {:try_start_0 .. :try_end_0} :catch_0

    goto :cond_end

    :catch_0
    move-exception v0

    :cond_end
    return-void
.end method

# bundle.getString(key) -> <cls>.<field>, ignoring null/empty values
.method private static applyBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    .locals 2

    invoke-virtual {p0, p3}, Landroid/os/Bundle;->getString(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v0

    if-eqz v0, :cond_end

    invoke-virtual {v0}, Ljava/lang/String;->isEmpty()Z

    move-result v1

    if-nez v1, :cond_end

    invoke-static {p1, p2, v0}, Lcom/android/internal/util/GamesPropsConfig;->setField(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    :cond_end
    return-void
.end method

# Same as applyBundleKey, for int fields (DEVICE_INITIAL_SDK_INT).
.method private static applyIntBundleKey(Landroid/os/Bundle;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V
    .locals 2

    invoke-virtual {p0, p3}, Landroid/os/Bundle;->getString(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v0

    if-eqz v0, :cond_end

    invoke-virtual {v0}, Ljava/lang/String;->isEmpty()Z

    move-result v1

    if-nez v1, :cond_end

    invoke-static {p1, p2, v0}, Lcom/android/internal/util/GamesPropsConfig;->setIntField(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)V

    :cond_end
    return-void
.end method

# cfg.get(prefix + prop) -> <cls>.<field>, ignoring missing/empty values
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

# Same as applyKey, for int fields (DEVICE_INITIAL_SDK_INT).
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

# Strips ro.product. / ro.build.version. / ro.build. so dump lines can be pasted as-is
.method private static normKey(Ljava/lang/String;)Ljava/lang/String;
    .locals 2

    const-string v0, "ro.product."

    invoke-virtual {p0, v0}, Ljava/lang/String;->startsWith(Ljava/lang/String;)Z

    move-result v1

    if-nez v1, :cond_strip

    const-string v0, "ro.build.version."

    invoke-virtual {p0, v0}, Ljava/lang/String;->startsWith(Ljava/lang/String;)Z

    move-result v1

    if-nez v1, :cond_strip

    const-string v0, "ro.build."

    invoke-virtual {p0, v0}, Ljava/lang/String;->startsWith(Ljava/lang/String;)Z

    move-result v1

    if-nez v1, :cond_strip

    return-object p0

    :cond_strip
    invoke-virtual {v0}, Ljava/lang/String;->length()I

    move-result v1

    invoke-virtual {p0, v1}, Ljava/lang/String;->substring(I)Ljava/lang/String;

    move-result-object v0

    return-object v0
.end method

# Reads dynamic live .prop payload from Settings.Global ("stomo_games_spoof_live_prop").
.method private static loadFromGlobal(Landroid/content/Context;)Ljava/util/HashMap;
    .locals 2

    const/4 v0, 0x0

    :try_start_0
    invoke-virtual {p0}, Landroid/content/Context;->getContentResolver()Landroid/content/ContentResolver;

    move-result-object v1

    if-nez v1, :cond_has_cr

    return-object v0

    :cond_has_cr
    const-string p0, "stomo_games_spoof_live_prop"

    invoke-static {v1, p0}, Landroid/provider/Settings$Global;->getString(Landroid/content/ContentResolver;Ljava/lang/String;)Ljava/lang/String;

    move-result-object v1

    if-eqz v1, :cond_empty

    invoke-virtual {v1}, Ljava/lang/String;->trim()Ljava/lang/String;

    move-result-object v1

    invoke-virtual {v1}, Ljava/lang/String;->isEmpty()Z

    move-result p0

    if-nez p0, :cond_empty

    invoke-static {v1}, Lcom/android/internal/util/GamesPropsConfig;->loadFromString(Ljava/lang/String;)Ljava/util/HashMap;

    move-result-object v0
    :try_end_0
    .catch Ljava/lang/Throwable; {:try_start_0 .. :try_end_0} :catch_0

    return-object v0

    :cond_empty
    return-object v0

    :catch_0
    move-exception v1

    return-object v0
.end method

# Parses a .prop String using the shared parseReader() helper.
.method private static loadFromString(Ljava/lang/String;)Ljava/util/HashMap;
    .locals 2

    :try_start_0
    new-instance v0, Ljava/io/StringReader;

    invoke-direct {v0, p0}, Ljava/io/StringReader;-><init>(Ljava/lang/String;)V

    new-instance v1, Ljava/io/BufferedReader;

    invoke-direct {v1, v0}, Ljava/io/BufferedReader;-><init>(Ljava/io/Reader;)V

    invoke-static {v1}, Lcom/android/internal/util/GamesPropsConfig;->parseReader(Ljava/io/BufferedReader;)Ljava/util/HashMap;

    move-result-object v0
    :try_end_0
    .catch Ljava/lang/Throwable; {:try_start_0 .. :try_end_0} :catch_0

    return-object v0

    :catch_0
    move-exception v0

    const-string v1, "GamesProps"

    invoke-virtual {v0}, Ljava/lang/Throwable;->toString()Ljava/lang/String;

    move-result-object v0

    invoke-static {v1, v0}, Landroid/util/Log;->w(Ljava/lang/String;Ljava/lang/String;)I

    const/4 v0, 0x0

    return-object v0
.end method

# Reads /product/etc/assets/games_spoof.prop using the shared parseReader() helper.
.method private static load()Ljava/util/HashMap;
    .locals 3

    new-instance v0, Ljava/io/File;

    const-string v1, "/product/etc/assets/games_spoof.prop"

    invoke-direct {v0, v1}, Ljava/io/File;-><init>(Ljava/lang/String;)V

    invoke-virtual {v0}, Ljava/io/File;->isFile()Z

    move-result v1

    if-nez v1, :cond_file

    const/4 v0, 0x0

    return-object v0

    :cond_file
    :try_start_0
    new-instance v1, Ljava/io/FileReader;

    invoke-direct {v1, v0}, Ljava/io/FileReader;-><init>(Ljava/io/File;)V

    new-instance v2, Ljava/io/BufferedReader;

    invoke-direct {v2, v1}, Ljava/io/BufferedReader;-><init>(Ljava/io/Reader;)V

    invoke-static {v2}, Lcom/android/internal/util/GamesPropsConfig;->parseReader(Ljava/io/BufferedReader;)Ljava/util/HashMap;

    move-result-object v0
    :try_end_0
    .catch Ljava/lang/Throwable; {:try_start_0 .. :try_end_0} :catch_0

    return-object v0

    :catch_0
    move-exception v0

    const-string v1, "GamesProps"

    invoke-virtual {v0}, Ljava/lang/Throwable;->toString()Ljava/lang/String;

    move-result-object v0

    invoke-static {v1, v0}, Landroid/util/Log;->w(Ljava/lang/String;Ljava/lang/String;)I

    const/4 v0, 0x0

    return-object v0
.end method

# Parses any BufferedReader (.prop) into a flat map: "<section>.<key>" -> value.
# ([map] case-insensitive -> "map.<pkg>"; [profile.<id>] preserves <id> casing).
.method private static parseReader(Ljava/io/BufferedReader;)Ljava/util/HashMap;
    .locals 7

    new-instance v0, Ljava/util/HashMap;

    invoke-direct {v0}, Ljava/util/HashMap;-><init>()V

    const-string v1, ""

    :goto_read
    invoke-virtual {p0}, Ljava/io/BufferedReader;->readLine()Ljava/lang/String;

    move-result-object v2

    if-eqz v2, :cond_done

    invoke-virtual {v2}, Ljava/lang/String;->length()I

    move-result v3

    if-eqz v3, :goto_read

    const/4 v4, 0x0

    invoke-virtual {v2, v4}, Ljava/lang/String;->charAt(I)C

    move-result v4

    const v5, 0xfeff

    if-ne v4, v5, :cond_nobom

    const/4 v4, 0x1

    invoke-virtual {v2, v4}, Ljava/lang/String;->substring(I)Ljava/lang/String;

    move-result-object v2

    :cond_nobom
    invoke-virtual {v2}, Ljava/lang/String;->trim()Ljava/lang/String;

    move-result-object v2

    invoke-virtual {v2}, Ljava/lang/String;->isEmpty()Z

    move-result v3

    if-nez v3, :goto_read

    const/4 v3, 0x0

    invoke-virtual {v2, v3}, Ljava/lang/String;->charAt(I)C

    move-result v3

    const/16 v4, 0x23

    if-eq v3, v4, :goto_read

    const/16 v4, 0x5b

    if-ne v3, v4, :cond_kv

    const-string v3, "]"

    invoke-virtual {v2, v3}, Ljava/lang/String;->endsWith(Ljava/lang/String;)Z

    move-result v3

    if-eqz v3, :goto_read

    invoke-virtual {v2}, Ljava/lang/String;->length()I

    move-result v3

    add-int/lit8 v3, v3, -0x1

    const/4 v4, 0x1

    invoke-virtual {v2, v4, v3}, Ljava/lang/String;->substring(II)Ljava/lang/String;

    move-result-object v1

    invoke-virtual {v1}, Ljava/lang/String;->trim()Ljava/lang/String;

    move-result-object v1

    const-string v3, "map"

    invoke-virtual {v3, v1}, Ljava/lang/String;->equalsIgnoreCase(Ljava/lang/String;)Z

    move-result v4

    if-eqz v4, :goto_read

    move-object v1, v3

    goto :goto_read

    :cond_kv
    const/16 v3, 0x3d

    invoke-virtual {v2, v3}, Ljava/lang/String;->indexOf(I)I

    move-result v3

    if-lez v3, :goto_read

    const/4 v4, 0x0

    invoke-virtual {v2, v4, v3}, Ljava/lang/String;->substring(II)Ljava/lang/String;

    move-result-object v4

    invoke-virtual {v4}, Ljava/lang/String;->trim()Ljava/lang/String;

    move-result-object v4

    add-int/lit8 v3, v3, 0x1

    invoke-virtual {v2, v3}, Ljava/lang/String;->substring(I)Ljava/lang/String;

    move-result-object v5

    invoke-virtual {v5}, Ljava/lang/String;->trim()Ljava/lang/String;

    move-result-object v5

    invoke-static {v4}, Lcom/android/internal/util/GamesPropsConfig;->normKey(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v4

    invoke-virtual {v4}, Ljava/lang/String;->toLowerCase()Ljava/lang/String;

    move-result-object v4

    const-string v3, "."

    invoke-virtual {v1, v3}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v3

    invoke-virtual {v3, v4}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v3

    invoke-virtual {v0, v3, v5}, Ljava/util/HashMap;->put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;

    goto :goto_read

    :cond_done
    invoke-virtual {p0}, Ljava/io/BufferedReader;->close()V

    return-object v0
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
SMALI_CONFIG_EOF
}

# escolher_dex_destino jar
# Imprime o menor classes*.dex do jar: e onde as classes novas entram sem risco de
# estourar o limite de 65536 metodos por dex.
escolher_dex_destino() {
    unzip -l "$1" 2>/dev/null | awk '
        $NF ~ /^classes[0-9]*\.dex$/ {
            if (nome == "" || ($1 + 0) < (min + 0)) { min = $1; nome = $NF }
        }
        END { print nome }'
}

# dex_para_dir classesN.dex -> smali / smali_classesN
dex_para_dir() {
    _n="${1#classes}"
    _n="${_n%.dex}"
    if [ -z "$_n" ]; then echo "smali"; else echo "smali_classes$_n"; fi
}

# aplicar_games_spoof
# Aplica (ou detecta que ja esta aplicado) o hook + as duas classes do
# Games Spoof v7 dentro da arvore $WORK/jar ja descompilada (framework.jar).
# Em erro fatal devolve 1 - quem chama deve abortar o jar inteiro.
aplicar_games_spoof() {
    [ "$PATCH_GAMES_SPOOF" = "1" ] || return 0

    _instr=$(find "$WORK/jar" -type f -path "*/android/app/Instrumentation.smali" 2>/dev/null | head -n 1)
    if [ -z "$_instr" ]; then
        echo "   [--] android/app/Instrumentation.smali nao encontrado - Games Spoof NAO aplicado nesta ROM."
        return 0
    fi
    GS_INSTR_DIR=$(dir_de "$_instr")

    _utils_atual=$(find "$WORK/jar" -type f -path "*/com/android/internal/util/GamesPropsUtils.smali" 2>/dev/null | head -n 1)
    _config_atual=$(find "$WORK/jar" -type f -path "*/com/android/internal/util/GamesPropsConfig.smali" 2>/dev/null | head -n 1)

    _hook_ok=0
    grep -q "GamesPropsUtils;->setProps" "$_instr" && _hook_ok=1

    _utils_ok=0
    if [ -n "$_utils_atual" ] \
       && grep -q "GamesPropsConfig;->apply(Landroid/content/Context;Ljava/lang/String;)Z" "$_utils_atual" \
       && ! grep -q "legacyProps" "$_utils_atual" \
       && ! grep -q "applyRedMagic11Pro" "$_utils_atual"; then
        _utils_ok=1
    fi
    _config_ok=0
    # A v5 corrigida tem toLowerCase em DOIS lugares: no load() (chave) e no
    # apply() (nome do pacote, p/ casar jogos com maiuscula no nome). A v5 antiga
    # so' tinha 1. Exigir >=2 forca a substituicao de um config v5 sem a correcao.
    if [ -n "$_config_atual" ] \
       && grep -q "RELEASE_OR_CODENAME" "$_config_atual" \
       && grep -q "build_id" "$_config_atual" \
       && grep -q "DEVICE_INITIAL_SDK_INT" "$_config_atual" \
       && grep -q "/product/etc/assets/games_spoof.prop" "$_config_atual" \
       && grep -q "stomo_games_spoof_live_prop" "$_config_atual" \
       && grep -q "com.android.stomo.spoofer.provider" "$_config_atual" \
       && grep -q "stomo_games_spoof_fw_status" "$_config_atual" \
       && grep -q "stomo_games_spoof_fw_source" "$_config_atual" \
       && grep -q "stomo_games_spoof_fw_last_ts" "$_config_atual" \
       && grep -q "recordTelemetry" "$_config_atual" \
       && [ "$(grep -c 'toLowerCase' "$_config_atual")" -ge 2 ]; then
        _config_ok=1
    fi

    echo "   [i] Games Spoof - hook no Instrumentation ($GS_INSTR_DIR): $([ "$_hook_ok" = 1 ] && echo presente || echo ausente)"
    if [ -n "$_utils_atual" ]; then
        echo "   [i] Games Spoof - GamesPropsUtils: $(dir_de "$_utils_atual") - $([ "$_utils_ok" = 1 ] && echo 'v7' || echo 'versao antiga (sera substituida)')"
    else
        echo "   [i] Games Spoof - GamesPropsUtils: ausente"
    fi
    if [ -n "$_config_atual" ]; then
        echo "   [i] Games Spoof - GamesPropsConfig: $(dir_de "$_config_atual") - $([ "$_config_ok" = 1 ] && echo 'v7' || echo 'v6 ou mais antiga (sera substituida - telemetria Settings.Global + ContentProvider + fallback .prop)')"
    else
        echo "   [i] Games Spoof - GamesPropsConfig: ausente"
    fi

    GS_HOOK_FALTAVA=0
    if [ "$_hook_ok" = 1 ] && [ "$_utils_ok" = 1 ] && [ "$_config_ok" = 1 ]; then
        echo "   [==] Games Spoof v7 - ja estava totalmente aplicado"
        J_ALREADY=$((J_ALREADY + 1))
        GS_CLS_DIR=$(dir_de "$_utils_atual")
        return 0
    fi

    gerar_smali_games_spoof

    # ---- 1) Hook ----
    if [ "$_hook_ok" = 0 ]; then
        GS_HOOK_FALTAVA=1
        awk "$AWK_HOOK" "$_instr" > "$_instr.tmp"
        _rc=$?
        case "$_rc" in
            10)
                mv -f "$_instr.tmp" "$_instr"
                marcar_dir "$GS_INSTR_DIR"
                J_PATCHED=$((J_PATCHED + 1))
                echo "   [OK] Games Spoof - Instrumentation.newApplication() -> setProps() apos attach()"
                ;;
            12)
                rm -f "$_instr.tmp"
                echo "[ERRO] Games Spoof - attach() encontrado, mas o registrador do Context nao e seguro de usar. Jar mantido."
                return 1
                ;;
            *)
                rm -f "$_instr.tmp"
                echo "[ERRO] Games Spoof - Instrumentation.newApplication(ClassLoader,String,Context)/attach() nao encontrado."
                echo "       Esta versao do Android nao segue o padrao conhecido. Jar mantido."
                return 1
                ;;
        esac
    else
        echo "   [==] Games Spoof - hook ja estava aplicado"
    fi

    # ---- 2) Classes ----
    if [ -n "$_utils_atual" ]; then
        GS_CLS_DIR=$(dir_de "$_utils_atual")
    elif [ -n "$_config_atual" ]; then
        GS_CLS_DIR=$(dir_de "$_config_atual")
    else
        _dex_dest=$(escolher_dex_destino "$jar_path")
        if [ -z "$_dex_dest" ]; then
            echo "[ERRO] Games Spoof - nao foi possivel escolher o dex de destino. Jar mantido."
            return 1
        fi
        GS_CLS_DIR=$(dex_para_dir "$_dex_dest")
        if [ ! -d "$WORK/jar/$GS_CLS_DIR" ]; then
            echo "[ERRO] Games Spoof - pasta $GS_CLS_DIR nao encontrada na decompilacao. Jar mantido."
            return 1
        fi
        echo "   [i] Games Spoof - classes novas vao para $GS_CLS_DIR (menor dex do jar)"
    fi

    _dest="$WORK/jar/$GS_CLS_DIR/com/android/internal/util"
    mkdir -p "$_dest"

    # copias antigas fora do destino (evita classe duplicada)
    for _old in "$_utils_atual" "$_config_atual"; do
        [ -n "$_old" ] || continue
        case "$_old" in
            "$_dest"/*) ;;
            *)
                marcar_dir "$(dir_de "$_old")"
                rm -f "$_old"
                echo "   [OK] Games Spoof - removida copia antiga em $(dir_de "$_old")"
                ;;
        esac
    done

    if [ "$_utils_ok" = 0 ]; then
        cp -f "$WORK/novo_GamesPropsUtils.smali" "$_dest/GamesPropsUtils.smali"
        marcar_dir "$GS_CLS_DIR"
        J_PATCHED=$((J_PATCHED + 1))
        echo "   [OK] Games Spoof - GamesPropsUtils.smali (v7) gravado em $GS_CLS_DIR"
    else
        echo "   [==] Games Spoof - GamesPropsUtils ja estava na v7"
    fi
    if [ "$_config_ok" = 0 ]; then
        cp -f "$WORK/novo_GamesPropsConfig.smali" "$_dest/GamesPropsConfig.smali"
        marcar_dir "$GS_CLS_DIR"
        J_PATCHED=$((J_PATCHED + 1))
        echo "   [OK] Games Spoof - GamesPropsConfig.smali (v7) gravado em $GS_CLS_DIR"
    else
        echo "   [==] Games Spoof - GamesPropsConfig ja estava na v7"
    fi
    return 0
}

# limpar_cache_compilada jar_path
# Apaga o cache pre-compilado SO' deste jar. A busca fica restrita a pasta
# onde o proprio jar esta (o .jar.fsv_meta fica ao lado dele; .odex/.vdex/.art
# ficam em <pasta>/oat/<arch>/) e usa nome exato, com maiusculas/minusculas.
# Assim o cache de apps com nome parecido (ex.: app/Services/oat/.../Services.odex,
# priv-app/X/oat/.../framework.odex) nunca e' tocado.
limpar_cache_compilada() {
    [ "$LIMPAR_CACHE_COMPILADA" = "1" ] || return 0
    _jdir=$(dirname "$1")
    _base=$(basename "$1")
    _base="${_base%.jar}"
    {
        [ -f "$_jdir/${_base}.jar.fsv_meta" ] && echo "$_jdir/${_base}.jar.fsv_meta"
        [ -d "$_jdir/oat" ] && find "$_jdir/oat" -type f \( \
                -name "${_base}.odex" -o -name "${_base}.odex.fsv_meta" -o \
                -name "${_base}.vdex" -o -name "${_base}.vdex.fsv_meta" -o \
                -name "${_base}.art"  -o -name "${_base}.art.fsv_meta" \
            \) 2>/dev/null
    } | while read -r _c; do
        echo "   [cache] removendo $_c"
        rm -f "$_c"
    done
    _found=0
    [ -d "$_jdir/oat" ] && _found=$(find "$_jdir/oat" -type f \( \
            -name "${_base}.odex" -o -name "${_base}.vdex" -o -name "${_base}.art" \
        \) 2>/dev/null | wc -l | tr -d ' ')
    if [ "$_found" -gt 0 ]; then
        stomo_msg "[AVISO] Ainda restam $_found arquivo(s) de cache compilado para $_base; verifique as permissões." "[WARN] $_found compiled cache file(s) still remain for $_base; check permissions." "[AVISO] Aún quedan $_found archivo(s) de caché compilada para $_base; verifica los permisos."
    fi
}

# limpar_cache_framework
# Apaga o cache do framework.jar e a imagem de boot boot-framework*, so' dentro
# da(s) pasta(s) onde existe um framework.jar (ex.: system/framework/ e suas
# subpastas arm/, arm64/, oat/<arch>/), com nome exato. boot.art, boot-core-*
# e outros jars do boot classpath nao sao tocados.
# As extensoes boot-framework-* (ex.: boot-framework-graphics, -adservices)
# entram de proposito: elas sao compiladas em cima da boot-framework, entao
# ficam invalidas junto com ela.
limpar_cache_framework() {
    [ "$LIMPAR_CACHE_FRAMEWORK" = "1" ] || return 0
    _lst="$DIR/.limpa_framework.tmp"
    : > "$_lst"
    find "$BASE_DIR" -path "$WORK" -prune -o -type f -name 'framework.jar' -print 2>/dev/null \
        | while read -r _fj; do
            _fd=$(dirname "$_fj")
            [ -f "$_fd/framework.jar.fsv_meta" ] && echo "$_fd/framework.jar.fsv_meta"
            find "$_fd" -mindepth 2 -maxdepth 3 -type f \( \
                    -name 'framework.odex' -o -name 'framework.vdex' -o -name 'framework.art' -o \
                    -name 'framework.odex.fsv_meta' -o -name 'framework.vdex.fsv_meta' -o \
                    -name 'framework.art.fsv_meta' \
                \) 2>/dev/null
            find "$_fd" -maxdepth 2 -type f \( \
                    -name 'boot-framework.*' -o -name 'boot-framework-*' \
                \) 2>/dev/null \
                | grep -E '/boot-framework(-[^/]*)?\.(oat|vdex|art|odex)(\.fsv_meta)?$'
        done | sort -u > "$_lst"
    _n=$(wc -l < "$_lst" | tr -d ' ')
    if [ "$_n" = "0" ]; then
        rm -f "$_lst"
        return 0
    fi
    echo " [*] Limpeza de pre-compilados do framework ($_n arquivo(s)):"
    while read -r _c; do
        echo "   [cache] removendo $_c"
        rm -f "$_c"
    done < "$_lst"
    rm -f "$_lst"
}

process_jar() {
    jar_path="$1"
    label="$2"
    patch_type="$3"

    _heap="$HEAP_SERVICES"
    [ "$patch_type" = "framework" ] && _heap="$HEAP_FRAMEWORK"

    echo "--------------------------------------------------"
    stomo_msg "[ENCONTRADO] $label em:" "[FOUND] $label at:" "[ENCONTRADO] $label en:"
    echo " -> $jar_path"

    if ! unzip -l "$jar_path" 2>/dev/null | grep -q "classes[0-9]*\.dex"; then
        stomo_msg "[PULADO] Arquivo nao esta deodexado (sem classes.dex)." "[SKIPPED] File is not deodexed (no classes.dex)." "[OMITIDO] El archivo no está deodexado (sin classes.dex)."
        return 1
    fi

    rm -rf "$WORK"
    mkdir -p "$WORK"

    stomo_msg " [*] Descompilando..." " [*] Decompiling..." " [*] Descompilando..."
    dalvikvm $_heap -cp "$APKTOOL" brut.apktool.Main d -f "$jar_path" -o "$WORK/jar" >"$WORK/decompile.log" 2>&1 </dev/null
    _dec_rc=$?
    if [ ! -d "$WORK/jar" ] || [ "$_dec_rc" != "0" ]; then
        stomo_msg "[ERRO] Falha ao descompilar o arquivo (apktool saiu com codigo $_dec_rc)." "[ERROR] Failed to decompile file (apktool exited with code $_dec_rc)." "[ERROR] Error al descompilar el archivo (apktool salió con código $_dec_rc)."
        tail -n 15 "$WORK/decompile.log" 2>/dev/null | sed 's/^/       | /'
        rm -rf "$WORK"
        return 1
    fi

    # ---- Checagem de integridade da descompilacao ----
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
        echo "[ERRO] Descompilacao incompleta/suspeita:"
        echo "       dex no jar original: $_n_dex   pastas smali* geradas: $_n_smalidirs"
        echo "       arquivos .smali encontrados: $_n_smali (esperado pelo menos ~$_min_smali)"
        echo "       Provavel apktool.jar desatualizado/incompativel com este jar. Atualize o"
        echo "       apktool.jar e rode de novo - jar original mantido intacto."
        rm -rf "$WORK"
        return 1
    fi
    stomo_msg "   [i] descompilado: $_n_dex dex -> $_n_smalidirs pastas smali*, $_n_smali arquivos .smali" "   [i] decompiled: $_n_dex dex -> $_n_smalidirs smali* folders, $_n_smali .smali files" "   [i] descompilado: $_n_dex dex -> $_n_smalidirs carpetas smali*, $_n_smali archivos .smali"

    J_PATCHED=0; J_ALREADY=0
    GS_INSTR_DIR=""; GS_CLS_DIR=""; GS_HOOK_FALTAVA=0
    stomo_msg " [*] Aplicando patches smali..." " [*] Applying smali patches..." " [*] Aplicando parches smali..."

    # indice "caminho<TAB>nomedometodo" de todo .method do jar (usado por
    # apply_patch_any e apply_patch) + uma linha extra por arquivo com o path
    # completo dentro de com/android/server/pm/ (usada por monta_bypass_helper
    # pra achar ComputerEngine.smali/PackageManagerServiceUtils.smali sem
    # precisar que esses arquivos tenham um metodo "interessante" indexado).
    # Construido sempre (services E framework), pois agora tanto a captura de
    # tela/downgrade/assinatura (services) quanto o PATCH_ASSINATURA_FRAMEWORK
    # (framework) dependem dele.
    find "$WORK/jar" -type f -name "*.smali" -print0 2>/dev/null \
        | xargs -0 grep -H "^\.method" 2>/dev/null \
        | awk -F: -v OFS="	" '
            {
                path = $1
                sig = $0
                sub(/^[^:]*:/, "", sig)
                n = split(sig, w, " ")
                last = w[n]
                p = index(last, "(")
                if (p > 0) {
                    name = substr(last, 1, p - 1)
                    print path, name
                }
            }
        ' > "$IDX_ALL"
    find "$WORK/jar" -type f -name "*.smali" 2>/dev/null \
        | awk -v OFS="	" '{ n=$0; sub(/.*\/com\/android\/server\/pm\//, "/com/android/server/pm/", n); if (n != $0) print $0, n }' \
        >> "$IDX_ALL"

    if [ "$patch_type" = "services" ]; then
        if [ "$PATCH_CAPTURA_TELA" = "1" ]; then
            stomo_msg "  > Captura/gravacao de tela (Motorola - $label)" "  > Screen capture/recording bypass (Motorola - $label)" "  > Captura/grabación de pantalla (Motorola - $label)"
            # --- CONSERTO PRINCIPAL: origem do flag "secure" da janela ---
            apply_patch_any "isSecureLocked" "Z" "false"
            apply_patch_any "getDisableSecureWindows" "Z" "true"
            # --- demais ramos (perfil de trabalho, conteudo sensivel, deteccao) ---
            apply_patch_any "hasSecureWindowOnScreen" "Z" "false"
            apply_patch_any "notifyScreenshotListeners" "Ljava/util/List;" "list"
            apply_patch_any "isScreenCaptureAllowed" "Z" "true"
            apply_patch_any "getScreenCaptureDisabled" "Z" "false"
            apply_patch_any "shouldBlockScreenCaptureForApp" "Z" "false"
        fi

        if [ "$PATCH_DOWNGRADE" = "1" ]; then
            stomo_msg "  > Downgrade de apps" "  > App downgrade bypass" "  > Downgrade de apps"
            apply_patch "checkDowngrade" "V" "void"
            apply_patch "isDowngradePermitted" "Z" "true"
        fi

        if [ "$PATCH_ASSINATURA" = "1" ]; then
            stomo_msg "  > Assinatura diferente ao sobrescrever app (install-time)" "  > Different signature overwrite bypass (install-time)" "  > Firma diferente al sobrescribir app (install-time)"
            apply_patch "verifySignatures" "Z" "false"
            apply_patch "shouldCheckUpgradeKeySetLocked" "Z" "false"
            apply_patch "doesSignatureMatchForPermissions" "Z" "true"
            apply_patch "matchSignatureInSystem" "Z" "true"
        fi

        if [ "$PATCH_CONFIANCA_RUNTIME" = "1" ]; then
            echo "  > Confianca de assinatura/sharedUserId (checkSignatures, checkUidSignatures,"
            echo "    canJoinSharedUserId) - so' para a lista embutida"
            inject_runtime_bypass
        fi
    fi

    if [ "$patch_type" = "framework" ]; then
        if [ "$PATCH_ASSINATURA_FRAMEWORK" = "1" ]; then
            echo "  > Assinatura diferente - SigningDetails (framework.jar)"
            apply_patch_any "checkCapability" "Z" "true"
            apply_patch_any "hasAncestorOrSelf" "Z" "true"
        fi

        if [ "$PATCH_GAMES_SPOOF" = "1" ]; then
            stomo_msg "  > Games Spoof v7 - spoof de Build por jogo (framework.jar)" "  > Games Spoof v7 - per-game Build spoof (framework.jar)" "  > Games Spoof v7 - spoof de Build por juego (framework.jar)"
            if ! aplicar_games_spoof; then
                rm -rf "$WORK"
                return 1
            fi
        fi
    fi

    if [ "$MODO_CHECK" = "1" ]; then
        if [ "$J_PATCHED" -eq 0 ]; then
            echo "[CHECK] $label ja estava totalmente patchado. Nada a fazer."
        else
            echo "[CHECK] $label - $J_PATCHED alteracao(oes) pendente(s). Nada foi gravado (modo --check)."
        fi
        rm -rf "$WORK"
        return 0
    fi

    if [ "$J_PATCHED" -eq 0 ]; then
        if [ "$J_ALREADY" -gt 0 ]; then
            stomo_msg "[OK] Ja estava totalmente patchado. Nada a fazer." "[OK] Already fully patched. Nothing to do." "[OK] Ya estaba totalmente parcheado. Nada que hacer."
            limpar_cache_compilada "$jar_path"
            rm -rf "$WORK"
            return 0
        fi
        stomo_msg "[PULADO] Nenhum metodo compativel encontrado. Jar mantido intacto." "[SKIPPED] No compatible methods found. Jar kept intact." "[OMITIDO] No se encontraron métodos compatibles. Jar intacto."
        rm -rf "$WORK"
        return 1
    fi

    # Reconstrói apenas os DEX que receberam patches; os demais permanecem na
    # cópia do JAR original.
    for _smali_dir in "$WORK/jar"/smali*; do
        if [ -d "$_smali_dir" ] && [ ! -f "$_smali_dir/patched" ]; then
            rm -rf "$_smali_dir"
        fi
    done
    rm -f "$WORK/jar"/smali*/patched 2>/dev/null

    stomo_msg " [*] Recompilando..." " [*] Recompiling..." " [*] Recompilando..."
    dalvikvm $_heap -cp "$APKTOOL" brut.apktool.Main b -j 1 -f "$WORK/jar" -o "$WORK/rebuilt.jar" >"$WORK/build.log" 2>&1 </dev/null
    _build_rc=$?

    # ---- Checagem de completude do rebuild ----
    # Exige apktool com codigo 0 E o conjunto de .dex produzidos batendo com as
    # pastas smali* existentes (o apktool pode abortar a meio de um rebuild
    # multidex deixando so parte dos dex gravados).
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

    if [ "$_build_rc" != "0" ] || [ -z "$_produzidos" ] || [ "$_esperados" != "$_produzidos" ]; then
        stomo_msg "[ERRO] Falha ao recompilar (código $_build_rc) ou os arquivos .dex gerados não coincidem com o esperado. JAR original mantido." "[ERROR] Failed to rebuild (code $_build_rc) or generated .dex files do not match expected output. Original JAR kept." "[ERROR] Error al recompilar (código $_build_rc) o los archivos .dex generados no coinciden con lo esperado. Se conservó el JAR original."
        echo "       esperado:  $(printf '%s ' $_esperados)"
        echo "       produzido: $(printf '%s ' $_produzidos)"
        echo "       Ultimas linhas do log do apktool:"
        tail -n 15 "$WORK/build.log" 2>/dev/null | sed 's/^/       | /'
        rm -rf "$WORK"
        return 1
    fi

    # ---- Validacao dos dex gerados ----
    stomo_msg " [*] Validando dex gerados..." " [*] Validating generated dex files..." " [*] Validando dex generados..."
    for dex in "$WORK/jar/build/apk"/*.dex; do
        dn=$(basename "$dex")
        magic=$(head -c 3 "$dex" 2>/dev/null)
        osz=$(unzip -l "$jar_path" 2>/dev/null | awk -v n="$dn" '$NF == n { print $1; exit }')
        nsz=$(wc -c < "$dex" | tr -d ' ')
        if [ "$magic" != "dex" ] || [ -z "$osz" ] || [ "$osz" -le 0 ] \
           || [ $((nsz / 1024)) -lt $((osz / 1024 * 80 / 100)) ]; then
            stomo_msg "[ERRO] Validação de $dn reprovada (original: ${osz:-?} bytes, novo: $nsz bytes). JAR original mantido." "[ERROR] Validation failed for $dn (original: ${osz:-?} bytes, new: $nsz bytes). Original JAR kept." "[ERROR] Validación fallida para $dn (original: ${osz:-?} bytes, nuevo: $nsz bytes). Se conservó el JAR original."
            rm -rf "$WORK"
            return 1
        fi
        echo "   [i] $dn: $osz -> $nsz bytes"
    done

    # ---- Monta o jar novo numa COPIA (dex sem compressao, como no original) ----
    stomo_msg " [*] Montando jar novo..." " [*] Assembling new jar..." " [*] Ensamblando nuevo jar..."
    NEWJAR="$WORK/novo.jar"
    if ! cp -f "$jar_path" "$NEWJAR"; then
        stomo_msg "[ERRO] Não foi possível copiar o JAR. Arquivo original mantido." "[ERROR] Could not copy JAR file. Original file kept." "[ERROR] No se pudo copiar el archivo JAR. Se conservó el original."
        rm -rf "$WORK"
        return 1
    fi
    ( cd "$WORK/jar/build/apk" && "$ZIP_CMD" -0 -q "$NEWJAR" *.dex ) >/dev/null 2>&1 </dev/null

    mkdir -p "$WORK/verifica"
    for dex in "$WORK/jar/build/apk"/*.dex; do
        dn=$(basename "$dex")
        unzip -qo "$NEWJAR" "$dn" -d "$WORK/verifica" >/dev/null 2>&1 </dev/null
        if [ "$(hash "$WORK/verifica/$dn")" != "$(hash "$dex")" ]; then
            stomo_msg "[ERRO] Integridade de $dn não confere no novo JAR. Arquivo original mantido." "[ERROR] Integrity check failed for $dn inside the new JAR. Original file kept." "[ERROR] La integridad de $dn no coincide en el nuevo JAR. Se conservó el original."
            rm -rf "$WORK"
            return 1
        fi
    done

    n_old=$(unzip -l "$jar_path" 2>/dev/null | wc -l)
    n_new=$(unzip -l "$NEWJAR" 2>/dev/null | wc -l)
    if [ "$n_old" != "$n_new" ]; then
        stomo_msg "[ERRO] Quantidade de entradas do JAR alterada ($n_old -> $n_new). Arquivo original mantido." "[ERROR] JAR entry count changed ($n_old -> $n_new). Original file kept." "[ERROR] Cambió la cantidad de entradas del JAR ($n_old -> $n_new). Se conservó el original."
        rm -rf "$WORK"
        return 1
    fi

    # ---- Verificacao extra do Games Spoof nos dex do jar novo ----
    if [ "$patch_type" = "framework" ] && [ -n "$GS_CLS_DIR" ]; then
        if [ "$GS_CLS_DIR" = "smali" ]; then _cdex="classes.dex"; else _cdex="classes${GS_CLS_DIR#smali_classes}.dex"; fi
        _gs_ok=1
        grep -q "GamesPropsConfig" "$WORK/verifica/$_cdex" 2>/dev/null || _gs_ok=0
        if [ "$GS_HOOK_FALTAVA" = "1" ] && [ -n "$GS_INSTR_DIR" ]; then
            if [ "$GS_INSTR_DIR" = "smali" ]; then _idex="classes.dex"; else _idex="classes${GS_INSTR_DIR#smali_classes}.dex"; fi
            grep -q "GamesPropsUtils" "$WORK/verifica/$_idex" 2>/dev/null || _gs_ok=0
        fi
        if [ "$_gs_ok" = 0 ]; then
            stomo_msg "[ERRO] Games Spoof: classes ou hook não encontrados nos arquivos DEX do novo JAR. Arquivo original mantido." "[ERROR] Games Spoof: classes or hook not found in new JAR DEX files. Original file kept." "[ERROR] Games Spoof: no se encontraron clases o hook en los archivos DEX del nuevo JAR. Se conservó el original."
            rm -rf "$WORK"
            return 1
        fi
    fi

    # ---- Backup + substituicao (cat preserva permissoes/contexto) ----
    mkdir -p "$BACKUP_DIR"
    bk="$BACKUP_DIR/$(echo "${jar_path#$BASE_DIR/}" | tr '/' '_').$(date +%Y%m%d_%H%M%S).bak"
    if ! cp -f "$jar_path" "$bk" || [ ! -s "$bk" ]; then
        stomo_msg "[ERRO] Não foi possível criar o backup. Arquivo original mantido." "[ERROR] Could not create backup. Original file kept." "[ERROR] No se pudo crear la copia de seguridad. Se conservó el original."
        rm -rf "$WORK"
        return 1
    fi
    stomo_msg " [*] Backup do original: $bk" " [*] Original backup: $bk" " [*] Copia de seguridad original: $bk"

    cat "$NEWJAR" > "$jar_path"
    if [ "$(hash "$jar_path")" != "$(hash "$NEWJAR")" ]; then
        stomo_msg "[ERRO] Falha ao gravar. Restaurando original..." "[ERROR] Failed to write jar. Restoring original..." "[ERROR] Error al escribir. Restaurando original..."
        cat "$bk" > "$jar_path"
        rm -rf "$WORK"
        return 1
    fi

    stomo_msg "[SUCESSO] $J_PATCHED metodo(s)/classe(s) alterado(s)/injetado(s) na ROM." "[SUCCESS] $J_PATCHED method(s)/class(es) patched/injected into ROM." "[ÉXITO] $J_PATCHED método(s)/clase(s) parcheado(s)/inyectado(s) en la ROM."
    limpar_cache_compilada "$jar_path"
    rm -rf "$WORK"
    return 0
}

# ==========================================
# 4. EXECUCAO
# ==========================================
echo "=================================================="
stomo_msg " Patch STOMO Unificado - Captura de tela + Downgrade + Assinatura +" " Unified STOMO Patch - Screen Capture + Downgrade + Signature +" " Parche STOMO Unificado - Captura de pantalla + Downgrade + Firma +"
stomo_msg " Games Spoof v7 em $BASE_DIR" " Games Spoof v7 in $BASE_DIR" " Games Spoof v7 en $BASE_DIR"
[ "$MODO_CHECK" = "1" ] && echo " Modo --check: nada sera alterado"
echo "=================================================="
_npkgs_banner=$(conta_lista "$BYPASS_PACKAGES")
if [ "$PATCH_CONFIANCA_RUNTIME" = "1" ]; then
    echo
    echo "[INFO] PATCH_CONFIANCA_RUNTIME=1: bypass em runtime/instalacao so' vai valer"
    echo "       para os $_npkgs_banner pacote(s) da lista embutida (BYPASS_PACKAGES, no topo"
    echo "       deste script). Qualquer outro app (Google, Motorola, ou fora da lista)"
    echo "       continua com a comparacao de assinatura/sharedUserId 100% original."
    echo "       Cobertura: checkSignatures, checkUidSignatures, canJoinSharedUserId."
    echo
fi
if [ "$PATCH_REINSTALL_SIG_AUTO" = "1" ] && [ "$PATCH_CONFIANCA_RUNTIME" = "1" ]; then
    echo
    echo "[INFO] PATCH_REINSTALL_SIG_AUTO=1: reinstalar um app com assinatura diferente"
    echo "       (preparePackage/preparePackageLI, services.jar) e' liberado"
    echo "       AUTOMATICAMENTE para qualquer app que NAO seja de sistema E NAO tenha"
    echo "       sharedUserId. Apps de sistema e qualquer coisa com sharedUserId (Google"
    echo "       incluso) continuam recusando a troca de assinatura normalmente."
    echo
fi
if [ "$PATCH_ASSINATURA_FRAMEWORK" = "1" ]; then
    echo
    echo "[AVISO] PATCH_ASSINATURA_FRAMEWORK=1: isto forca SigningDetails.checkCapability()/"
    echo "        hasAncestorOrSelf() do framework.jar a sempre aceitar, SEM lista - vale pra"
    echo "        qualquer par de pacotes, inclusive os do Google/Motorola, e pode afetar a"
    echo "        reconciliacao de sharedUserId gravada no boot. Leia o comentario no topo"
    echo "        do script antes de manter isto ligado."
    echo
fi
if [ "$PATCH_GAMES_SPOOF" = "1" ]; then
    echo
    echo "[INFO] PATCH_GAMES_SPOOF=1: o framework.jar recebe o hook + classes do Games"
    echo "       Spoof v7 (Settings.Global -> ContentProvider -> /product/etc/assets/games_spoof.prop + telemetria)."
    echo "       arquivo o hook fica instalado mas inerte."
    echo
fi

JAR_LIST="$DIR/.lista_jars.tmp"
find "$BASE_DIR" -path "$WORK" -prune -o -type f \
    \( -name "services.jar" -o -name "framework.jar" \) \
    -print > "$JAR_LIST" 2>/dev/null

if [ ! -s "$JAR_LIST" ]; then
    stomo_msg "[AVISO] Nenhum services.jar ou framework.jar encontrado em $BASE_DIR." "[WARN] No services.jar or framework.jar found in $BASE_DIR." "[AVISO] No se encontró services.jar ni framework.jar en $BASE_DIR."
fi

# services.jar so' entra na fila se alguma das suas 4 categorias de patch
# estiver ligada; framework.jar so' entra se Games Spoof ou Assinatura
# Framework estiverem ligados. Evita descompilar/recompilar um jar inteiro
# (caro, principalmente o framework.jar) quando nada seria aplicado nele.
_services_on=0
[ "$PATCH_CAPTURA_TELA" = "1" ] || [ "$PATCH_DOWNGRADE" = "1" ] || [ "$PATCH_ASSINATURA" = "1" ] || [ "$PATCH_CONFIANCA_RUNTIME" = "1" ] && _services_on=1
_framework_on=0
[ "$PATCH_GAMES_SPOOF" = "1" ] || [ "$PATCH_ASSINATURA_FRAMEWORK" = "1" ] && _framework_on=1

OK=0; FAIL=0
while read -r found_jar <&3; do
    [ -n "$found_jar" ] || continue
    jar_name=$(basename "$found_jar")
    case "$jar_name" in
        services.jar)
            [ "$_services_on" = "1" ] || continue
            label="Core Services (captura de tela/downgrade/assinatura)"; type="services" ;;
        framework.jar)
            [ "$_framework_on" = "1" ] || continue
            label="Framework (Assinatura + Games Spoof)"; type="framework" ;;
        *) continue ;;
    esac
    if process_jar "$found_jar" "$label" "$type"; then
        OK=$((OK + 1))
    else
        FAIL=$((FAIL + 1))
    fi
done 3< "$JAR_LIST"
rm -f "$JAR_LIST"

[ "$MODO_CHECK" = "1" ] || limpar_cache_framework

echo "=================================================="
stomo_msg "Concluído: $OK ok, $FAIL pulado(s)/com erro." "Done: $OK ok, $FAIL skipped/failed." "Completado: $OK ok, $FAIL omitido(s)/con error."
[ -d "$BACKUP_DIR" ] && stomo_msg " Backups em: $BACKUP_DIR" " Backups at: $BACKUP_DIR" " Copias de seguridad en: $BACKUP_DIR"
if [ "$PATCH_GAMES_SPOOF" = "1" ]; then
    stomo_msg " Lembrete: o arquivo games_spoof.prop precisa estar em" " Reminder: games_spoof.prop must be placed at" " Recordatorio: games_spoof.prop debe estar en"
    stomo_msg " /product/etc/assets/games_spoof.prop (0644) na ROM." " /product/etc/assets/games_spoof.prop (0644) in the ROM." " /product/etc/assets/games_spoof.prop (0644) en la ROM."
fi
echo "=================================================="
