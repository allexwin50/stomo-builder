# Stomo Builder (Android App)

App nativo em Kotlin + Jetpack Compose (Material You / Monet) para transformar Motorola Stock ROM em **Stomo ROM** diretamente no celular, sem precisar de PC ou root.

## Compilação 100% Automática via GitHub Actions

Você **não precisa baixar ou adicionar nenhum binário manualmente**. Cada push e pull request compila automaticamente o APK no GitHub Actions:
1. O workflow `.github/workflows/build-apk.yml` usa o Apktool customizado se estiver em `app/src/main/assets/scritps/apktool.jar` (ou `app/src/main/assets/scripts/apktool.jar`); caso contrário, baixa o Apktool oficial. Também baixa o pacote ARM64 oficial do **7-Zip**.
2. Baixa, prepara e empacota na nuvem os binários ARM64 usados pelo app (`libsimg2img.so`, `liblpunpack.so`, `libextract_erofs.so`, `libzip.so` e `lib7z.so`).
3. Usa cache do Gradle e dos binários nativos e gera o APK pronto (`StomoBuilder-debug`) na aba **Actions** do GitHub.

## Pacotes Stomo Base e Stomo Devices

Depois de selecionar os dois ZIPs, o app os extrai e abre uma janela para escolher a pasta `android_XX` do Stomo Base e a pasta do dispositivo no Stomo Devices. O conteúdo comum do Stomo Base (por exemplo, `product/`, `system/` e `system_ext/`) é aplicado a todos os aparelhos. Somente as variantes escolhidas são mescladas na raiz da ROM; os arquivos do dispositivo são aplicados por último para prevalecer em caso de conflito.

## Formato da saída

O ZIP gerado atualmente contém as partições extraídas e o diretório `vbmeta_patched`; ele ainda não reconstrói imagens sparse prontas para flash.
