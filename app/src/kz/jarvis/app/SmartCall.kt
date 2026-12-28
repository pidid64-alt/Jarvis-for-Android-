package kz.jarvis.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.CallLog
import android.provider.ContactsContract
import android.telecom.TelecomManager
import kotlin.math.abs

/**
 * Умные звонки: поиск контакта с несколькими совпадениями и уточнением,
 * выбор SIM, показ того, кому именно звоним, журнал звонков и доклад о
 * реальной длительности после разговора.
 *
 * Всё через официальные API Android (ACTION_CALL/ACTION_DIAL + TelecomManager).
 * Системные ограничения не обходятся: если Android требует разрешение или
 * подтверждение — Джарвис его запрашивает.
 */
object SmartCall {

    /** Кандидат с номером и подписью типа («мобильный»). */
    data class Match(val name: String, val number: String, val label: String, val contactId: Long)

    /** Ожидающий звонок: чтобы после разговора доложить реальную длительность. */
    private data class PendingCall(val name: String, val number: String, val startedAt: Long)

    private var pending: PendingCall? = null

    /** Контакты, между которыми просят выбрать. */
    private var choice: List<Match> = emptyList()
    private var choiceSim: Int? = null

    // ------------------------------------------------------------ уточнение

    fun hasChoice(): Boolean = choice.isNotEmpty()

    fun choicePrompt(): String = choice.mapIndexed { i, m ->
        "${i + 1}) ${m.name} — ${m.number}${if (m.label.isBlank()) "" else " (${m.label})"}"
    }.joinToString("\n")

    fun choiceNames(): List<String> = choice.map { it.name }

    /** Пользователь выбрал из списка: «второму», «Иван Петров», «2». */
    fun resolveChoice(c: Context, said: String): CommandEngine.Outcome? {
        if (choice.isEmpty()) return null
        val list = choice.map { CallMatch.Candidate(it.name, it.number, it.label) }
        val picked = CallMatch.choose(said, list)
        if (picked == null) {
            return CommandEngine.Outcome(
                "Не понял, кому звонить. Скажите «первому», «второму» или имя целиком."
            )
        }
        val match = choice.firstOrNull { it.number == picked.number } ?: return null
        val sim = choiceSim
        clearChoice()
        return dialMatch(c, match, sim)
    }

    fun clearChoice() {
        choice = emptyList()
        choiceSim = null
    }

    // -------------------------------------------------------------- звонки

    /**
     * «позвони маме»: находит контакты, при неоднозначности спрашивает,
     * иначе сразу звонит и говорит, кому и куда.
     */
    fun dialByName(c: Context, rawName: String, sim: Int? = null): CommandEngine.Outcome {
        if (!hasContacts(c)) return contactsNeeded(c)
        val name = CallMatch.stripSim(rawName)
        if (name.length < 2) return CommandEngine.Outcome("Кому звонить, сэр?")
        // прямой номер вместо имени
        val digits = CallMatch.digits(name)
        if (digits.length >= 5 && digits.length >= name.length - 2) {
            return dialNumber(c, name, sim)
        }

        val found = search(c, name)
        if (found.isEmpty()) {
            return CommandEngine.Outcome(
                "Контакт «$name» не найден, сэр. Открываю номеронабиратель.",
                Intent(Intent.ACTION_DIAL).task(c)
            )
        }
        if (found.size == 1) return dialMatch(c, found[0], sim)

        // ровно одно имя совпало целиком («Мама» среди «Мама 2 номер» и прочих) —
        // это и есть адресат, список тут только мешает
        CallMatch.clearWinner(name, found.map { CallMatch.Candidate(it.name, it.number, it.label) })
            ?.let { w -> found.firstOrNull { it.number == w.number }?.let { return dialMatch(c, it, sim) } }

        // несколько совпадений: показываем список и ждём ответа
        choice = found.take(5)
        choiceSim = sim
        return CommandEngine.Outcome(
            "Нашёл несколько контактов по запросу «$name»:\n" +
                choicePrompt() + "\nКому звонить? Скажите «первому», «второму» или имя целиком."
        )
    }

    /** Прямой номер: «набери +7 701 …». */
    fun dialNumber(c: Context, number: String, sim: Int? = null): CommandEngine.Outcome {
        val clean = number.trim()
        val intent = callIntent(c, clean, sim)
        val simText = simLabel(c, sim)?.let { " через $it" } ?: ""
        val verb = if (intent.action == Intent.ACTION_CALL) "Звоню" else "Набираю"
        markDialed(clean, clean)
        return CommandEngine.Outcome("$verb: $clean$simText.", intent)
    }

    private fun dialMatch(c: Context, m: Match, sim: Int?): CommandEngine.Outcome {
        val intent = callIntent(c, m.number, sim)
        val simText = simLabel(c, sim)?.let { " через $it" } ?: ""
        val verb = if (intent.action == Intent.ACTION_CALL) {
            "Разумеется, сэр. Звоню ${m.name} — ${m.number}$simText."
        } else {
            "Номер готов: ${m.name} — ${m.number}$simText. Нажмите вызов в системном окне."
        }
        markDialed(m.name, m.number)
        return CommandEngine.Outcome(verb, intent)
    }

    /** Интент звонка с учётом разрешения и выбранной SIM. */
    fun callIntent(c: Context, number: String, sim: Int?): Intent {
        val canCall = c.checkSelfPermission(Manifest.permission.CALL_PHONE) ==
            PackageManager.PERMISSION_GRANTED
        val action = if (canCall) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val i = Intent(action, Uri.parse("tel:${number.trim()}")).task(c)
        val accounts = phoneAccounts(c)
        val index = sim ?: if (Prefs.callSimFirst(c)) 0 else null
        if (accounts.isNotEmpty() && index != null && index in accounts.indices) {
            i.putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, accounts[index])
            // подстраховка для прошивок, читающих старые ключи слота
            i.putExtra("com.android.phone.extra.slot", index)
            i.putExtra("com.android.phone.force.slot", true)
        }
        return i
    }

    /** Список SIM-карт, если система его отдаёт. */
    fun phoneAccounts(c: Context): List<android.telecom.PhoneAccountHandle> = try {
        val tm = c.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
        tm.callCapablePhoneAccounts.orEmpty()
    } catch (e: SecurityException) {
        emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    /** Название SIM: «SIM 1 · Megacom». null — SIM не выбирается. */
    fun simLabel(c: Context, index: Int?): String? {
        val accounts = phoneAccounts(c)
        if (index == null || index !in accounts.indices) return null
        val label = try {
            val tm = c.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            tm.getPhoneAccount(accounts[index])?.label?.toString().orEmpty()
        } catch (e: Exception) {
            ""
        }
        return "SIM ${index + 1}" + if (label.isBlank()) "" else " · $label"
    }

    fun simInfo(c: Context): String {
        val accounts = phoneAccounts(c)
        if (accounts.isEmpty()) {
            return if (c.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                "Не вижу SIM-карты: нужно разрешение «Телефон». Выдайте его в настройках, сэр."
            } else {
                "Система не сообщает SIM-карты, сэр."
            }
        }
        val names = accounts.mapIndexed { i, _ -> simLabel(c, i) ?: "SIM ${i + 1}" }
        val multi = if (accounts.size > 1) "Звоню через первую, если не скажете другую." else ""
        return "SIM-карт: ${accounts.size} — ${names.joinToString(", ")}. $multi".trim()
    }

    // ------------------------------------------------------- завершение звонка

    fun endCall(c: Context): CommandEngine.Outcome {
        if (Build.VERSION.SDK_INT < 28) {
            return CommandEngine.Outcome(
                "Завершить звонок программно можно только на Android 9 и новее, сэр. " +
                    "Нажмите красную кнопку в системном окне звонка."
            )
        }
        if (c.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return if (c is Activity) {
                c.requestPermissions(arrayOf(Manifest.permission.ANSWER_PHONE_CALLS), 44)
                CommandEngine.Outcome(
                    "Для завершения звонка нужно разрешение «Управление звонками». " +
                        "Подтвердите запрос и повторите команду, сэр."
                )
            } else {
                CommandEngine.Outcome(
                    "Нужно разрешение «Управление звонками», сэр. Откройте приложение и выдайте его.",
                    openApp = true
                )
            }
        }
        return try {
            val tm = c.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            if (tm.isInCall) {
                @Suppress("DEPRECATION")
                tm.endCall()
                CommandEngine.Outcome("Завершаю звонок, сэр.")
            } else {
                CommandEngine.Outcome("Сейчас нет активного звонка, сэр.")
            }
        } catch (e: SecurityException) {
            CommandEngine.Outcome("Система не дала завершить звонок, сэр: нужно разрешение «Управление звонками».")
        } catch (e: Exception) {
            CommandEngine.Outcome("Не смог завершить звонок: ${e.message?.take(80)}")
        }
    }

    // --------------------------------------------------------- журнал звонков

    data class LogEntry(val name: String, val number: String, val type: Int, val date: Long, val duration: Long)

    fun log(c: Context, limit: Int = 30): List<LogEntry>? {
        if (c.checkSelfPermission(Manifest.permission.READ_CALL_LOG) !=
            PackageManager.PERMISSION_GRANTED
        ) return null
        val cols = arrayOf(
            CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE,
            CallLog.Calls.CACHED_NAME, CallLog.Calls.DURATION
        )
        val out = ArrayList<LogEntry>()
        val cur = try {
            c.contentResolver.query(
                CallLog.Calls.CONTENT_URI, cols, null, null,
                CallLog.Calls.DATE + " DESC LIMIT $limit"
            )
        } catch (e: Exception) {
            null
        } ?: return null
        cur.use { cur ->
            while (cur.moveToNext()) {
                val number = cur.getString(0).orEmpty()
                val name = cur.getString(3)?.takeIf { it.isNotBlank() } ?: number
                out.add(
                    LogEntry(
                        name = name,
                        number = number,
                        type = cur.getInt(1),
                        date = cur.getLong(2),
                        duration = cur.getLong(4)
                    )
                )
            }
        }
        return out
    }

    /** «Кто мне звонил?», «какие пропущенные?», «сколько звонков было?» */
    fun logAnswer(c: Context, s: String): CommandEngine.Outcome {
        if (c.checkSelfPermission(Manifest.permission.READ_CALL_LOG) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return if (c is Activity) {
                c.requestPermissions(arrayOf(Manifest.permission.READ_CALL_LOG), 42)
                CommandEngine.Outcome("Дайте доступ к журналу звонков (запрос появился) и повторите, сэр.")
            } else {
                CommandEngine.Outcome(
                    "Нужен доступ к журналу звонков, сэр. Откройте приложение и выдайте разрешение.",
                    openApp = true
                )
            }
        }
        val entries = log(c) ?: return CommandEngine.Outcome("Не смог прочитать журнал звонков, сэр.")

        val missed = Regex("пропущенн").containsMatchIn(s)
        val onlyToday = Regex("сегодня").containsMatchIn(s)
        val todayStart = CalendarStore.startOfDay(System.currentTimeMillis())
        val wanted = entries.filter { e ->
            (!missed || e.type == CallLog.Calls.MISSED_TYPE) && (!onlyToday || e.date >= todayStart)
        }

        if (wanted.isEmpty()) {
            return CommandEngine.Outcome(
                when {
                    missed && onlyToday -> "Сегодня пропущенных звонков нет, сэр."
                    missed -> "Пропущенных звонков в журнале нет, сэр."
                    onlyToday -> "Сегодня звонков не было, сэр."
                    else -> "Журнал звонков пуст, сэр."
                }
            )
        }

        if (missed) {
            val grouped = LinkedHashMap<String, Int>()
            for (e in wanted.take(20)) grouped[e.name] = (grouped[e.name] ?: 0) + 1
            val sb = StringBuilder("Пропущенных звонков: ${wanted.size}.")
            for ((name, count) in grouped.entries.take(5)) {
                sb.append(' ').append(name)
                if (count > 1) sb.append(" — $count раза")
                sb.append(" (последний ").append(timeShort(wanted.first { it.name == name }.date)).append(").")
            }
            val last = wanted.first()
            sb.append(" Перезвонить последнему — скажите «перезвони».")
            return CommandEngine.Outcome(sb.toString())
        }

        val sb = StringBuilder()
        val last = wanted.first()
        val kind = kindText(last.type)
        sb.append("Последний $kind звонок: ${last.name}, ${timeShort(last.date)}")
        if (last.duration > 0) sb.append(", ").append(CallMatch.durationSpeech(last.duration))
        sb.append('.')
        val more = wanted.drop(1).take(3)
        if (more.isNotEmpty()) {
            sb.append(' ').append(
                more.joinToString("; ") { "${it.name} — ${kindText(it.type)} ${timeShort(it.date)}" }
            ).append('.')
        }
        return CommandEngine.Outcome(sb.toString())
    }

    private fun kindText(type: Int): String = when (type) {
        CallLog.Calls.MISSED_TYPE -> "пропущенный"
        CallLog.Calls.OUTGOING_TYPE -> "исходящий"
        CallLog.Calls.INCOMING_TYPE -> "входящий"
        CallLog.Calls.REJECTED_TYPE -> "отклонённый"
        CallLog.Calls.BLOCKED_TYPE -> "заблокированный"
        else -> "входящий"
    }

    private fun timeShort(millis: Long): String {
        val day = CalendarStore.relativeDay(millis)
        return "$day ${CalendarStore.timeText(millis)}"
    }

    // ------------------------------------------- доклад после разговора

    private fun markDialed(name: String, number: String) {
        pending = PendingCall(name, number, System.currentTimeMillis())
    }

    /**
     * Вызывается, когда окно приложения снова на экране: если был звонок,
     * берём РЕАЛЬНУЮ длительность из журнала звонков и докладываем.
     * null — докладывать нечего (звонка не было или данных ещё нет).
     */
    fun afterCallReport(c: Context): String? {
        val p = pending ?: return null
        if (!Prefs.callReport(c)) {
            pending = null
            return null
        }
        val elapsed = System.currentTimeMillis() - p.startedAt
        if (elapsed < 4_000L) return null        // окно вернулось мгновенно — звонок не начинался
        if (c.checkSelfPermission(Manifest.permission.READ_CALL_LOG) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pending = null
            return "Звонок завершён, сэр. Точную длительность не скажу — нет доступа к журналу звонков."
        }
        val entry = log(c, 5)?.firstOrNull { e ->
            CallMatch.digits(e.number).endsWith(CallMatch.digits(p.number).takeLast(9)) &&
                e.date >= p.startedAt - 120_000L && e.type == CallLog.Calls.OUTGOING_TYPE
        }
        if (entry == null) {
            // журнал может обновиться с задержкой: ждём до 3 минут
            if (elapsed > 180_000L) {
                pending = null
                return "Звонок завершён, сэр. Длительность в журнале пока не появилась."
            }
            return null
        }
        pending = null
        return if (entry.duration <= 0) {
            "Звонок с ${p.name} не состоялся, сэр — вероятно, сбросили или было занято."
        } else {
            "Звонок с ${p.name} завершён. Продолжительность — ${CallMatch.durationSpeech(entry.duration)}."
        }
    }

    fun forgetPending() {
        pending = null
    }

    // ------------------------------------------------------------- контакты

    private fun hasContacts(c: Context) =
        c.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    private fun contactsNeeded(c: Context): CommandEngine.Outcome =
        if (c is Activity) {
            c.requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 41)
            CommandEngine.Outcome("Дайте доступ к контактам (запрос появился) и повторите команду, сэр.")
        } else {
            CommandEngine.Outcome(
                "Нужен доступ к контактам, сэр. Откройте приложение и выдайте разрешение.",
                openApp = true
            )
        }

    /** Поиск контактов по имени: SQL-выборка + нечёткое сравнение. */
    fun search(c: Context, query: String): List<Match> {
        if (!hasContacts(c)) return emptyList()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL
        )
        val tokens = query.split(' ').filter { it.length >= 2 }
        val found = ArrayList<Match>()
        val seen = HashSet<String>()

        fun queryLike(needle: String, limit: Int) {
            val cur = try {
                c.contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    projection,
                    "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                    arrayOf("%$needle%"),
                    "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC LIMIT $limit"
                )
            } catch (e: Exception) {
                null
            } ?: return
            cur.use { cur ->
                while (cur.moveToNext()) {
                    val name = cur.getString(1)?.trim().orEmpty()
                    val number = cur.getString(2)?.trim().orEmpty()
                    if (name.isEmpty() || number.isEmpty()) continue
                    val key = name.lowercase() + "|" + CallMatch.digits(number)
                    if (!seen.add(key)) continue
                    found.add(
                        Match(
                            name = name,
                            number = number,
                            label = typeLabel(c, cur.getInt(3), cur.getString(4)),
                            contactId = cur.getLong(0)
                        )
                    )
                }
            }
        }

        queryLike(query, 40)
        if (tokens.size > 1) tokens.forEach { queryLike(it, 20) }
        // падежи: «маме» → «мам», «Ивану» → «Иван»
        if (query.length >= 3) queryLike(query.dropLast(1), 20)

        val candidates = found.map { CallMatch.Candidate(it.name, it.number, it.label) }
        val ranked = CallMatch.rank(query, candidates)
        val order = ranked.map { r -> CallMatch.digits(r.number) }.toSet()
        val out = found.filter { CallMatch.digits(it.number) in order }
            .sortedByDescending { CallMatch.score(query, it.name) }
        return out
    }

    private fun typeLabel(c: Context, type: Int, custom: String?): String = try {
        ContactsContract.CommonDataKinds.Phone.getTypeLabel(c.resources, type, custom).toString()
    } catch (e: Exception) {
        ""
    }

    /** Контакт по номеру — для доклада и сообщений. */
    fun nameForNumber(c: Context, number: String): String? {
        if (!hasContacts(c)) return null
        val digits = CallMatch.digits(number).takeLast(9)
        if (digits.length < 5) return null
        val cur = try {
            c.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null, null, null
            )
        } catch (e: Exception) {
            null
        } ?: return null
        cur.use { cur ->
            while (cur.moveToNext()) {
                val n = CallMatch.digits(cur.getString(1).orEmpty())
                if (n.isNotEmpty() && (n.endsWith(digits) || digits.endsWith(n.takeLast(9)))) {
                    return cur.getString(0)
                }
            }
        }
        return null
    }

    private fun Intent.task(c: Context): Intent = apply {
        if (c !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** «Позвони маме» — подсказка для справки. */
    fun help(): String = """
        Звонки:
        • «позвони маме», «позвони Ивану», «набери +7 701 123 45 67»
        • «позвони маме со второй сим» — выбор SIM
        • «кто мне звонил», «какие пропущенные звонки»
        • «перезвони» — последнему пропущенному
        • «заверши звонок» — нужен доступ «Управление звонками»
    """.trimIndent()

    /** Сколько сейчас длящихся звонков (для проверок в UI). */
    fun inCall(c: Context): Boolean = try {
        (c.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).isInCall
    } catch (e: Exception) {
        false
    }

    /** Разница во времени для тестов и отчётов. */
    fun secondsBetween(from: Long, to: Long): Long = abs(to - from) / 1000
}
