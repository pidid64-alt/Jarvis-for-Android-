#!/usr/bin/env bash
# ============================================================
#  Ключ подписи Джарвиса: проверка и восстановление.
#
#  Зачем: Android ставит обновление только поверх APK, подписанного ТЕМ ЖЕ
#  ключом. Если ключ терялся, приходилось удалять приложение и ставить заново.
#  Поэтому ключ лежит в репозитории в двух видах:
#    1) keystore/jarvis.jks            — рабочий файл
#    2) keystore/backup/*.b64.1…4      — он же, порезанный на части (base64)
#  плюс эталонная контрольная сумма keystore/backup/jarvis.jks.sha256.
#
#  Использование:
#    bash scripts/restore-keystore.sh            # восстановить, если пропал/битый
#    bash scripts/restore-keystore.sh --verify   # только проверить
#    bash scripts/restore-keystore.sh --export   # напечатать копию для сейфа
# ============================================================
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
KS="$ROOT/keystore/jarvis.jks"
BACKUP="$ROOT/keystore/backup"
SUM_FILE="$BACKUP/jarvis.jks.sha256"
MODE="${1:-restore}"

sha_of() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | cut -d' ' -f1
  else
    shasum -a 256 "$1" | cut -d' ' -f1
  fi
}

expected() { tr -d ' \r\n' < "$SUM_FILE"; }

fail() { echo "ОШИБКА: $*" >&2; exit 1; }

[ -f "$SUM_FILE" ] || fail "нет эталонной суммы $SUM_FILE"
WANT="$(expected)"

verify_file() {
  local f="$1" got
  [ -f "$f" ] || return 1
  got="$(sha_of "$f")"
  [ "$got" = "$WANT" ]
}

build_from_parts() {
  local out="$1" parts
  parts=$(ls "$BACKUP"/jarvis.jks.b64.* 2>/dev/null | sort || true)
  [ -n "$parts" ] || fail "нет частей ключа в $BACKUP"
  # части — это один base64-поток: склеиваем по порядку и декодируем
  cat $parts | tr -d ' \r\n\t' | base64 -d > "$out" 2>/dev/null \
    || fail "не смог декодировать части ключа"
}

case "$MODE" in
  --verify)
    if verify_file "$KS"; then
      echo "ключ на месте, контрольная сумма совпадает"
      echo "SHA-256 файла: $WANT"
    else
      echo "ключа нет или он не тот (ожидался SHA-256 $WANT)" >&2
      exit 1
    fi
    ;;

  --export)
    # Копия для сейфа: файл + сумма. Можно сохранить где угодно и восстановить
    # командой: base64 -d > jarvis.jks
    echo "# Джарвис: ключ подписи (keystore/jarvis.jks)"
    echo "# восстановить: base64 -d <<'EOF' > jarvis.jks && sha256sum -c -"
    echo "# $WANT  jarvis.jks"
    echo "# пароль хранилища и ключа: jarvis25, алиас: jarvis"
    base64 -w0 "$KS" 2>/dev/null || base64 "$KS" | tr -d '\n'
    echo
    echo "# EOF"
    ;;

  restore|"")
    if verify_file "$KS"; then
      echo "ключ подписи на месте (SHA-256 $WANT)"
      exit 0
    fi
    echo "==> ключ отсутствует или повреждён — восстанавливаю из частей"
    mkdir -p "$ROOT/keystore"
    TMP="$(mktemp)"
    build_from_parts "$TMP"
    if ! verify_file "$TMP"; then
      rm -f "$TMP"
      fail "собранный ключ не совпал с эталонной суммой — части повреждены"
    fi
    mv "$TMP" "$KS"
    echo "==> готово: $KS (SHA-256 $WANT)"
    ;;

  *)
    fail "неизвестный режим: $MODE (есть --verify и --export)"
    ;;
esac
