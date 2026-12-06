# Stomo Builder (Android App)

App nativo em Kotlin + Jetpack Compose (Material You / Monet) para transformar Motorola Stock ROM em **Stomo ROM** diretamente no celular. O acesso root é obrigatório para extrair e compilar as imagens preservando permissões e atributos Android.

## Compilação 100% Automática via GitHub Actions

Você **não precisa baixar ou adicionar nenhum binário manualmente**. Cada push e pull request executa os testes unitários e compila as variantes Debug e Release no GitHub Actions:
1. O workflow `.github/workflows/build-apk.yml` testa e compila o Apktool atual do upstream, converte-o para DEX com `--min-api 35` e o inclui no APK para Android 15 ou superior.
2. Baixa e empacota as ferramentas ARM64 de extração, compilação EROFS/EXT4 e conversão Android sparse.
3. Executa os patches de `framework.jar` e `services.jar` usando os fixtures do diretório `extras/`.
4. Usa cache do Gradle e dos binários nativos e publica os artefatos `StomoBuilder-debug` e `StomoBuilder-release` na aba **Actions** do GitHub. Ao enviar uma tag `vX.Y.Z` correspondente à versão do app, também publica os APKs e seus hashes no GitHub Release.

As variantes Debug e Release são assinadas com a chave debug padrão do Android, então podem ser instaladas para testes. O Actions gera essa chave no runner; como ela não é uma chave permanente de distribuição, APKs de execuções diferentes podem não atualizar uma instalação existente. Para distribuição oficial com atualizações, configure uma keystore de release permanente como GitHub Actions Secrets; nunca armazene a chave ou suas senhas no repositório.

O APK usa o Apktool DEX produzido pelo workflow em `assets/bin/apktool.jar`; não mantém uma cópia antiga junto dos scripts. `framework.jar` e `services.jar` são entradas de teste e não são empacotados no aplicativo.
A recompilação dos JARs usa `dalvikvm` do Android, heap `-Xmx512m` para `services.jar` e `-Xmx768m` para `framework.jar`, sem limitar os jobs do Apktool.

O ícone do app é adaptativo e inclui uma camada monocromática para ícones temáticos do Android 13 ou superior.

## Pacotes Stomo Base e Stomo Devices

Downloads: [Stomo Base](https://drive.google.com/drive/folders/1T54Qh6_FJrtXd5uB8K8-HIU57K32ZdrW?usp=sharing) · [Stomo Devices](https://drive.google.com/drive/folders/1T54Qh6_FJrtXd5uB8K8-HIU57K32ZdrW?usp=sharing).

Depois de selecionar os dois ZIPs, o app os extrai e abre uma janela para escolher a pasta `android_XX` do Stomo Base e a pasta do dispositivo no Stomo Devices. O conteúdo comum do Stomo Base (por exemplo, `product/`, `system/` e `system_ext/`) é aplicado a todos os aparelhos. Somente as variantes escolhidas são mescladas na raiz da ROM; os arquivos do dispositivo são aplicados por último para prevalecer em caso de conflito.

## Formato da saída

As imagens recompiladas podem ser maiores que as partições originais.

Na opção **Stock ROM**, selecione um ZIP ou uma pasta da Stock já extraída. Ao usar uma pasta, o app copia sua estrutura e encaminha `super.img`/sparsechunks para a etapa de mesclagem.

O app processa cópias de trabalho em `/data/STOMO/com.stomo.builder`: extrai a Stock e os pacotes Stomo Base/Devices nesse diretório, mescla `super`, desempacota somente `system_a`, `system_ext_a`, `product_a` e `vendor_a`, extrai os arquivos preservando metadados, executa os scripts habilitados pelas opções selecionadas, aplica os conteúdos Stomo selecionados, executa o script de wallpapers se ativado e recompila as quatro imagens em formato Android sparse. Os ZIPs e as pastas de entrada não são alterados; a extração mantém os modos POSIX registrados pelo arquivo ZIP. As imagens podem ser maiores que as partições originais. Por último, aplica o patch opcional nos vbmetas e recria o ZIP.

O arquivo final fica em `Download/STOMO_BUILD`. O app oferece um botão para abrir diretamente essa pasta e outro para abrir o diretório do projeto em `/data/STOMO`; ambos dependem de um gerenciador de arquivos compatível com abertura de diretórios. Ele contém os arquivos da Stock exceto `super.img`/sparsechunks, as quatro novas imagens `product.img`, `system.img`, `system_ext.img` e `vendor.img`, além dos scripts Fastboot `.sh`/`.bat` gerados pelos XML Motorola. Os scripts gravam as partições reconstruídas sem o sufixo de slot (`fastboot flash system system.img`, por exemplo), deixando o Fastboot selecionar o slot ativo. As árvores decompiladas das quatro partições também são exportadas para `Download/STOMO_BUILD/decompiled` para inspeção em um explorador de arquivos. Links simbólicos e arquivos especiais, que não podem ser criados pelo armazenamento compartilhado do Android, são omitidos apenas nessa cópia de inspeção; os arquivos originais usados para compilar as imagens não são alterados.

Cada build salva um log com data e hora em `/data/STOMO/com.stomo.builder/logs`, inclusive quando falha ou é cancelada. Se esse diretório não puder ser acessado, o app mantém uma cópia no armazenamento privado do aplicativo.
O ZIP recebe o nome `Stomo-modelo-produto-versao-build-tip-FILESYSTEM-buildId-AAAAMMDD_HHMMSS.zip`, usando as propriedades de `product/etc/build.prop`; em imagens com sistemas de arquivos mistos, o campo lista cada tipo detectado.

Root é obrigatório e usado automaticamente durante a extração e a compilação. Partições F2FS não são recompiladas; o app interrompe o build com uma mensagem explícita se encontrar uma delas.

Para reduzir o uso de armazenamento, o app remove os sparsechunks e imagens intermediárias assim que deixam de ser necessários. Após copiar as árvores decompiladas para a pasta de inspeção e criar o ZIP final, apaga o workspace e os caches extraídos de Stomo/Apktool; preserva o ZIP, a cópia de inspeção e não apaga os arquivos de origem escolhidos pelo usuário. A build pode ser pausada e retomada em pontos seguros do processamento.
