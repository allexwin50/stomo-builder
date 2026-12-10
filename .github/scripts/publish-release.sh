#!/usr/bin/env bash
set -euo pipefail

APK_PATH="${1:-app/build/outputs/apk/release/app-release.apk}"
test -s "$APK_PATH" || { echo "[ERRO] APK release não encontrado: $APK_PATH" >&2; exit 1; }

VERSION="${APP_VERSION_NAME:-}"
VERSION_CODE="${APP_VERSION_CODE:-}"

if [ -z "$VERSION" ]; then
  VERSION="$(sed -n 's/^[[:space:]]*versionName =.*"\([^"]*\)".*/\1/p' app/build.gradle.kts | head -n 1)"
fi
if [ -z "$VERSION_CODE" ]; then
  VERSION_CODE="$(sed -n 's/^[[:space:]]*versionCode =[^0-9]*\([0-9][0-9]*\).*/\1/p' app/build.gradle.kts | head -n 1)"
fi
test -n "$VERSION" || { echo "[ERRO] Não foi possível determinar a versão do app." >&2; exit 1; }

if [[ "${GITHUB_REF:-}" == refs/tags/v* ]]; then
  TAG="$GITHUB_REF_NAME"
  if [ "$TAG" != "v$VERSION" ]; then
    echo "[ERRO] Tag $TAG não corresponde à versão do app v$VERSION." >&2
    exit 1
  fi
else
  TAG="v$VERSION"
  # Fallback de segurança caso o script seja executado fora do passo Resolve Next App Version
  if [ -z "${APP_VERSION_NAME:-}" ] && gh release view "$TAG" >/dev/null 2>&1; then
    IFS='.' read -r MAJOR MINOR PATCH <<< "$VERSION"
    while gh release view "v${MAJOR}.${MINOR}.${PATCH}" >/dev/null 2>&1; do
      PATCH=$((PATCH + 1))
    done
    VERSION="${MAJOR}.${MINOR}.${PATCH}"
    TAG="v$VERSION"
  fi
fi

OUT_APK="StomoBuilder-${TAG}-release.apk"
cp "$APK_PATH" "$OUT_APK"
sha256sum "$OUT_APK" > SHA256SUMS.txt

if gh release view "$TAG" >/dev/null 2>&1; then
  echo "[INFO] Atualizando assets da release $TAG e garantindo status Release oficial (Latest)..."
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
