<div align="center">

# Stomo Engine

**Compilador nativo para Android que transforma Motorola Stock ROMs em Stomo ROM diretamente no dispositivo.**

![Platform](https://img.shields.io/badge/Android-15%2B-3DDC84?style=flat-square&logo=android&logoColor=white)
![Language](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Design](https://img.shields.io/badge/UI-Material%20You-4285F4?style=flat-square)
![i18n](https://img.shields.io/badge/Idiomas-PT--BR%20%7C%20EN%20%7C%20ES-0F172A?style=flat-square)
![CI](https://img.shields.io/badge/Releases-GitHub%20Actions-2088FF?style=flat-square&logo=githubactions&logoColor=white)

[Vídeo Tutorial](https://youtu.be/U12p-oUHZ6w?is=Hi-XWM_Vf248YLWy) · [Pacotes Stomo (Drive)](https://drive.google.com/drive/folders/1T54Qh6_FJrtXd5uB8K8-HIU57K32ZdrW) · [Sobre o Projeto](https://educated-knife-638.notion.site/Project-Stomo-355c3544aef580579119d11fe2513ca1?source=copy_link) · [Mudanças](https://educated-knife-638.notion.site/Hist-rico-completo-de-mudan-as-3b0c3544aef580aeb4d7ea84cab5d18f?source=copy_link) · [Comunidade Telegram](https://t.me/getstomo)

</div>

---

## Visão Geral

O **Stomo Engine** é um aplicativo nativo desenvolvido em **Kotlin** e **Jetpack Compose** com suporte completo a **Material You (Monet)**, desfoque de fundo em diálogos (Android 12+), barra de navegação integrada ao tema e ícone adaptativo com camada monocromática (Android 13+).

Projetado para operar integralmente no próprio dispositivo **sem necessidade de acesso root**, o aplicativo automatiza todo o ciclo de preparação, modificação, validação e empacotamento da **Stomo ROM** — preservando permissões POSIX, *capabilities*, UID/GID e contextos SELinux oficiais.

---

## Acesso Rápido e Documentação

Todos os recursos oficiais estão integrados diretamente no cabeçalho do aplicativo e na seção **Dúvidas** da tela inicial:

| Recurso | Descrição | Link |
| :--- | :--- | :--- |
| **YouTube** | Tutorial e demonstração oficial | [youtu.be/U12p-oUHZ6w](https://youtu.be/U12p-oUHZ6w?is=Hi-XWM_Vf248YLWy) |
| **Google Drive** | Repositório dos pacotes *Stomo Base* e *Stomo Devices* | [Acessar Drive](https://drive.google.com/drive/folders/1T54Qh6_FJrtXd5uB8K8-HIU57K32ZdrW) |
| **Platform-Tools `r35.0.0`** | Versão recomendada de `adb` e `fastboot` (Windows ZIP) | [Download direto (`r35.0.0`)](https://dl.google.com/android/repository/platform-tools_r35.0.0-windows.zip) |
| **Telegram** | Canal oficial de avisos, downloads e suporte | [t.me/getstomo](https://t.me/getstomo) |
| **Sobre o Projeto** | Arquitetura, objetivos e guia detalhado do Project Stomo | [Notion — Project Stomo](https://educated-knife-638.notion.site/Project-Stomo-355c3544aef580579119d11fe2513ca1?source=copy_link) |
| **Mudanças** | Histórico completo de versões e alterações | [Notion — Changelog](https://educated-knife-638.notion.site/Hist-rico-completo-de-mudan-as-3b0c3544aef580aeb4d7ea84cab5d18f?source=copy_link) |
| **Spoofs** | Relação de spoofs aplicados por aplicativo | [Notion — Spoofs](https://educated-knife-638.notion.site/Spoofs-por-aplicativo-404c3544aef5800ebd2be5720c3c20ea?source=copy_link) |

> **Por que o Platform-Tools `r35.0.0` em vez de versões mais novas?**  
> Versões mais recentes do Android Platform-Tools (`36.x` e superiores) introduziram alterações no protocolo `fastboot` que causam falhas de compatibilidade em bootloaders da Motorola — especialmente em aparelhos com chipset MediaTek — gerando erros como `fetch:super` e falhas ao recriar ou gravar partições dinâmicas em `fastbootd`. A revisão **`r35.0.0`** é mantida como padrão oficial do projeto por ser a versão estável comprovadamente compatível com todos os scripts de flash Motorola.

---

## Principais Recursos

- **Leitura instantânea de pacotes ZIP e Platform-Tools opcional:** ao selecionar *Stomo Base* e *Stomo Devices*, o aplicativo lê exclusivamente o *Central Directory* dos arquivos ZIP em milissegundos, sem extração prévia, extraindo seletivamente apenas os arquivos comuns, a versão do Android (`android_XX`) e a variante do dispositivo durante a compilação. Também é possível anexar opcionalmente o ZIP oficial do **Android Platform-Tools**: quando selecionado, todo o conteúdo interno da pasta `platform-tools/` (arquivos e subdiretórios) é incorporado automaticamente ao ZIP final da ROM junto aos scripts Fastboot.
- **Detecção automática de atualizações (GitHub Releases):** ao iniciar, o aplicativo verifica silenciosamente em segundo plano se há uma versão mais recente publicada no GitHub. Havendo atualização disponível, exibe um indicador discreto (`!`) antes dos atalhos do cabeçalho; ao aceitar no diálogo, o download do APK ocorre integralmente em segundo plano e o instalador do Android é aberto automaticamente ao concluir.
- **Suporte integral a EROFS, EXT4 e F2FS:** detecção automática do sistema de arquivos de cada partição (`product`, `system`, `system_ext` e `vendor`) ou conversão unificada para o formato desejado, com verificação estrita de integridade, árvore de arquivos, links simbólicos e permissões via `romtool.sh`.
- **Internacionalização completa (`PT-BR`, `EN`, `ES`):** adaptação automática ao idioma e à região do sistema em toda a interface, notificações, registros do terminal e saída de todos os scripts shell executados (via `STOMO_LANG`).
- **Terminal em tempo real e auditoria completa:** exibição formal e livre de duplicatas das 11 etapas de compilação, avisos, cronômetro de duração total e caminho exato do pacote gerado (`Download/STOMO_BUILD/`). O registro integral é arquivado automaticamente com data e hora em `Download/STOMO_BUILD/`, diretamente junto ao pacote compilado.
- **Gestão inteligente de armazenamento:** remoção automática de arquivos intermediários, *sparsechunks* e caches ao final de cada etapa, preservando intactos os arquivos de origem do usuário.

---

## Arquitetura de Patches e Otimizações

O aplicativo utiliza o script `00-patch_stomo_unificado.sh` de forma imutável (mantendo paridade byte a byte entre `extras/` e `app/src/main/assets/scripts/`). A cada compilação, uma cópia temporária recebe somente as diretivas habilitadas, mantendo a exclusão fixa de `motorola/wrap/` e os modos de depuração desativados.

### Etapas Nativas Obrigatórias

Executadas automaticamente em toda compilação para assegurar estabilidade, integridade e compatibilidade com a base de aplicativos Stomo:

| Etapa | Script / Módulo | Finalidade |
| :--- | :--- | :--- |
| **Debloater Recursivo Motorola** | `01-debloater.sh` | Remove bloatwares nativos e diretórios de operadoras (`OPT_DEBLOAT_CARRIER=1`). |
| **Otimizações de `build.prop`** | `02-optimizations.sh` | Aplica ajustes de interface, desfoque e Gboard em todos os `build.prop` da ROM. |
| **Correção DRM L1** | `02-optimizations.sh` | Remove `liboemcrypto.so` para restaurar a compatibilidade DRM (`OPT_REMOVE_OEMCRYPTO=1`). |
| **Padronização de Wallpapers** | `03-fix_wallpapers.sh` | Uniformiza os papéis de parede após a mesclagem dos pacotes Stomo. |
| **Patch de VBMeta** | `StomoEngine` | Desativa `dm-verity` e `verification` tanto em `vbmeta.img` quanto em `vbmeta_system.img`. |

### Opções Configuráveis na Interface

Todas as opções abaixo iniciam ativadas por padrão e podem ser ajustadas livremente antes da compilação:

| Opção | Variável / Efeito |
| :--- | :--- |
| **Bypass de captura de tela** | `PATCH_CAPTURA_TELA` — permite capturas e gravações em telas protegidas. |
| **Games Spoof v5** | `PATCH_GAMES_SPOOF` — injeta o módulo de spoofing de perfil para jogos. |
| **Bypass de downgrade** | `PATCH_DOWNGRADE` — autoriza a instalação de versões anteriores de aplicativos. |
| **Bypass de assinatura na instalação** | `PATCH_ASSINATURA` — flexibiliza a validação de assinatura durante instalações. |
| **Confiança em tempo de execução** | `PATCH_CONFIANCA_RUNTIME` — compatibiliza a verificação de assinatura em runtime. |
| **Reinstalação automática** | `PATCH_REINSTALL_SIG_AUTO` — permite sobreposição automática em caso de assinatura divergente. |
| **Otimização de `sysconfig`** | `OPT_SYSCONFIG` — otimiza permissões de economia de energia em arquivos XML de sistema. |
| **Otimização de XML de jogos** | `OPT_XML_GAMES` — aplica ajustes de latência e rede em perfis de jogos. |
| **Setup Inicial (SetupWizard)** | `OPT_SETUP_WIZARD_MODE` — define `ro.setupwizard.mode=OPTIONAL` (ativado) ou `DISABLED` (desativado) em todos os `build.prop`. |

---

## Fluxo de Compilação e Saída Final

Todo o processamento temporário ocorre no diretório privado do aplicativo em `/data/user/0/com.stomo.builder/files/stomo` (100% sem root), seguindo um pipeline estruturado de 11 etapas:

1. **Preparação da Stock ROM:** extração do arquivo ZIP original com detecção automática de imagens `.img` já disponíveis (dispensando mesclagem e desempacotamento de `super` quando já estiverem prontas).
2. **Extração de partições e metadados `super`:** leitura exata da geometria e tabela `liblp` da `super.img` original (tamanho físico exato da `super`, grupos dinâmicos, flag Virtual A/B, partições DLKM/ODM e slot `_b`), desempacotamento das partições e extração de `system_a`, `system_ext_a`, `product_a` e `vendor_a` via `romtool.sh` com preservação de metadados.
3. **Aplicação de scripts e pacotes:** execução do Debloater, patches de `services.jar`/`framework.jar` (via `dalvikvm` com `-Xmx512m` / `-Xmx768m` e Apktool DEX), otimizações, mesclagem de *Stomo Base* e *Stomo Devices* (com precedência para o dispositivo) e padronização de wallpapers.
4. **Recompilação completa da `super` e fatiamento em sparsechunks:** geração das quatro imagens modificadas dimensionadas ao conteúdo (`EROFS`, `EXT4` com `e2fsdroid` + `e2fsck` ou `F2FS` com `mkfs.f2fs -g android` + `sload.f2fs` + `fsck.f2fs`), remontagem completa da `super` via `lpmake` com **o mesmo tamanho físico exato da `super` original** preservando integralmente todas as partições intocadas (`vendor_dlkm_a`, `system_dlkm_a`, `odm_a`, etc.) e o layout original do **slot `_b`**, seguida pelo fatiamento automático em `super.img_sparsechunk.0..N` (`<= 256 MB`).
5. **Empacotamento final:** aplicação do patch em `vbmeta*.img`, geração automática dos scripts Fastboot (`.sh` e `.bat`) para instalação direta no **bootloader `fastboot`** (substituindo os sparsechunks antigos sem precisar de `fastbootd`), incorporação opcional de `platform-tools/` e criação do arquivo ZIP final sem compressão.

### Artefato Gerado

- **Diretório de saída:** `/sdcard/Download/STOMO_BUILD/` (exibido no terminal como `Download/STOMO_BUILD/<arquivo>.zip`), onde também é salvo automaticamente o registro completo da compilação (`StomoBuilder_<data>.log`).
- **Padrão de nomenclatura:** `Stomo-<modelo>-<codename>-<versão>-<FILESYSTEM>-<buildId>-Maintainer-<maintainer>-<AAAAMMDD_HHMMSS>.zip` (sem prefixo `motorola_`, sem sufixo `_g` e sem `build-tip`), obtido dinamicamente a partir de `product/etc/build.prop`.
- **Conteúdo do ZIP:** firmware original completo da Stock, os novos `super.img_sparsechunk.0..N` recompilados com as 4 partições modificadas + todas as partições DLKM/ODM intocadas + slot `_b` preservado no tamanho exato da `super` original, os scripts Fastboot (`.sh` e `.bat`) que reiniciam em bootloader via `adb reboot-bootloader`, gravam tudo diretamente em **bootloader `fastboot`** (sem `fastbootd`) e pausam aguardando `ENTER` antes do `fastboot reboot` e, quando selecionado, todo o conteúdo de `platform-tools/` pronto para uso junto aos scripts. *(Quando a entrada já contém apenas as 4 imagens `.img` pré-extraídas sem `super.img`, o modo `fastbootd` de 4 partições é mantido como fallback automático.)*

> **Compatibilidade entre versões do Android:** por recompilar toda a partição `super` preservando `vendor_dlkm`, `system_dlkm`, `odm` e o slot `_b` original da Stock ROM base, usuários migrando de outra versão do Android recebem todas as partições dinâmicas correspondentes em uma única gravação via `fastboot`.

---

## Compilação e Publicação Contínua (GitHub Actions)

Não é necessário baixar ou configurar binários manualmente. O workflow `.github/workflows/build-apk.yml` automatiza integralmente a construção, a verificação e a distribuição do aplicativo:

- **Versionamento SemVer automático:** calcula automaticamente a próxima versão limpa a partir da linha `2.0.0` (`2.0.0` → `2.0.1` → `2.0.2`...) com `versionCode` sempre crescente (`200000+`), sem sufixos de build, repassando os parâmetros diretamente ao Gradle (`-PappVersionName` / `-PappVersionCode`).
- **Toolchain embarcada:** compila e testa o Apktool mais recente do upstream, converte-o para DEX (`--min-api 35`) em `assets/bin/apktool.jar` e empacota as ferramentas nativas ARM64 (EROFS, EXT4, F2FS, sparse, BusyBox e `lpmake`).
- **Validação automatizada:** executa testes unitários, validação sintática e funcional de todos os scripts (`test-build-scripts.sh` e `test-romtool.sh`), verificação de paridade entre `extras/` e `assets/scripts/`, e ensaios de patch com fixtures.
- **Publicação oficial:** a cada push na branch `main`, o script `.github/scripts/publish-release.sh` gera a tag `vX.Y.Z` e publica o APK assinado (`StomoEngine-vX.Y.Z-release.apk`) com respectivos hashes diretamente como **Latest Release**.

### Assinatura e Licenças

- **Assinatura de release:** todas as compilações oficiais do **Stomo Engine** são alinhadas com `zipalign` e assinadas automaticamente no GitHub Actions com a chave permanente do projeto (`PLATFORM_PK8` e `PLATFORM_X509_PEM` armazenadas de forma criptografada nos *Secrets* do repositório e removidas do runner imediatamente após o uso) via `apksigner` nos esquemas **v1, v2 e v3**. Isso garante autenticidade do APK e permite atualizações contínuas por cima da versão instalada sem perda de dados. *(Quem estiver atualizando a partir de uma versão antiga `1.x` assinada em modo debug para a `v2.0.0+` precisa desinstalar a versão anterior uma única vez.)*
- **Licenças de terceiros:** os avisos e textos de licença das ferramentas nativas encontram-se em `app/src/main/assets/licenses`. Ao redistribuir builds publicamente, assegure a disponibilização das fontes correspondentes conforme exigido pelas respectivas licenças.

---

## Requisitos

- **Sistema:** Android 15 ou superior (`minSdk` compatível com Apktool DEX `--min-api 35`).
- **Privilégios:** **não requer acesso root** (executa integralmente em *userspace* no armazenamento privado do app; requer apenas permissão de armazenamento para gravar a ROM e os logs em `Download/STOMO_BUILD`).
- **Arquivos de entrada:** pacote oficial da Motorola Stock ROM em formato `.zip`, acompanhado dos pacotes *Stomo Base* e *Stomo Devices* em `.zip` (e, opcionalmente, o `.zip` do *Android Platform-Tools*).

---

<div align="center">

Desenvolvido e mantido por **[David Allex](https://t.me/allexwin50)**

</div>

### Novos recursos integrados
- **Barra inferior flutuante com 3 botões:** download da Stock ROM (esquerda), Compilar/Cancelar Stomo (centro) e Instalação via USB OTG (direita).
- **Download da Stock ROM Motorola no próprio app:** login obrigatório na conta Motorola/Lenovo pelo navegador do aparelho com retorno automático via `softwareFix://`, detecção automática do código `XT...`, campo IMEI mascarado (`****`) com dica `*#06#`, opção de **Busca Global** e confirmação obrigatória para iniciar ou cancelar o download (protocolo baseado no Moto Firmware Downloader de JoshRob, licença MIT).
- **Instalação de Stomo OS ou Stock ROM via USB OTG:** flash Fastboot direto pelo cabo OTG a partir do ZIP selecionado, sem necessidade de PC ou root, protegido por popups obrigatórios de confirmação para iniciar e abortar o processo.
- **Novo padrão de nome do ZIP:** `Stomo-edge_50_ultra-ctwo-17-EROFS-A171UVM-A171-ST8-Maintainer-allexwin50-20261212_043214.zip` (sem `motorola_`, sem sufixo `_g` e sem `build-tip`).
- **Apoiar o projeto (Doações):** cartão dedicado na tela inicial que abre um popup moderno com desfoque de fundo exibindo os QR Codes oficiais de **PicPay** e **PayPal**, com opção para salvar a imagem do QR Code em `Download/STOMO_BUILD/`.
