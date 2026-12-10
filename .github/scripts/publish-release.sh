#!/usr/bin/env bash
set -euo pipefail

APK_PATH="${1:-app/build/outputs/apk/release/app-release.apk}"
test -s "$APK_PATH" || { echo "[ERRO] APK release não encontrado: $APK_PATH" >&2; exit 1; }

VERSION="$(sed -n 's/^[[:space:]]*versionName = "\([^"]*\)".*/\1/p' app/build.gradle.kts | head -n 1)"
VERSION_CODE="$(sed -n 's/^[[:space:]]*versionCode = \([0-9]*\).*/\1/p' app/build.gradle.kts | head -n 1)"
test -n "$VERSION" || { echo "[ERRO] Não foi possível ler versionName em app/build.gradle.kts." >&2; exit 1; }

if [[ "${GITHUB_REF:-}" == refs/tags/v* ]]; then
  TAG="$GITHUB_REF_NAME"
  if [ "$TAG" != "v$VERSION" ]; then
    echo "[ERRO] Tag $TAG não corresponde à versão do app v$VERSION." >&2
    exit 1
  fi
else
  BASE_TAG="v$VERSION"
  if gh release view "$BASE_TAG" >/dev/null 2>&1; then
    TAG="${BASE_TAG}-build.${GITHUB_RUN_NUMBER:-1}"
  else
    TAG="$BASE_TAG"
  fi
fi

OUT_APK="StomoBuilder-${TAG}-release.apk"
cp "$APK_PATH" "$OUT_APK"
sha256sum "$OUT_APK" > SHA256SUMS.txt

if gh release view "$TAG" >/dev/null 2>&1; then
  echo "[INFO] Atualizando assets da release existente $TAG e garantindo status Latest (não pré-release)..."
  gh release upload "$TAG" "$OUT_APK" SHA256SUMS.txt --clobber
  gh release edit "$TAG" --prerelease=false --latest
else
  echo "[INFO] Publicando nova release oficial $TAG (versionCode=${VERSION_CODE:-?})..."
  gh release create "$TAG" \
    "$OUT_APK" \
    SHA256SUMS.txt \
    --title "Stomo Builder $TAG" \
    --generate-notes \
    --prerelease=false \
    --latest
fi

echo "[OK] Release oficial $TAG publicada como Latest com $OUT_APK."
