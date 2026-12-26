# 🔑 Ключ подписи Джарвиса

Android ставит обновление только поверх APK, подписанного **тем же ключом**.
Если ключ потерян, обновиться «поверх» нельзя — остаётся удалять приложение.
Поэтому ключ лежит в репозитории в нескольких видах, и сборка сама проверяет,
что подписала именно им.

## Что здесь лежит

| файл | что это |
|------|---------|
| `jarvis.jks` | рабочий ключ (PKCS12). Пароль хранилища и ключа: `jarvis25`, алиас: `jarvis` |
| `backup/jarvis.jks.sha256` | контрольная сумма рабочего файла (эталон) |
| `backup/jarvis.jks.b64.1 … .4` | тот же ключ, порезанный на 4 части в base64 |
| `backup/cert.sha256` | отпечаток сертификата (SHA-256). Им `build-apk.sh` сверяет готовый APK |

Текущий отпечаток сертификата:
`ae123425b8943c4e8a31040fba883a81b860387a872017c07ade4af45de1346f`

## Если ключ пропал или повреждён

```bash
bash scripts/restore-keystore.sh          # соберёт jarvis.jks из частей и сверит сумму
bash scripts/restore-keystore.sh --verify  # только проверить
```

Собрать вручную (если скриптов под рукой нет):

```bash
cat keystore/backup/jarvis.jks.b64.* | tr -d ' \r\n\t' | base64 -d > keystore/jarvis.jks
sha256sum -c <(cat keystore/backup/jarvis.jks.sha256 | sed 's|$|  keystore/jarvis.jks|')
```

Части — это **один** base64-поток, разрезанный по порядку номеров: склеивать
только `1 → 2 → 3 → 4`.

## Копия в Google Drive

Копия лежит на Диске владельца (`pidid64@gmail.com`), доступ только у него:

- файл: `Jarvis-keystore-backup.txt`
- id: `1N9Y-YjpALdtAbzVtZmkQu7o-hjNOJEK9`
- ссылка: https://drive.google.com/file/d/1N9Y-YjpALdtAbzVtZmkQu7o-hjNOJEK9/view

Внутри — заголовок с паролем, обеими контрольными суммами и base64 ключа
(76 символов в строке, между маркерами `BEGIN`/`END`). Проверено: декодирование
файла из Drive даёт ключ с той же SHA-256, что и `backup/jarvis.jks.sha256`.

Если смена ключа — обновите и копию: `bash scripts/restore-keystore.sh --export`
и замените содержимое файла на Диске.

## Копия «в сейф»

```bash
bash scripts/restore-keystore.sh --export > jarvis-key-backup.txt
```

Положите файл в менеджер паролей или на свой диск. Восстановление из него:
`base64 -d` из строк между комментариями → `jarvis.jks`, затем сверить сумму.

## Сборка

`scripts/build-apk.sh` перед подписью сам вызывает `restore-keystore.sh`, а после
подписи сверяет отпечаток с `backup/cert.sha256`. Если отпечаток другой —
сборка **останавливается**: такой APK всё равно не установится поверх.

Новый ключ создаётся только осознанно:

```bash
JARVIS_ALLOW_NEW_KEY=1 bash scripts/build-apk.sh   # затем: bash scripts/backup-keystore.sh
```

После этого отпечаток в `backup/cert.sha256` тоже новый, и все предыдущие
установки придётся один раз переустановить.

## Безопасность

Пароль ключа (`jarvis25`) известен и лежит в репозитории — это осознанный
компромисс ради того, чтобы обновления работали всегда. Если репозиторий
публичный, любой может подписать APK, который Android примет как обновление
Джарвиса на вашем телефоне. Варианты строже:

1. сделать репозиторий приватным;
2. заменить ключ своим (`keytool -genkeypair -keystore keystore/jarvis.jks \
   -storepass … -alias jarvis -keyalg RSA -keysize 2048 -validity 10950 \
   -dname "CN=…"`), затем `bash scripts/backup-keystore.sh` — приняв одну
   переустановку приложения.
