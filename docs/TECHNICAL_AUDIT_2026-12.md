# Технический аудит J.A.R.V.I.S. for Android — 2026-12-17

## Рамки и доказательная база

Проверен checkout репозитория: Gradle/Manifest, README, Kotlin-исходники приложения, XML-ресурсы/manifest, сборочные и JVM-test scripts. В исходном состоянии было 62 Kotlin-файла приложения; добавлены `DiagnosticsActivity.kt`, `EndpointSecurity.kt`, `MemoryActivity.kt`, `MemoryStore.kt`, `SchoolModeActivity.kt` и `SchoolSchedule.kt` (итого 68). Java-файлов, Fragment, ViewModel, Repository, Worker, Room/DataStore-схем и Android instrumented-test source sets нет. APK собран offline script; физическое устройство и инструментальные измерения не доступны.

## A. Фактический профиль проекта

- Версия: `2.9.5`, `versionCode=20` — `/app/build.gradle.kts` и `app/AndroidManifest.xml`.
- Один Android application module `:app`; Kotlin 1.9.24, Android Gradle Plugin 7.4.2; `compileSdk=34`, `targetSdk=34`, `minSdk=26`, JVM target 1.8.
- UI: обычные `Activity` + XML / программный View; кастомный `OrbView`; нет Compose/Navigation/DI.
- Сетевой стек: `HttpURLConnection` и ручная JSON-сборка (`org.json`), без внешних Gradle dependencies и без общего HTTP клиента.
- Хранилище: `SharedPreferences`, небольшие внутренние файлы; нет БД и ORM.
- Тесты: shell-скрипты `scripts/test-logic.sh`, `scripts/test-commands.sh`, JVM harness в `tools/`; Gradle test tasks не настроены.

### Карта архитектуры и файлов

```text
Android Application (App)
 ├─ MainActivity + activity_main.xml → Conversation / CommandEngine
 │    ├─ SpeechRecognizer / Voice / TtsController / OrbView
 │    ├─ Llm → GeminiClient | OpenAiClient | AnthropicClient
 │    └─ CommandEngine → SystemCommands, Hands, Notify, Geo, Weather, WebSearch,
 │                       Lists, ReminderScheduler, Deck/Research и другие команды
 ├─ SettingsActivity + activity_settings.xml → Prefs, провайдеры, голос, сервисы
 ├─ SchoolModeActivity → schedule gate → системная Camera intent → Gemini image API
 └─ Android services/receivers:
      WakeWordService, OpenWifiService, AutoReplyService,
      AutoSendService, BootReceiver, ReminderReceiver
```

Компоненты по исходникам: `App.kt` — lifecycle-флаг UI и notification channels; `MainActivity.kt` — главный чат, голосовая сессия; `SettingsActivity.kt` — настройки; `CommandEngine.kt` — большой диспетчер команд; `Llm.kt` — единая точка выбора провайдера; `Providers.kt`, `LlmRequests.kt` — каталог и тела запросов; клиенты — `GeminiClient.kt`, `OpenAiClient.kt`, `AnthropicClient.kt`; голос — `WakeWordService.kt`, `SpeechState.kt`, `SpeechChain.kt`, `Speaker.kt`, `TtsController.kt`, `Voice*.kt`, `Emotion.kt`; автоматизация/сервисы — `AutoReply*`, `AutoSend*`, `Hands.kt`, `OpenWifi*`, `Reminder*`, `BootReceiver.kt`; локальные функции — `MathEngine.kt`, `Lists.kt`, `Deck*.kt`, `Geo.kt`, `Weather.kt`, `WebSearch.kt`, `Research*.kt` и т. д.

Архитектура по факту — одно-модульное приложение с централизованной маршрутизацией LLM, но бизнес-логика, Android APIs, UI и фоновые сценарии тесно связаны; generic cloud-клиенты дублируют `HttpURLConnection`/обработку ошибок. Отдельных repository/use-case и DI нет. Добавлена ограниченная явная encrypted memory, но нет semantic/vector memory, формального tools permission registry и plugin sandbox.

## B. Проверенные возможности

| Возможность | Статус по исходникам |
|---|---|
| Голосовой чат, SpeechRecognizer, TTS, wake-word | Реализовано; постоянное фоновое ожидание зависит от разрешения микрофона, FGS и ограничений ОС |
| Gemini/OpenAI-compatible/Claude API | Реализованы текстовые клиенты и общий `Llm` router; качество конфигураций/моделей зависит от введённых пользователем данных |
| Ollama/LM Studio | Реализованы через OpenAI-compatible endpoint; для Ollama нужен корректный endpoint, доступный телефону; loopback разрешён только локально и без ключа после этого изменения |
| Команды Android, напоминания, презентации | Частично/по конкретной команде; проверять каждую интеграцию на физическом устройстве |
| Wi‑Fi recovery, автоответчик, Accessibility auto-send | Реализованы, но требуют явного включения системных возможностей и имеют повышенный риск/ограничения ОС |
| Gemini Vision School Mode | Добавлен ограниченный пользовательский flow: расписание, вызов камеры, явный Auto Upload, сжатие, Gemini image endpoint, ответ, ручный retry и локальная текстовая история |
| Автоматическое обнаружение любых новых снимков системы | Не реализовано намеренно: не сканируем галерею и не наблюдаем MediaStore в фоне; камера запускается из JARVIS, что ограничивает источник текущим захватом |
| История с миниатюрами/локальными фото и сроком хранения | Частично: opt-in история ответов/модели/времени до 30 записей; само изображение и миниатюра не сохраняются приложением |
| Долговременная пользовательская память | Частично реализована: только явные записи, переключатель OFF по умолчанию, поиск, удаление записи/всей памяти, шифрование; диалоги автоматически не сохраняются |
| Multi-tool permission registry, plugin isolation/sandbox | Не реализовано |
| Diagnostics экран | Реализован on-demand для RAM/PSS, доступной памяти, сети, батареи, активной модели и статусов prefs; CPU показан как cumulative process CPU time, не процент |
| Термальная телеметрия CPU, графики/периодические показатели, измеренные профили батареи | Не реализовано/не измерено |

## C. Безопасность

### Исправлено в этом изменении

| Файл | Проблема / доказательство | Критичность | Причина и исправление |
|---|---|---:|---|
| `app/src/kz/jarvis/app/Prefs.kt` | Ключи провайдеров прежде сохранялись как `key_<id>` и legacy `api_key` открытым текстом в `SharedPreferences` | Высокая | Добавлено AES/GCM шифрование через Android Keystore; старые ключи мигрируют при первом чтении, после успешного шифрования plaintext удаляется. Ошибка дешифрования не возвращает ключ в открытом виде. |
| `app/AndroidManifest.xml` | Android Auto Backup был включён для пользовательских настроек и старых plaintext preferences | Средняя | `allowBackup=false`; новые ключи всё равно шифруются отдельно. Это повышает приватность, но отключает резервное копирование данных приложения. |
| `app/src/kz/jarvis/app/AutoReplyService.kt` | Ранее `AutoLog` записывал содержимое входящего сообщения, имя контакта и текст автоответа во внутренний файл | Высокая | Убраны snippets, имена/тексты и сырые exception details из постоянного диагностического журнала; оставлены статусы и счётчики. При первом старте после обновления `AutoLog.sanitizeLegacy` удаляет старый лог один раз, поскольку он мог содержать приватные snippets. |
| `app/src/kz/jarvis/app/EndpointSecurity.kt`, `GeminiClient.kt`, `OpenAiClient.kt`, `AnthropicClient.kt` | Клиенты принимали настраиваемые endpoints; OpenAI-compatible клиент отправляет Bearer key, следовательно HTTP endpoint мог раскрыть ключ/текст | Высокая | Добавлена проверка HTTPS, отсутствие userinfo в URL; единственное исключение — HTTP loopback (`localhost`, `127.0.0.1`) для запросов без ключа (Ollama на самом устройстве). `network_security_config.xml` запрещает cleartext по умолчанию и разрешает только эти loopback hosts. Gemini/Anthropic требуют HTTPS. |

### Оставшиеся подтверждённые риски

| Файл | Проблема | Критичность | Причина / рекомендуемое исправление |
|---|---|---:|---|
| `app/src/kz/jarvis/app/AutoReplyService.kt`, `Llm.kt` | При явно включённом автоответчике уведомления поддерживаемых мессенджеров обрабатываются и текст отправляется выбранному облачному провайдеру | Высокая / privacy | Это часть функции, не скрытая отправка по умолчанию: тумблер выключен первоначально. Нужны более заметное согласие перед включением, per-app allowlist и локальный preview политики данных. |
| `app/src/kz/jarvis/app/AutoSendService.kt`, `app/res/xml/accessibility_auto.xml` | Accessibility разрешён читать содержимое окна и нажимать кнопки; при включённой функции может автоматически нажать Send в WhatsApp после команды | Высокая | Защищено явным системным включением и armed expected text, но отправка необратима и зависит от accessibility tree. Рекомендуются подтверждение каждого сообщения, отдельная настройка auto-send по умолчанию OFF и тестирование UI разных версий WhatsApp. |
| `app/src/kz/jarvis/app/AutoSendService.kt` | Опциональный `screenWatch` собирает до 1 800 символов текста активного экрана и передаёт через `Llm.complete`; ограничение интервала — 5 минут, исключён только собственный пакет | Высокая / privacy | Настройка по умолчанию выключена, но allowlist чувствительных приложений/per-screen подтверждения не найдено. Рекомендуется сделать ручной запрос основным режимом и показывать явный индикатор/диалог перед отправкой экранного текста. |
| `app/AndroidManifest.xml` | Объявлены чувствительные разрешения (контакты, звонки/call log, геолокация, Wi‑Fi state/change, overlay, exact alarms, ignore battery optimization) для разных функций | Средняя | В манифесте перечислены разные сценарии; требуется на устройстве подтвердить, что каждый permission спрашивается только в момент использования и что непользуемые разрешения удалены. |
| `app/src/kz/jarvis/app/AutoReplyService.kt` | Автоматическая отправка сформированного моделью ответа через `RemoteInput` без ручной проверки текста | Высокая | Автоответчик opt-in, но генерация может ошибаться. Добавить preview/подтверждение по умолчанию, лимиты адресатов и ограничение опасных контекстов. |
| `app/src/kz/jarvis/app/GeminiClient.kt`, `OpenAiClient.kt`, `AnthropicClient.kt` | Для обычных запросов таймаут чтения до 120 секунд и single-thread executor без доступного пользователю cancellation; несколько операций могут ожидать в очереди | Средняя | School Mode ограничен отдельным 90-секундным запросом и Future cancellation, но отмена уже отправленного HTTP запроса не гарантирует разрыв сокета. Следующий шаг — единый cancellable transport с bounded queue. |
| `scripts/build-apk.sh`, `scripts/test-logic.sh`, `scripts/test-commands.sh` | Kotlin compiler был обёрнут в `... || true`, из-за чего код возврата компилятора игнорировался | Средняя / качество теста | Теперь вывод сохраняется в `kotlinc.log`; ненулевой код компиляции завершает сборку/тест с ошибкой. Syntax-check shell пройден. |

Не обнаружено захардкоженных API-ключей при поиске в исходниках; это не заменяет секрет-сканер всего Git history и собранных APK. Keystore защищает данные в состоянии покоя, но не исключает извлечение ключа из скомпрометированного/rooted устройства во время использования или из памяти процесса.

## D. Производительность и тест-план

Числа RAM/CPU/батареи/температуры/latency не получены: физического Android-устройства и работающего ADB здесь нет. Заявлять измерения нельзя. В исходниках есть повторное использование SpeechRecognizer и адаптивные интервалы энергосбережения, описанные README; они не были инструментально подтверждены в этой среде. Wake-word и фоновый microphone FGS объективно остаются основными постоянными потребителями энергии.

Рекомендуемый device-run с записью `dumpsys meminfo`, `top`, Battery Historian/`dumpsys batterystats`, температуры батареи и времени ответа:

1. 30 минут с выключенным экраном (wake-word ON/OFF контроль).
2. 30 минут голосового диалога.
3. 20 циклов переключения провайдера и сетевых ошибок.
4. Потеря/восстановление интернета и HTTP 429/5xx.
5. 50 включений/выключений voice mode.
6. Сворачивание/возврат и смена конфигурации Activity.
7. Блокировка/разблокировка; Android 14+ ограничения microphone FGS.
8. Длительная работа service, reboot, force-stop и возврат после разрешённого запуска.

Регистрировать baseline + delta RAM, CPU %, mAh/час, температуру, p50/p95 ответа, ANR/crash и число рестартов recognizer. Эти сценарии не выполнялись.

## E. ИИ-архитектура

Реальный AI router уже существует: `Llm` считывает provider/key/model/base URL из `Prefs` и направляет к одному из трёх протокольных клиентов. OpenAI-compatible протокол покрывает OpenAI, DeepSeek, Groq, OpenRouter, Ollama, Mistral/Together/custom; Gemini и Anthropic имеют отдельные форматы. Это не эквивалент маршрутизации задач, budget control, retries/backoff, streaming или structured tools. Новая `MemoryStore` даёт только user-triggered note memory (до 100 записей, до 800 символов каждая, Keystore encrypted); она не инжектируется в каждый prompt и не имеет embeddings.

School Mode вызывает Gemini напрямую с multimodal request: JPEG `inline_data` + закреплённая инструкция, HTTPS, ограничение 6 MiB после JPEG-сжатия, модель из Gemini preferences, `connectTimeout=15s`, `readTimeout=90s`. Generic image adapter для иных провайдеров не добавлялся.

Целевая архитектура остаётся следующим этапом: `Input → command parsing → policy/consent → task router → provider/tool adapters → user confirmation → executor → output`; semantic memory, permission-aware tool registry и plugin sandbox отсутствуют.

## F. Исправленные/добавленные файлы

- `/app/src/kz/jarvis/app/Prefs.kt` — Keystore-шифрование API keys/history/memory с migration и безопасным статусом ошибки; opt-in prefs School Mode/memory.
- `/app/src/kz/jarvis/app/MemoryStore.kt`, `MemoryActivity.kt`, `CommandEngine.kt` — явная encrypted note memory, команды «запомни», «найди в памяти», CRUD UI и ограниченное чтение prefs только для специальных command candidates.
- `/app/src/kz/jarvis/app/DiagnosticsActivity.kt` — on-demand диагностика без фонового polling.
- `/app/src/kz/jarvis/app/EndpointSecurity.kt` — HTTPS/loopback endpoint policy.
- `/app/src/kz/jarvis/app/GeminiClient.kt` — Gemini Vision upload, лимиты тела, status/errors и HTTPS guard.
- `/app/src/kz/jarvis/app/OpenAiClient.kt`, `/app/src/kz/jarvis/app/AnthropicClient.kt` — endpoint validation.
- `/app/src/kz/jarvis/app/AutoReplyService.kt`, `AutoLog.kt`, `App.kt` — удалены содержимое сообщений/имена/ответы из persisted log; старый потенциально чувствительный лог очищается при первом запуске новой версии.
- `/app/src/kz/jarvis/app/SchoolSchedule.kt` — чистая логика рабочего календаря Asia/Almaty, Mon–Fri, настраиваемые границы времени.
- `/app/src/kz/jarvis/app/SchoolModeActivity.kt` — UI, opt-in, scheduling gate, system camera intent, проверка снимка, JPEG resize, Gemini, cancel/retry, opt-in текстовая история.
- `/app/src/kz/jarvis/app/MainActivity.kt`, `/app/res/layout/activity_main.xml` — входы в School Mode, Memory и Diagnostics.
- `/app/build.gradle.kts`, `/app/AndroidManifest.xml`, `/README.md` — версия 2.9.5/code 20 и release notes с предупреждением о debug certificate.
- `/app/src/kz/jarvis/app/CommandEngine.kt` — prefs lookup для pending study убран из каждой обычной команды; обработчики memory доступны через явные фразы.
- `/app/AndroidManifest.xml`, `/app/res/xml/network_security_config.xml` — School activity, camera intent visibility, отключён Auto Backup, cleartext запрещён кроме локального Ollama loopback.
- `/tools/LogicTest.kt`, `/scripts/test-logic.sh` — тест-кейсы расписания и endpoint policy добавлены в JVM suite.
- `/scripts/build-apk.sh`, `/scripts/test-commands.sh` — ошибки Kotlin compiler больше не маскируются `|| true`; проверено `bash -n`.

## G. School Mode: фактическое поведение патча

- Выключен по умолчанию; два независимых согласия: School Mode и Auto Upload. Voice Response и Photo History также отдельные выключенные настройки.
- График: будни, зона `Asia/Almaty`, defaults 08:00–14:00; время редактируется диалогами. Активность проверяется до открытия камеры и повторно после возврата, retry — только вручную и только в активном расписании. Нет фоновой очереди, поэтому офлайн-фото не отправляется позже автоматически.
- Источник: камера запускается из School Mode через `MediaStore.ACTION_IMAGE_CAPTURE` и индивидуальный output URI. Нет сканирования галереи/старых фотографий/скриншотов и нет фонового MediaStore observer. Это безопаснее, но является компромиссом, а не встроенным previewfinder/JARVIS CameraX экраном.
- Gemini: берётся Gemini provider key/model; API key зашифрован; URL принудительно HTTPS; текст запроса — учебная инструкция из Activity; изображение уменьшается до 1600 px и JPEG <=6 MiB; отображаются стадии, ответ, ошибка, отмена, ручной retry.
- Отмена `Future` прекращает/прерывает ожидающую задачу и блокирует отображение устаревшего callback; если запрос уже ушёл в сеть, это не гарантирует, что сервер не успел его обработать.
- История хранит время, модель, статус и текст ответа, максимум 30 элементов, только при включённом Photo History; JSON шифруется тем же Android Keystore AES/GCM ключом. Фотография/миниатюра и настраиваемый срок хранения не реализованы; «очистить историю» удаляет записи локальных ответов.

## H. UI

Добавлены переходы School Mode, Memory и Diagnostics на главный экран. Memory имеет выключатель, добавление явных записей, поиск, просмотр/удаление одной записи и очистку. Diagnostics делает один снимок по нажатию и не запускает polling. Полный HUD с графиками, новые voice-wave states, процент CPU, CPU temperature и event journal не реализованы.

## I. Проверки

- `scripts/test-logic.sh`: **514 passed, 0 failed**.
- `scripts/test-commands.sh`: **78 passed, 0 failed**; во время проверки обнаружено и исправлено лишнее чтение SharedPreferences на каждой команде в `CommandEngine.study`.
- `scripts/build-apk.sh`: успешно собрал `/releases/Jarvis-v2.9.5.apk` (1,845,042 bytes); Kotlin warnings только о отсутствующих compiler-home stdlib, classpath явно передан.
- APK: `zipalign -c` пройден; `apksigner verify` успешен, v2/v3 signatures valid.
- XML parse, `git diff --check`, `bash -n` сборочных/test scripts пройдены.
- Gradle build и Android instrumented tests не запускались; физическое устройство, API 26–34+, реальная камера, Gemini API, lifecycle/permissions и runtime UI не проверены.
- APK подписан сгенерированным локальным debug keystore. Его SHA-256 signer fingerprint **не совпадает** с `releases/Jarvis-v2.9.4.apk`; обычное обновление поверх старой версии будет отклонено Android. Для production update требуется прежний signing keystore; не удаляйте старое приложение с важными данными без backup.

## J. Остаток для production

1. Получить/восстановить оригинальный release signing keystore, подписать APK тем же сертификатом и повторно проверить update path. Текущий debug APK нельзя установить поверх 2.9.4.
2. Реализовать per-message confirmation для AutoReply/AutoSend и запретить Screen Watch отправлять экранный текст без видимого действия пользователя.
3. Добавить тесты photo processing, image size, duplicate request, cancellation, history CRUD и permission denied; instrumented/device tests.
4. School Mode: CameraX встроенный preview, выбранная пользователем системная камера без фонового gallery scan; thumbnails/TTL/delete-one history только при явном согласии.
5. Заменить ручные сетевые executors на единый transport с bounded queue, structured error, retries/HTTP 429 и настоящей отменой.
6. Реализовать task-level AI routing/budget, formal tool permission registry, plugin sandbox и semantic memory; текущая memory — только opt-in notes.
7. Только после измерений на устройстве профилировать wake-word, CPU, батарею и температуру.

