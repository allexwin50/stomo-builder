# Stomo Builder (Android App)

App nativo em Kotlin + Jetpack Compose (Material You / Monet) para transformar Motorola Stock ROM em **Stomo ROM** diretamente no celular, sem precisar de PC ou root.

## Compilação 100% Automática via GitHub Actions

Você **não precisa baixar ou adicionar nenhum binário manualmente**. Ao subir este repositório no GitHub:
1. O workflow `.github/workflows/build-apk.yml` baixa automaticamente a última versão oficial do **`apktool.jar`**.
2. Compila e empacota na nuvem com Android NDK `r26d` os binários nativos `arm64-v8a` (`libsimg2img.so`, `liblpunpack.so`, `libextract_erofs.so`, `libzip.so` e `lib7z.so`).
3. Gera o APK pronto (`StomoBuilder-debug`) na aba **Actions** do GitHub.
