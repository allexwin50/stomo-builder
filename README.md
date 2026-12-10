# Stomo Builder (Android App)

App nativo em **Kotlin + Jetpack Compose (Material You / Monet)** para transformar uma Motorola Stock ROM em **Stomo ROM** diretamente no celular. Os diálogos usam blur de fundo no Android 12 ou superior e a barra de navegação acompanha a cor do tema do app. O acesso **root** é obrigatório para extrair, modificar e recompilar as imagens preservando permissões, capabilities e contextos SELinux do Android.

## Links rápidos e documentação

No cabeçalho do aplicativo ficam disponíveis atalhos diretos para:

- **YouTube (Tutorial / Vídeo):** [youtu.be/0AqU8c44eDs](https://youtu.be/0AqU8c44eDs)
- **Google Drive (Stomo Base e Stomo Devices):** [Pasta oficial no Drive](https://drive.google.com/drive/folders/1T54Qh6_FJrtXd5uB8K8-HIU57K32ZdrW)
- **Android Platform-Tools:** [developer.android.com/tools/releases/platform-tools](https://developer.android.com/tools/releases/platform-tools)
- **GitHub:** [github.com/allexwin50/stomo-builder](https://github.com/allexwin50/stomo-builder)
- **Telegram:** [t.me/getstomo](https://t.me/getstomo)

Na tela inicial, a seção **Dúvidas** também oferece acesso rápido à documentação completa do projeto:

- [Sobre o Projeto](https://educated-knife-638.notion.site/Project-Stomo-355c3544aef580579119d11fe2513ca1?source=copy_link)
- [Mudanças](https://educated-knife-638.notion.site/Hist-rico-completo-de-mudan-as-3b0c3544aef580aeb4d7ea84cab5d18f?source=copy_link)
- [Spoofs](https://educated-knife-638.notion.site/Spoofs-por-aplicativo-404c3544aef5800ebd2be5720c3c20ea?source=copy_link)

## Suporte completo a idiomas

O Stomo Builder acompanha automaticamente o idioma e a região configurados no dispositivo em **Português (Brasil)**, **Inglês** e **Espanhol**, incluindo:

- Toda a interface do aplicativo, diálogos e notificações;
- Todos os logs em tempo real do terminal e do arquivo `.log` salvo;
- Todas as mensagens emitidas pelos scripts shell executados durante a build (via variável de ambiente `STOMO_LANG`).

## Compilação e Releases 100% Automáticas via GitHub Actions

Você **não precisa baixar ou adicionar nenhum binário manualmente**. Cada push na branch `main` e cada pull request executa os testes unitários, valida todos os scripts e compila o aplicativo no GitHub Actions:

1. O workflow `.github/workflows/build-apk.yml` calcula automaticamente a próxima versão limpa (`1.0.8` → `1.0.9` → `1.0.10`...) com `versionCode` crescente, sem sufixos `-build.NNN`.
2. Compila e testa o Apktool atual do upstream, converte-o para DEX com `--min-api 35` e o inclui no APK para Android 15 ou superior.
3. Empacota as ferramentas ARM64 enviadas em `.github/patches` para EROFS, EXT4, F2FS, sparse, BusyBox e `lpmake`; baixa as ferramentas de suporte que não foram enviadas.
4. Valida todos os scripts ativos (`test-build-scripts.sh` e `test-romtool.sh`), incluindo a paridade byte a byte entre `extras/00-patch_stomo_unificado.sh` e `app/src/main/assets/scripts/00-patch_stomo_unificado.sh`, além de executar os patches de `framework.jar` e `services.jar` com fixtures.
5. Usa cache do Gradle e dos binários nativos e, a cada push na `main`, publica automaticamente o APK assinado (`StomoBuilder-vX.Y.Z-release.apk`) e seus hashes diretamente como **Latest Release** no GitHub via `.github/scripts/publish-release.sh`.

As variantes Debug e Release usam a keystore configurada no workflow (ou a chave debug gerada no runner caso os secrets de assinatura não estejam definidos). Para distribuição oficial com atualizações por cima sem desinstalar, configure uma keystore de release permanente como GitHub Actions Secrets; nunca armazene a chave ou suas senhas no repositório.

O APK usa o Apktool DEX produzido pelo workflow em `assets/bin/apktool.jar`; não mantém uma cópia antiga junto dos scripts. `framework.jar` e `services.jar` são entradas de teste e não são empacotados no aplicativo.

A recompilação dos JARs usa `dalvikvm` do Android; os heaps são fixos em `-Xmx512m` para `services.jar` e `-Xmx768m` para `framework.jar`. Os jobs do Apktool não são limitados.

Os avisos e textos de licença das ferramentas nativas ficam em `assets/licenses`. Os binários enviados não incluem revisões exatas nem o código-fonte correspondente; antes de distribuir APKs publicamente, publique também essas fontes e seus scripts de build.

O ícone do app é adaptativo e inclui uma camada monocromática para ícones temáticos do Android 13 ou superior.

## Seleção de pacotes (ZIP) e leitura instantânea

Os três pacotes (**Stock ROM**, **Stomo Base** e **Stomo Devices**) são selecionados diretamente em formato **ZIP**:

- Ao selecionar **Stomo Base** e **Stomo Devices**, o app lê apenas o *Central Directory* dos arquivos ZIP em milissegundos — **sem extrair nada na seleção** — e exibe imediatamente a janela para escolher a versão do Android (`android_XX`) e a variante do dispositivo.
- Somente durante a build o app extrai seletivamente os arquivos necessários (arquivos comuns + versão escolhida do Stomo Base e apenas a variante selecionada do Stomo Devices), evitando cópias temporárias desnecessárias e economizando tempo e armazenamento.
- Os arquivos comuns do Stomo Base (`product/`, `system/`, `system_ext/`, etc.) são aplicados a todos os aparelhos; os arquivos do dispositivo selecionado em Stomo Devices são aplicados por último para prevalecer em caso de conflito.

## Patches nativos obrigatórios e opções configuráveis

O app usa o `extras/00-patch_stomo_unificado.sh` enviado sem editar o arquivo original (a cópia nos assets é byte a byte idêntica). A cada build, cria uma cópia temporária e aplica apenas as flags correspondentes às opções escolhidas. Opções inativas de `SigningDetails` e listas de bypass não são exibidas nem aplicadas; a exclusão `motorola/wrap/` é fixa, e a limpeza de caches compilados/modo de verificação permanecem desativados.

### Etapas nativas obrigatórias (sempre executadas)

Para evitar conflitos com a base de aplicativos e garantir o funcionamento da ROM, estas etapas são aplicadas automaticamente em toda build (sem toggles na interface):

- **Debloater Recursivo Motorola (`01-debloater.sh`):** remove bloatwares e pastas de operadoras (`OPT_DEBLOAT_CARRIER=1`).
- **Tweaks de `build.prop` (`02-optimizations.sh`):** aplica otimizações de UI, blur e Gboard em todos os `build.prop` da ROM.
- **Fix DRM L1 (`02-optimizations.sh`):** remove `liboemcrypto.so` (`OPT_REMOVE_OEMCRYPTO=1`).
- **Padronização de wallpapers (`03-fix_wallpapers.sh`):** padroniza os wallpapers após a mesclagem dos pacotes Stomo.
- **Patch de VBMeta:** aplica patch de `dm-verity` e `verification` tanto em `vbmeta.img` quanto em `vbmeta_system.img`.

### Opções configuráveis no app (ativadas por padrão)

- **Bypass de captura de tela** (`PATCH_CAPTURA_TELA`)
- **Games Spoof v5** (`PATCH_GAMES_SPOOF`)
- **Bypass de downgrade** (`PATCH_DOWNGRADE`)
- **Bypass de assinatura na instalação** (`PATCH_ASSINATURA`)
- **Confiança em tempo de execução** (`PATCH_CONFIANCA_RUNTIME`)
- **Reinstalação automática com assinatura divergente** (`PATCH_REINSTALL_SIG_AUTO`)
- **Otimização de `sysconfig`** (`OPT_SYSCONFIG`)
- **Otimização de XML de jogos** (`OPT_XML_GAMES`)
- **Setup Inicial (SetupWizard):** controla `ro.setupwizard.mode` em todos os `build.prop` da ROM — ativado define `OPTIONAL` (com setup inicial, padrão); desativado define `DISABLED` (sem setup inicial).

O app disponibiliza applets do BusyBox já empacotado no `PATH` do patch para suprir comandos que faltem na ROM; o `dalvikvm` vem do Android, e Apktool/ZIP são fornecidos pelo próprio app.

## Pipeline, filesystems e saída final

O processamento acontece em `/data/STOMO/com.stomo.builder`:

1. Extrai a Stock ROM (pulando automaticamente mesclagem de sparsechunks e extração de `super.img` caso as 4 imagens `.img` já estejam prontas), desempacota `system_a`, `system_ext_a`, `product_a` e `vendor_a`, e detecta/extrai **EROFS**, **EXT4** ou **F2FS** via `romtool.sh`.
2. Executa o Debloater, os patches de `services.jar`/`framework.jar` selecionados e o script de otimizações (`build.prop`, `ro.setupwizard.mode`, `sysconfig`, XML de jogos e Fix DRM).
3. Extrai seletivamente e aplica **Stomo Base** e **Stomo Devices**, seguidos pela padronização de wallpapers.
4. Recompila as quatro imagens pelo mesmo `romtool.sh` em formato Android sparse, dimensionadas pelo conteúdo e preservando UID/GID, modos POSIX, capabilities (`fs_config` em formato `canned_fs_config` para `e2fsdroid`/`sload.f2fs`) e contextos SELinux.
5. Aplica patch nos arquivos `vbmeta*.img`, gera os scripts Fastboot `.sh`/`.bat` a partir dos XML Motorola e empacota o ZIP final sem compressão.

### Filesystems suportados (EROFS, EXT4 e F2FS)

- Por padrão, **Automático** preserva o filesystem detectado individualmente em cada partição.
- Também é possível escolher **EROFS**, **EXT4** ou **F2FS** para converter as quatro partições.
- Na extração EROFS/F2FS, o app normaliza caminhos e metadados para evitar aninhamento incorreto de diretórios (por exemplo, `product_a/product/...`).
- Em EXT4, não ativa compartilhamento de blocos (`shared_blocks`) e reprova erros que o `e2fsck` não consiga corrigir. Em F2FS, usa `mkfs.f2fs -g android`, `sload.f2fs` e validação com `fsck.f2fs`, sem compressão opcional dependente de kernel.
- Após empacotar cada imagem, o `romtool.sh` valida o filesystem gerado e compara a árvore, arquivos, links e permissões. O aparelho ainda precisa ter espaço físico disponível nos grupos de partições de `super`.

### Arquivo final e scripts Fastboot

- O ZIP final é salvo em `/sdcard/Download/STOMO_BUILD` (exibido no terminal como `Download/STOMO_BUILD/<arquivo>.zip`), sem copiar pastas decompiladas para esse diretório.
- O nome segue o padrão `Stomo-modelo-produto-versao-build-tip-FILESYSTEM-buildId-AAAAMMDD_HHMMSS.zip`, montado a partir de `product/etc/build.prop`.
- O ZIP inclui os arquivos originais da Stock (exceto `super.img`/sparsechunks), as quatro imagens recompiladas (`product.img`, `system.img`, `system_ext.img` e `vendor.img`) e os scripts Fastboot `.sh`/`.bat`, que entram em `fastbootd`, recriam as partições dos slots `_a` e `_b` e gravam cada imagem na ordem correta, interrompendo no primeiro erro.

### Terminal em tempo real, logs e armazenamento

- O terminal exibe as 11 etapas formais, avisos, eventuais erros e um resumo final limpo (sem mensagens repetidas) contendo o caminho `Download/STOMO_BUILD/<arquivo>.zip`, o **tempo total de compilação** e o caminho do arquivo de log.
- Cada build salva um registro completo com data e hora em `/data/STOMO/com.stomo.builder/logs` (ou no armazenamento privado do app em caso de fallback), inclusive quando cancelada ou interrompida por erro. O botão de cópia limita o trecho copiado ao final do log para evitar falhas da área de transferência em registros extensos.
- Para economizar espaço interno, arquivos temporários, sparsechunks e caches extraídos são removidos assim que deixam de ser necessários, preservando o ZIP final e os arquivos de origem do usuário. A build pode ser pausada e retomada em pontos seguros do processamento.

---

Mantido por [David Allex](https://t.me/allexwin50).
