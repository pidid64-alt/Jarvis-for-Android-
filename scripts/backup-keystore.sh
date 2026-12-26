#!/usr/bin/env bash
# ============================================================
#  Обновляет резервную копию ключа подписи.
#
#  Когда запускать:
#    • после создания нового ключа (JARVIS_ALLOW_NEW_KEY=1 scripts/build-apk.sh);
#    • если правили keystore/jarvis.jks вручную.
#
#  Что делает:
#    keystore/backup/jarvis.jks.sha256  — контрольная сумма файла
#    keystore/backup/cert.sha256        — отпечаток сертификата (им сверяется сборка)
#    keystore/backup/jarvis.jks.b64.*   — сам ключ, порезанный на части
# ============================================================
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
KS="$ROOT/keystore/jarvis.jks"
BACKUP="$ROOT/keystore/backup"
PARTS=4

[ -f "$KS" ] || {
  echo "Нет $KS — нечего резервировать." >&2
  echo "Если ключ пропал, восстановите его: bash scripts/restore-keystore.sh" >&2
  exit 1
}

mkdir -p "$BACKUP"

# 1) контрольная сумма
if command -v sha256sum >/dev/null 2>&1; then
  sha256sum "$KS" | cut -d' ' -f1 > "$BACKUP/jarvis.jks.sha256"
else
  shasum -a 256 "$KS" | cut -d' ' -f1 > "$BACKUP/jarvis.jks.sha256"
fi

# 2) ключ по частям (base64, 76 символов в строке)
rm -f "$BACKUP"/jarvis.jks.b64.*
TMP="$(mktemp)"
base64 -w0 "$KS" > "$TMP" 2>/dev/null || base64 "$KS" | tr -d '\n' > "$TMP"
python3 - "$TMP" "$BACKUP" "$PARTS" <<'PY'
import sys
src, out_dir, parts = sys.argv[1], sys.argv[2], int(sys.argv[3])
data = open(src, encoding="ascii").read().strip()
chunk = (len(data) + parts - 1) // parts
n = 0
for i in range(parts):
    piece = data[i * chunk:(i + 1) * chunk]
    if not piece:
        continue
    n += 1
    with open(f"{out_dir}/jarvis.jks.b64.{n}", "w", encoding="ascii") as f:
        for j in range(0, len(piece), 76):
            f.write(piece[j:j + 76] + "\n")
print(f"частей: {n}")
PY
rm -f "$TMP"

# 3) отпечаток сертификата — им сборка проверяет, что подписала своим ключом
JAVA_BIN="${JARVIS_JAVA:-}"
if [ -z "$JAVA_BIN" ]; then
  for p in "$ROOT/toolchain/jdk/jdk4py/java-runtime/bin/java" \
           /opt/jdk/jdk4py/java-runtime/bin/java; do
    [ -x "$p" ] && { JAVA_BIN="$p"; break; }
  done
fi
KJAR="$ROOT/toolchain/detekt/detekt-cli-1.23.8/lib/detekt-cli-1.23.8-all.jar"
if [ -n "$JAVA_BIN" ] && [ -f "$KJAR" ]; then
  "$JAVA_BIN" -cp "$KJAR" sun.security.tools.keytool.Main -list -v \
    -keystore "$KS" -storepass jarvis25 -alias jarvis 2>/dev/null \
    | sed -n 's/^[[:space:]]*SHA256: //p' | head -1 \
    | tr -d ' \r' | tr 'A-F' 'a-f' | tr -d ':' > "$BACKUP/cert.sha256"
  echo "отпечаток сертификата: $(cat "$BACKUP/cert.sha256")"
else
  echo "Java не найдена — отпечаток сертификата не обновлён (файл cert.sha256 оставлен как есть)"
fi

echo "==> резервная копия обновлена в $BACKUP"
ls -1 "$BACKUP"
