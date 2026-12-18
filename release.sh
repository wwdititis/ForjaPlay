
#!/usr/bin/env bash

set -Eeuo pipefail
umask 077

trap 'echo "ERRO na linha $LINENO. Release interrompida." >&2' ERR

PROJECT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
GRADLE="$PROJECT/android/app/build.gradle"
KEYSTORE="$HOME/.keystores/forja-play-release.jks"
DOWNLOADS="$HOME/Downloads"
EXPECTED_SHA="1e37c3b027d9ea35df736cac697070709aaac2b618c69e7bfb7aa29756144a2d"

cd "$PROJECT"

CURRENT_VERSION=$(sed -nE 's/^[[:space:]]*versionName "([^"]+)".*/\1/p' "$GRADLE")
CURRENT_CODE=$(sed -nE 's/^[[:space:]]*versionCode ([0-9]+).*/\1/p' "$GRADLE")

echo "===================================="
echo "        FORJA PLAY - RELEASE"
echo "===================================="
echo "Versão atual: $CURRENT_VERSION"
echo "Version code: $CURRENT_CODE"
echo

read -rp "Nova versão (ex: 1.0.1): " VERSION

if [[ ! "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    echo "Formato de versão inválido."
    exit 1
fi

if [[ "$VERSION" == "$CURRENT_VERSION" ]] ||
   [[ "$(printf '%s\n' "$CURRENT_VERSION" "$VERSION" | sort -V | tail -n 1)" != "$VERSION" ]]; then
    echo "A nova versão deve ser superior à atual."
    exit 1
fi

NEW_CODE=$((CURRENT_CODE + 1))
BACKUP="$HOME/Backups/ForjaPlay/$VERSION"
APK_NAME="ForjaPlay-$VERSION.apk"
APK="$PROJECT/android/app/build/outputs/apk/release/app-release.apk"

if [[ -e "$BACKUP" || -e "$DOWNLOADS/$APK_NAME" ]]; then
    echo "Já existem arquivos para essa versão."
    exit 1
fi

APKSIGNER=$(find "$HOME/Android/Sdk/build-tools" -type f -name apksigner | sort -V | tail -n 1)

[[ -x "$APKSIGNER" ]]
[[ -f "$KEYSTORE" ]]
[[ -f "$PROJECT/android/keystore.properties" ]]

echo
echo "Nova versão: $VERSION"
echo "Novo version code: $NEW_CODE"

read -rp "Confirmar compilação? [s/N]: " CONFIRM

[[ "$CONFIRM" =~ ^[sS]$ ]] || exit 0

TEMP_GRADLE=$(mktemp)
cp "$GRADLE" "$TEMP_GRADLE"

SUCCESS=0

cleanup() {
    if [[ "$SUCCESS" -eq 0 ]]; then
        cp "$TEMP_GRADLE" "$GRADLE"
        echo "Versionamento anterior restaurado."
    fi
    rm -f "$TEMP_GRADLE"
}

trap cleanup EXIT

echo "[1/8] Atualizando versionamento..."

sed -i -E \
    -e "s/^([[:space:]]*versionCode )[0-9]+/\1$NEW_CODE/" \
    -e "s/^([[:space:]]*versionName )\"[^\"]+\"/\1\"$VERSION\"/" \
    "$GRADLE"

echo "[2/8] Sincronizando Capacitor..."

npx cap sync android

echo "[3/8] Compilando APK release..."

cd "$PROJECT/android"
./gradlew assembleRelease

echo "[4/8] Verificando assinatura digital..."

REPORT=$("$APKSIGNER" verify --verbose --print-certs "$APK")

echo "$REPORT"

if ! grep -Fq "Signer #1 certificate SHA-256 digest: $EXPECTED_SHA" <<< "$REPORT"; then
    echo "ERRO: certificado diferente da chave oficial."
    exit 1
fi

echo "[5/8] Criando estrutura de backup..."

mkdir -p "$BACKUP"/{codigo-fonte,assinatura,apk}

echo "[6/8] Arquivando APK e chave..."

cp "$APK" "$BACKUP/apk/$APK_NAME"
cp -p "$KEYSTORE" "$BACKUP/assinatura/"

echo "[7/8] Arquivando código-fonte..."

tar \
    --exclude='./node_modules' \
    --exclude='./android/.gradle' \
    --exclude='./android/build' \
    --exclude='./android/app/build' \
    --exclude='./android/keystore.properties' \
    --exclude='./android/local.properties' \
    --exclude='./.git' \
    --exclude='*.jks' \
    --exclude='*.keystore' \
    -czf "$BACKUP/codigo-fonte/ForjaPlay-$VERSION.tar.gz" \
    -C "$PROJECT" .

echo "[8/8] Verificando integridade..."

cd "$BACKUP"

gzip -t codigo-fonte/*.tar.gz

sha256sum codigo-fonte/*.tar.gz \
    assinatura/*.jks \
    apk/*.apk > SHA256SUMS.txt

sha256sum -c SHA256SUMS.txt

mkdir -p "$DOWNLOADS"
cp "$BACKUP/apk/$APK_NAME" "$DOWNLOADS/$APK_NAME"

SUCCESS=1

echo
echo "===================================="
echo "       RELEASE CONCLUÍDA"
echo "===================================="
echo "Versão: $VERSION"
echo "Version code: $NEW_CODE"
echo "APK: $DOWNLOADS/$APK_NAME"
echo "Backup: $BACKUP"
echo
ls -lh "$DOWNLOADS/$APK_NAME"

# Backup remoto opcional: a release local ja foi validada (SUCCESS=1).
echo
if ! python3 "$PROJECT/publish-github.py" "$VERSION"; then
    echo "ATENCAO: o backup remoto nao foi concluido."
    echo "A release local e o APK continuam validos."
    echo "Para tentar novamente (antes de alterar o projeto):"
    printf '  cd %q && python3 publish-github.py %q\n' "$PROJECT" "$VERSION"
fi
