# Stomo Builder (Android App)

App nativo em Kotlin + Jetpack Compose (Material You / Monet) para transformar Motorola Stock ROM em **Stomo ROM** diretamente no celular, sem precisar de PC ou root.

## Compilação 100% Automática via GitHub Actions

Você **não precisa baixar ou adicionar nenhum binário manualmente**. Ao subir este repositório no GitHub:
1. O workflow `.github/workflows/build-apk.yml` baixa automaticamente o **`apktool.jar`** e o pacote ARM64 oficial do **7-Zip**.
2. Baixa, prepara e empacota na nuvem os binários ARM64 usados pelo app (`libsimg2img.so`, `liblpunpack.so`, `libextract_erofs.so`, `libzip.so` e `lib7z.so`).
3. Gera o APK pronto (`StomoBuilder-debug`) na aba **Actions** do GitHub.
