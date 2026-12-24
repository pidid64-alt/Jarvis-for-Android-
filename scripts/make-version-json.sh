#!/usr/bin/env bash
# ============================================================
#  Обновляет version.json — «витрину» для системы обновлений.
#
#  Порядок выпуска новой версии:
#    1) поднять versionName/versionCode в app/AndroidManifest.xml
#    2) bash scripts/build-apk.sh
#    3) bash scripts/make-version-json.sh "что нового"  (текст необязателен)
#    4) закоммитить releases/Jarvis-vX.Y.Z.apk и version.json
#
#  Приложение сначала спрашивает GitHub Releases, а если релизов нет —
#  читает version.json из ветки main и качает APK по прямой ссылке.
# ============================================================
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

REPO="${JARVIS_REPO:-pidid64-alt/Jarvis-for-Android-}"
BRANCH="${JARVIS_BRANCH:-main}"
VERSION=$(grep -o 'android:versionName="[^"]*"' app/AndroidManifest.xml | head -1 | cut -d'"' -f2)
APK="releases/Jarvis-v${VERSION}.apk"
NOTES="${1:-}"

if [ ! -f "$APK" ]; then
  echo "Нет файла $APK — сначала соберите APK: bash scripts/build-apk.sh" >&2
  exit 1
fi

SIZE=$(stat -c%s "$APK")
URL="https://raw.githubusercontent.com/${REPO}/${BRANCH}/${APK}"
PAGE="https://github.com/${REPO}/releases"

# JSON собираем в python: текст notes может содержать кавычки и переводы строк
VERSION="$VERSION" SIZE="$SIZE" URL="$URL" PAGE="$PAGE" NOTES="$NOTES" \
python3 - "$ROOT/version.json" <<'PY'
import json, os, sys

path = sys.argv[1]
data = {
    "version": os.environ["VERSION"],
    "name": "Джарвис " + os.environ["VERSION"],
    "notes": os.environ.get("NOTES", ""),
    "apk": os.environ["URL"],
    "size": int(os.environ["SIZE"]),
    "page": os.environ["PAGE"],
}
with open(path, "w", encoding="utf-8") as f:
    json.dump(data, f, ensure_ascii=False, indent=2)
    f.write("\n")
print("version.json: версия %s, APK %.1f МБ" % (data["version"], data["size"] / 1048576))
PY
