package kz.jarvis.app

import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.KeyEvent
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Офлайн-движок команд: парсит фразу и управляет телефоном.
 * Возвращает null, если команда не распознана — тогда фраза уходит в Gemini.
 *
 * Работает от обычного [Context], поэтому команды выполняет и MainActivity,
 * и фоновая WakeWordService (когда приложение закрыто).
 */
object CommandEngine {

    /**
     * @param reply          что ответить (или плашка «Думаю…», если задан [async])
     * @param launch         Intent, который нужно запустить (приложению или службе)
     * @param stopTts        прервать озвучку
     * @param silent         не озвучивать ответ
     * @param async          долгая операция (сеть): (контекст, колбэк с готовым ответом)
     * @param sleepMinutes   усыпить фоновое прослушивание на N минут
     * @param stopWake       выключить фоновое прослушивание
     * @param openApp        открыть окно приложения
     * @param mood           произнести ответ этой интонацией («скажи радостно: …»),
     *                       null — настроение определяется по самому тексту
     */
    data class Outcome(
        val reply: String,
        val launch: Intent? = null,
        val stopTts: Boolean = false,
        val silent: Boolean = false,
        val async: ((Context, (String) -> Unit) -> Unit)? = null,
        val sleepMinutes: Int = 0,
        val stopWake: Boolean = false,
        val openApp: Boolean = false,
        val endDialog: Boolean = false,
        val mood: Emotion.Mood? = null
    )

    private var torchOn = false

    // ------------------------------------------------------------------ вход

    fun normalize(raw: String): String {
        val lower = raw.lowercase(Locale.ROOT).replace('ё', 'е')
        val cleaned = lower
            .replace(Regex("[^\\p{L}\\p{N}\\s+\\-*/^()=%.,:@]"), " ")
            // диктовка адреса: «почта вася собака mail.ru»
            .replace(Regex("\\s+собака\\s+"), "@")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.', '!', '?', ',', ' ')
        val noWake = WakeWords.removeFromText(cleaned)
        return noWake.ifBlank { cleaned }
    }

    fun execute(ctx: Context, raw: String): Outcome? {
        val s = normalize(raw)
        if (s.isEmpty()) return null

        // ---------- стоп / тишина ----------
        if (Regex("^(стоп|тихо|замолчи|отмена|хватит|прекрати|отстань|достаточно|тишина)$").matches(s)) {
            return Outcome("Слушаюсь, сэр.", stopTts = true, silent = true)
        }

        // ---------- входящий звонок WhatsApp: «ответить», «отклонить», «положи» ----------
        callAction(ctx, s)?.let { return it }

        greeting(s)?.let { return it }

        // ---------- отложенные подтверждения: календарь и выбор контакта ----------
        // Проверяем раньше всего: «подтверждаю», «второму», ответ временем
        // должны попасть в начатое действие, а не в общий разбор фраз.
        pendingAction(ctx, s)?.let { return it }

        // «что ты умеешь», «помощь», «команды конвертера», «что умеешь по телефону»…
        if (Regex("что (?:ты )?умеешь|что (?:ты )?можешь|что можно сказать|помощь|справк|^help$|команд[а-я]*")
                .containsMatchIn(s)
        ) {
            return Outcome(help(topic(s)))
        }

        // ---------- настройки ИИ: провайдер, ключ, модель ----------
        aiSettings(ctx, s)?.let { return it }

        // ---------- управление самой службой ----------
        serviceCmd(ctx, s)?.let { return it }

        // ---------- обновления приложения ----------
        updates(ctx, s)?.let { return it }

        // ---------- восстановление интернета через публичный Wi‑Fi ----------
        // Проверяем до общего интернет-поиска: «найди вайфай без пароля» —
        // команда телефону, а не запрос поисковику.
        openWifi(ctx, s)?.let { return it }

        // ---------- оплата проезда: «оплати проезд» ----------
        fare(ctx, s)?.let { return it }

        // ---------- камера: «посмотри вокруг», «что ты видишь» ----------
        cameraLook(ctx, s)?.let { return it }

        // ---------- анализ экрана: «скажи ответ», «что мне ответить» ----------
        screenIntel(ctx, s)?.let { return it }

        // ---------- сеть Джарвисов: устройства, сообщения, задачи ----------
        jarvisNet(ctx, s)?.let { return it }

        // ---------- ежедневный доклад и календарь ----------
        briefing(ctx, s)?.let { return it }

        // ---------- голос Джарвиса (включая эмоции: разбираются внутри voice) ----------
        voice(ctx, s)?.let { return it }

        // ---------- окна: «закрой это», «назад», «сверни» ----------
        window(ctx, s)?.let { return it }

        // ---------- касание по координатам: «нажми 300 800» ----------
        tapCommand(ctx, s)?.let { return it }

        // ---------- «что такое X»: тихо уточнить, не объявляя поиск ----------
        know(ctx, s)?.let { return it }

        // ---------- изучение темы: сначала уточняем формат ----------
        study(ctx, s)?.let { return it }

        // ---------- поиск в интернете, Клод и презентации ----------
        research(ctx, s)?.let { return it }

        // ---------- напоминания / будильники / таймеры / секундомер ----------
        reminder(ctx, s)?.let { return it }
        stopwatch(ctx, s)?.let { return it }
        alarmOrTimer(ctx, s)?.let { return it }

        // ---------- бытовые расчёты (до арифметики: там свои глаголы) ----------
        life(s)?.let { return it }

        // ---------- конвертер и калькулятор ----------
        convert(s)?.let { return it }
        math(s)?.let { return it }

        // ---------- курсы валют и погода (сеть) ----------
        rates(s)?.let { return it }
        weather(ctx, s)?.let { return it }

        // ---------- календарь, время и дата ----------
        dateFacts(s)?.let { return it }
        timeDate(s)?.let { return it }

        // ---------- состояние телефона ----------
        deviceInfo(ctx, s)?.let { return it }
        SystemCommands.deviceFacts(ctx, s)?.let { return it }

        // ---------- фонарик ----------
        torch(ctx, s)?.let { return it }

        // ---------- громкость, звук, плеер, экран ----------
        volume(ctx, s)?.let { return it }
        SystemCommands.media(ctx, s)?.let { return it }
        SystemCommands.screen(ctx, s)?.let { return it }
        mediaApp(ctx, s)?.let { return it }
        music(ctx, s)?.let { return it }
        player(ctx, s)?.let { return it }

        // ---------- сети и системные настройки ----------
        SystemCommands.panels(ctx, s)?.let { return it }
        systemPanel(ctx, s)?.let { return it }

        // ---------- магазины приложений ----------
        SystemCommands.market(ctx, s)?.let { return it }

        // ---------- списки покупок и заметки ----------
        lists(ctx, s)?.let { return it }

        // ---------- связь ----------
        // звонок — раньше сообщения: «позвони в ватсап маме» не должно
        // превращаться в «кому и что написать»
        waCall(ctx, s)?.let { return it }
        waSend(ctx, s)?.let { return it }
        sms(ctx, s)?.let { return it }
        SystemCommands.share(ctx, s)?.let { return it }
        callExtras(ctx, s)?.let { return it }
        call(ctx, s)?.let { return it }
        SystemCommands.callLog(ctx, s)?.let { return it }

        // ---------- карта ----------
        nav(ctx, s)?.let { return it }

        // ---------- интернет ----------
        web(ctx, s)?.let { return it }

        // ---------- камера ----------
        camera(ctx, s)?.let { return it }

        // ---------- работа с текстом ----------
        TextTools.ask(s)?.let { return Outcome(it) }

        // ---------- всякое: монетка, кубик, анекдот, пароль… ----------
        Randoms.ask(s)?.let { return Outcome(it) }

        // ---------- «домой» ----------
        if (Regex("^(домой|на главный экран|главный экран|рабочий стол|на домашний экран)$").matches(s)) {
            return Outcome("Возвращаю на главный экран.", Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME).withTask(ctx))
        }

        // ---------- открыть приложение (самое общее — в конце) ----------
        openCmd(ctx, s)?.let { return it }

        return null // не понял — отдаём ИИ
    }

    // ------------------------------------------------------------ голос Джарвиса

    /** «голос брони», «говори ниже», «проверь голос», «какие есть голоса». */
    private fun voice(ctx: Context, s: String): Outcome? {
        // эмоции проверяем первыми: «проверь эмоции» и «проверь голос» — разные команды
        Emotion.parse(s)?.let { cmd ->
            return when (cmd) {
                // настроение фразы передаём озвучке: она произнесёт её нужной интонацией
                is Emotion.Cmd.Say -> Outcome(Voice.runEmotion(ctx, cmd), mood = cmd.mood)
                else -> Outcome(Voice.runEmotion(ctx, cmd))
            }
        }
        val cmd = VoiceProfile.parse(s) ?: return null
        val reply = Voice.run(ctx, cmd)
        if (cmd === VoiceProfile.Cmd.Settings) {
            return Outcome(reply, Intent(ctx, SettingsActivity::class.java).withTask(ctx))
        }
        return Outcome(reply)
    }

    // ------------------------------------------ изучение темы

    /**
     * «Помоги изучить тему X» — не запускает длинный ответ вслепую: сначала
     * предлагает рассказ или видео. Выбор хранится, поэтому следующую фразу
     * («расскажи»/«включи видео») можно сказать голосом без повторения темы.
     */
    private fun study(ctx: Context, s: String): Outcome? {
        val pending = Prefs.pendingStudyTopic(ctx)
        if (pending.isNotBlank()) {
            val video = Regex("видео|ролик|ютуб|youtube|посмотрим|покажи").containsMatchIn(s)
            val tell = Regex("расскаж|объясн|текст|устно|сам").containsMatchIn(s)
            if (video || tell) {
                Prefs.clearPendingStudyTopic(ctx)
                if (video) {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + q(pending)))
                        .withTask(ctx)
                    return Outcome("Включаю видео по теме «$pending».", intent, endDialog = true)
                }
                val plan = ResearchPlan.Plan(ResearchPlan.Kind.RESEARCH, pending)
                return Outcome("Готовлю понятное объяснение темы «$pending».", async = { c, done ->
                    done(Research.handle(c, plan))
                })
            }
        }
        val m = Regex("^(?:помоги|давай)\\s+(?:мне\\s+)?(?:изучить|выучить|разобраться\\s+в)\\s+(?:тему\\s+)?(.+)$")
            .find(s) ?: return null
        val topic = m.groupValues[1].trim().trim('.', ',', '!', '?')
        if (topic.isBlank()) return Outcome("Какую тему изучаем, сэр?")
        Prefs.setPendingStudyTopic(ctx, topic)
        return Outcome("Конечно. По теме «$topic» рассказать или включить видео?")
    }

    // ------------------------------------------ поиск в интернете и презентации

    /**
     * «Поищи инфу про X и сделай презентацию», «сделай доклад про Y на 10 слайдов»,
     * «спроси у Клода Z», «открой презентацию».
     *
     * Долгая часть (поиск + Клод + файл) уходит в [Outcome.async]; пока она идёт,
     * Джарвис проговаривает первую фразу — [Outcome.reply].
     */
    private fun research(ctx: Context, s: String): Outcome? {
        val plan = ResearchPlan.parse(s) ?: return null

        if (plan.kind == ResearchPlan.Kind.OPEN_LAST) {
            return Outcome(DeckFile.openLast(ctx))
        }
        if (plan.topic.isBlank() && plan.kind == ResearchPlan.Kind.PRESENTATION) {
            return Outcome(
                "Про что делать презентацию, сэр? Скажите: «поищи инфу про Марс и сделай презентацию»."
            )
        }
        if (plan.topic.isBlank() && plan.kind == ResearchPlan.Kind.RESEARCH) {
            return Outcome("Что именно поискать, сэр?")
        }

        val hello = when (plan.kind) {
            ResearchPlan.Kind.PRESENTATION ->
                "Принято, сэр. Ищу материал по теме «${plan.topic}», отдаю Клоду и собираю " +
                    "${plan.slides} слайдов. Это займёт около минуты."
            ResearchPlan.Kind.RESEARCH ->
                "" // тихо: статус «Думаю…», без «сейчас поищу»
            ResearchPlan.Kind.CLAUDE ->
                if (plan.topic.isBlank()) "Открываю Клод, сэр." else "Передаю Клоду, сэр."
            else -> "Работаю, сэр."
        }
        return Outcome(hello, async = { c, done -> done(Research.handle(c, plan)) })
    }

    /** Определяет тему справки: «команды конвертера», «что умеешь по телефону»… */
    private fun topic(s: String): String? = when {
        Regex("конверт|перевод величин|единиц").containsMatchIn(s) -> "units"
        Regex("валют|курс").containsMatchIn(s) -> "rates"
        Regex("посч|калькуля|математ|расч|арифметик").containsMatchIn(s) -> "math"
        Regex("сеть джарвис|джарвисов|устройств[а-я]* в сети|подключ[её]нн").containsMatchIn(s) -> "net"
        Regex("анализ экрана|скриншот|скрин|на экране").containsMatchIn(s) -> "screen"
        Regex("камер|посмотри вокруг|что ты видишь|что передо мной").containsMatchIn(s) -> "camera"
        Regex("проезд|avtobys|автобис|валидатор|квиток|автобус").containsMatchIn(s) -> "fare"
        Regex("звонк|сим-?карт|набрать|перезвон").containsMatchIn(s) -> "calls"
        Regex("телефон|устройств|системн|настро").containsMatchIn(s) -> "system"
        Regex("календар|дата|время|дн").containsMatchIn(s) -> "dates"
        Regex("развлеч|шутк|игр|случа|анекдот").containsMatchIn(s) -> "fun"
        Regex("текст|слов|букв|морзе").containsMatchIn(s) -> "text"
        Regex("списк|покупк|заметк").containsMatchIn(s) -> "lists"
        Regex("голос|тембр|озвуч|эмоци").containsMatchIn(s) -> "voice"
        Regex("презентац|реферат|поиск инфы|клод|исследован").containsMatchIn(s) -> "research"
        Regex("план|доклад|календар|секретар|событ|расписан").containsMatchIn(s) -> "brief"
        else -> null
    }

    /** Полный список того, что понимает движок (для «что ты умеешь»). */
    fun help(t: String? = null): String = when (t) {
        "units" -> Units.help()
        "rates" -> Rates.help()
        "math" -> mathHelp()
        "camera" -> cameraHelp()
        "fare" -> fareHelp()
        "system" -> SystemCommands.help()
        "dates" -> DateFacts.help()
        "fun" -> Randoms.help()
        "text" -> TextTools.help()
        "lists" -> listsHelp()
        "voice" -> voiceHelp()
        "research" -> researchHelp()
        "brief" -> Briefing.help()
        "calls" -> SmartCall.help()
        "net" -> NetHub.help()
        "screen" -> ScreenIntel.help()
        else -> """
            Умею, сэр:
            • «включи/выключи фонарик», «фонарик на 10 секунд», «громче/тише», «громкость 40 процентов»
            • «яркость 30 процентов», «сделай ярче», «громкость звонка 50 процентов»
            • «пауза», «следующий трек», «перемотай вперёд», «включи музыку <название>»
            • «открой ютуб/телеграм/камеру/настройки…», «установи приложение шахматы», «удали приложение …»
            • «позвони маме», «напиши папе что задержусь», «отправь письмо на …», «кто звонил последним»
            • «будильник на 7:30», «таймер на 5 минут», «напомни через пять минут», «запусти секундомер»
            • «добавь в список покупок молоко», «что в списке покупок», «запиши заметку …»
            • «сколько будет 12 умножить на 7», «20 процентов от 150», «корень из 144»
            • «5 км в милях», «100 фаренгейта в цельсиях», «2 гб в мб», «чаевые 10 процентов от 3500»
            • «курс доллара», «100 долларов в тенге», «какая погода», «погода в Сочи»
            • «погода завтра», «погода послезавтра», «погода на неделю», «погода в субботу»
            • «который час», «время на телефоне», «сколько дней до 31 декабря», «время в Лондоне»
            • «сколько заряда», «сколько памяти», «какой у меня ip», «какой оператор», «разрешение экрана»
            • «включи/выключи шумоподавление», «шумоподавление включено?»
            • «маршрут до дома», «найди пиццу», «переведи hello», «новости», «википедия физика»
            • «сколько слов в тексте …», «переверни фразу …», «морзе привет», «транслит привет»
            • «подбрось монетку», «выбери между чаем и кофе», «загадай загадку», «придумай пароль»
            • «поищи инфу про Марс и сделай презентацию», «сделай доклад про ИИ на 10 слайдов»
            • «спроси у Клода как настроить роутер», «отправь это в Клод», «открой презентацию»
            • «голос Джарвиса», «голос брони», «женский голос», «говори ниже», «проверь голос»
            • «покажи эмоции» — скажу с интонацией; «скажи радостно: …», «выключи эмоции»
            • «закрой это», «назад», «сверни», «недавние приложения»
            • «какой у тебя провайдер», «смени провайдера», «настройки Джарвиса»
            • «включи непрерывный диалог» — говорить подряд, без повторного «Джарвис»
            • «включи автоответ» — сам отвечу в WhatsApp/Telegram; «добавь правило: никогда не отвечай маме»
            • «что сегодня по плану», «что у меня завтра», «добавь встречу завтра в 15:00» — секретарь
            • «позвони маме со второй сим», «какие пропущенные звонки», «заверши звонок»
            • «позвони по ватсапу Айгуль», «видеозвонок в ватсап маме»
            • звонят в WhatsApp: «ответить», «отклони», «положи звонок» — трубку беру сам
            • «включи сеть джарвисов», «передай второму джарвису, что я скоро буду»
            • «глобальная сеть», «открой порт на роутере» — подключение из интернета
            • «через туннель», «tailscale» — сеть без проброса порта (роутер не трогаем)
            • «созвон со вторым джарвисом», «покажи экран второму» — видно экран и слышно голос
            • «нажми 300 800», «нажми 40% 70%», «нажми в центре» — касание в точке экрана
            • «на втором телефоне включи фонарик», «по сети будильник на 7:30»
            • «скажи всем джарвисам …», «ответь второму джарвису …», «что нового в сети»
            • «найди телефон», «включи фонарик на втором джарвисе», «что у второго по плану»
            • «скажи ответ», «объясни полностью», «что мне ответить» — анализ экрана
            • «проверь обновления» — новая версия и установка прямо из Джарвиса;
              сам проверяю каждые полчаса и раз в шесть часов в фоне, скачиваю сразу
            • «спи 10 минут», «стоп», «что ты умеешь»
            Подробности по темам: «команды конвертера», «команды телефона», «календарные команды»,
            «команды для текста», «команды-развлечения», «команды списков», «курсы валют»,
            «команды голоса», «команды презентаций», «команды доклада», «команды звонков»,
            «команды сети», «команды анализа экрана», «команды камеры», «команды проезда».
            На всё остальное отвечу своими словами — провайдера ИИ (Gemini, OpenAI,
            OpenRouter, DeepSeek, Groq, Mistral, Claude или локальную Ollama) выбираете
            сами: «смени провайдера».
        """.trimIndent()
    }

    private fun fareHelp(): String = """
        Оплата проезда, сэр:
        • «оплати проезд» — определю, где вы, сниму валидатор камерой и прочитаю
          пятизначный номер, положу его в буфер и открою приложение оплаты
        • «оплати проезд 4 5 2 1 7» — если номер уже знаете (можно цифрами словами)
        • «какой номер проезда» — напомню последний
        В Avtobys: внизу вкладка «Оплата» → кнопка «Номер» (рядом с «QR»,
        «Bluetooth», «NFC») → вставить номер из буфера → подтвердить. После
        оплаты сверху появляется «Активный билет №N» — по нему и видно, что
        проезд оплачен. Ещё быстрее — кнопка «QR» в Avtobys: наведите его
        камеру на наклейку, тогда цифры вводить не нужно.
        Если включена служба спец. возможностей («Джарвис — автоотправка»),
        Джарвис сам зайдёт в «Оплата» → «Номер» и впишет цифры — вам останется
        нажать подтверждение. Платёж он не подтверждает никогда. Номер есть только в салоне — на валидаторе
        или наклейке, поэтому камера и нужна.
    """.trimIndent()

    private fun cameraHelp(): String = """
        Камера, сэр:
        • «посмотри вокруг», «что ты видишь», «что передо мной»
        • «что это за цветок», «какого цвета машина», «сколько пальцев»
        • «опиши подробно, что видно» — развёрнутое описание сцены
        • «не смотри камерой» — выключить, «смотри камерой» — вернуть
        Как это работает: по команде открывается невидимое окно, камера делает
        ОДИН кадр и закрывается, кадр уходит выбранной мультимодальной модели.
        Ничего не записывается и не хранится, фоном камера не работает.
    """.trimIndent()

    private fun mathHelp(): String = """
        Считать умею, сэр:
        • «сколько будет 12 умножить на 7», «2+2*3», «(12+8)/4»
        • «20 процентов от 150», «сколько процентов составляет 20 от 200»
        • «корень из 144», «5 в квадрате», «2 в степени 10»
        • «отними 3 от 100», «прибавь 5 к 10», «раздели 100 на 3»
        • «мой вес 80 рост 180» (ИМТ), «чаевые 10 процентов от 3500»
        • «раздели 9000 на троих», «скидка 20 процентов с 5000»
        • «площадь комнаты 3 на 4», «площадь круга радиус 5», «среднее 4 5 6»
        • «факториал 5», «нод 12 и 18», «1994 римскими»
    """.trimIndent()

    private fun voiceHelp(): String = """
        Голос, сэр:
        • «голос Джарвиса» — низкий и спокойный (стоит по умолчанию)
        • «голос брони» — самый глубокий, с эхом; «деловой голос» — быстрый доклад
        • «женский голос» — Пятница; «обычный голос» — системный, без обработки
        • «говори ниже», «говори выше», «говори быстрее», «говори медленнее»
        • «сбрось голос» — вернуть настройки профиля
        • «проверь голос» — произнесу пробную фразу; «какой у тебя голос» — расскажу
        • «настройки голоса» — открою экран, где можно выбрать конкретный голос телефона
        Эмоции и интонация:
        • «покажи эмоции» — произнесу фразу со спокойствием, радостью, тревогой и иронией
        • «скажи радостно: я закончил проект» — повторю вашу фразу нужной интонацией
          (ещё умею «грустно», «строго», «иронично», «нежно», «взволнованно», «гордо»)
        • «говори эмоциональнее», «больше эмоций» — сильнее играть интонацией
        • «поменьше эмоций» — мягче; «выключи эмоции» — ровная речь без интонации
        • «какие эмоции включены» — расскажу, как сейчас звучит голос
    """.trimIndent()

    private fun researchHelp(): String = """
        Поиск и презентации, сэр:
        • «поищи инфу про квантовые компьютеры и сделай презентацию»
        • «сделай презентацию про Марс на 12 слайдов», «подготовь доклад о нейросетях»
        • «поищи информацию про рынок кофе» — найду и перескажу голосом
        • «спроси у Клода как починить кран», «отправь это в Клод»
        • «открой презентацию» — покажу последнюю
        Как это работает: ищу в интернете (Википедия и DuckDuckGo, без ключей),
        собираю выжимку с источниками, отдаю её Клоду (по ключу Anthropic — сразу
        через API; без ключа — открываю приложение Claude и вставляю материал),
        а слайды сохраняю в «Загрузки/Jarvis» файлами .html и .md.
    """.trimIndent()

    private fun listsHelp(): String = """
        Списки и заметки (работают без интернета), сэр:
        • «добавь в список покупок молоко, хлеб»
        • «что в списке покупок», «список покупок»
        • «удали молоко из списка покупок», «очисти список покупок»
        • «запиши заметку купить подарок», «мои заметки»
        • «удали заметку подарок», «очисти заметки»
    """.trimIndent()

    /**
     * «закрой это», «назад», «сверни», «недавние приложения».
     * Жесты идут через сервис спец. возможностей — без него Android не даёт
     * закрывать чужие окна, поэтому раньше была тишина.
     */
    private fun window(ctx: Context, s: String): Outcome? {
        val kind = WindowCmd.parse(s) ?: return null
        val enabled = try {
            Hands.enabled(ctx)
        } catch (_: Throwable) {
            false
        }
        val connected = try {
            Hands.connected()
        } catch (_: Throwable) {
            false
        }
        if (!enabled && !connected) {
            val settings = try {
                AutoSend.openSettings(ctx)
            } catch (_: Throwable) {
                null
            }
            return Outcome(
                "Чтобы закрывать окна, включите «Джарвис — автоотправка» в специальных возможностях, сэр.",
                settings
            )
        }
        val ok = try {
            Hands.act(kind)
        } catch (_: Throwable) {
            false
        }
        if (!ok) {
            val settings = try {
                AutoSend.openSettings(ctx)
            } catch (_: Throwable) {
                null
            }
            return Outcome(
                if (enabled) "Сервис ещё подключается, сэр. Повторите «закрой это» через секунду."
                else "Не смог закрыть окно, сэр. Включите «Джарвис — автоотправка» в спец. возможностях.",
                settings
            )
        }
        return Outcome(WindowCmd.reply(kind))
    }

    /**
     * «Нажми 300 800» — касание в точке экрана.
     *
     * Нужно там, где текст кнопки недоступен (картинки, чужие приложения,
     * кассы, оплата). Жест делает [Hands] через службу спец. возможностей;
     * без неё Android не даёт касаться чужих окон, и мы говорим это прямо.
     */
    private fun tapCommand(ctx: Context, s: String): Outcome? {
        val tap = try { TapParse.parse(s) } catch (e: Throwable) { null } ?: return null
        val enabled = try { Hands.enabled(ctx) } catch (e: Throwable) { false }
        val connected = try { Hands.connected() } catch (e: Throwable) { false }
        if (!enabled && !connected) {
            val settings = try { AutoSend.openSettings(ctx) } catch (e: Throwable) { null }
            return Outcome(
                "Чтобы нажимать по координатам, включите «Джарвис — автоотправка» в " +
                    "специальных возможностях, сэр: без этого Android не даёт касаться чужих окон.",
                settings,
                endDialog = true
            )
        }
        val ok = try {
            if (tap.relative) {
                Hands.tapFraction(tap.fx ?: 0.5, tap.fy ?: 0.5, tap.durationMs)
            } else {
                Hands.tap(tap.x ?: 0, tap.y ?: 0, tap.durationMs)
            }
        } catch (e: Throwable) {
            false
        }
        val report = Hands.lastReport.ifBlank { if (ok) "отправлено" else "не принято" }
        AutoLog.add(ctx, "руки: нажатие ${tap.describe()} — $report")
        val size = try { Hands.size() } catch (e: Throwable) { 0 to 0 }
        return Outcome(
            if (ok) {
                "Нажал ${tap.describe()}, сэр. (${report})"
            } else {
                "Не смог нажать ${tap.describe()}, сэр: $report. Экран ${size.first}×${size.second} — " +
                    "если служба только включилась, повторите через секунду."
            },
            launch = if (ok) null else try { AutoSend.openSettings(ctx) } catch (e: Throwable) { null },
            endDialog = true
        )
    }

    /**
     * «Что такое X», «кто такой Y» — сам уточняет и отвечает, не говоря,
     * что ищет.
     */
    private fun know(ctx: Context, s: String): Outcome? {
        val q = Know.directQuery(s) ?: return null
        return Outcome(
            reply = "",
            async = { c, done -> done(Research.silent(c, q)) }
        )
    }

    // =========================================================== разделы

    private fun greeting(s: String): Outcome? = when {
        Regex("^(привет|приветик|здравствуй|здравствуйте|хай|здорово|доброе утро|добрый день|добрый вечер|доброе утро сэр)$")
            .matches(s) -> Outcome("Здравствуйте, сэр. Чем могу помочь?")
        Regex("^(как дела|как ты|как жизнь|как сам|как настроение)$")
            .matches(s) -> Outcome("Все системы в норме, сэр. Готов к работе.")
        Regex("^(спасибо|благодарю|спс|мерси)$")
            .matches(s) -> Outcome("Всегда пожалуйста, сэр.")
        Regex("^(пока|до свидания|прощай|отбой|до встречи)$")
            .matches(s) -> Outcome("До связи, сэр.")
        Regex("^(кто ты|кто ты такой|кто тебя создал|что ты за|ты кто|представься)$")
            .matches(s) -> Outcome("Я — Джарвис, ваш голосовой ассистент. Живу прямо в телефоне, сэр.")
        Regex("^(молодец|отлично|хорошо|круто|супер)$")
            .matches(s) -> Outcome("Стараюсь, сэр.")
        else -> null
    }

    // ------------------------------------------------ настройки провайдера ИИ

    /**
     * «какой у тебя провайдер», «какая модель», «смени провайдера»,
     * «открой настройки Джарвиса». Работает офлайн — ничего не качает.
     */
    private fun aiSettings(ctx: Context, s: String): Outcome? {
        // «открой настройки Джарвиса», «смени провайдера», «настройки приложения»
        val wantOpen = Regex(
            "настройк[а-яa-z0-9]*\\s*(?:джарвиса|джарвис|приложения|джарвиса ии)|" +
                "(?:смени|поменяй|выбери|измени|подключи|настрой)\\s+(?:нового\\s+)?(?:ии[-\\s]?)?провайдера|" +
                "провайдера\\s+(?:ии|для\\s+джарвиса)|ключ\\s+(?:джарвиса|ии)"
        ).containsMatchIn(s)
        if (wantOpen) {
            return Outcome(
                "Открываю настройки, сэр. Там можно выбрать провайдера ИИ, вписать ключ и модель.",
                Intent(ctx, SettingsActivity::class.java).withTask(ctx)
            )
        }

        // «какой у тебя провайдер», «какая у тебя модель», «кто отвечает на вопросы»
        // «модель» — только про ИИ: «какая модель телефона» остаётся устройством
        val wantInfo = Regex(
            "(?:какой|кто)\\s+(?:у\\s+тебя\\s+)?(?:сейчас\\s+)?(?:ии[-\\s]?)?провайдера?|" +
                "какая\\s+(?:у\\s+тебя\\s+)?(?:сейчас\\s+)?модель" +
                "(?:\\s+(?:ии|нейросет[а-яa-z0-9]*|джарвиса))?\\s*$|" +
                "кто\\s+отвечает\\s+на\\s+вопросы|" +
                "через\\s+(?:какой|какого)\\s+(?:ии|сервис|провайдер)"
        ).containsMatchIn(s)
        if (wantInfo) {
            val p = Prefs.provider(ctx)
            val model = Prefs.model(ctx, p)
            val url = Prefs.baseUrl(ctx, p)
            val key = if (p.keyOptional) "ключ не требуется"
            else if (Prefs.apiKey(ctx, p).isEmpty()) "ключа пока нет — впишите его в настройках"
            else "ключ указан"
            return Outcome("Сейчас на вопросы отвечает «${p.name}», модель $model, $key. Адрес: $url.")
        }
        return null
    }

    private fun serviceCmd(ctx: Context, s: String): Outcome? {
        noiseCmd(ctx, s)?.let { return it }
        dialogCmd(ctx, s)?.let { return it }
        autoReplyCmd(ctx, s)?.let { return it }
        autoSendCmd(ctx, s)?.let { return it }

        Regex("(?:спи|спать|помолчи|отдохни|пауза|замолчи)\\s+(\\d+)\\s*(секунд[а-яa-z0-9]*|минут[а-яa-z0-9]*|час[а-яa-z0-9]*)?")
            .find(s)?.let { m ->
                val n = m.groupValues[1].toIntOrNull() ?: return@let
                val minutes = when {
                    m.groupValues[2].startsWith("час") -> n * 60
                    m.groupValues[2].startsWith("секунд") -> 1
                    else -> n
                }
                val until = SimpleDateFormat("HH:mm", Locale.getDefault())
                    .format(Date(System.currentTimeMillis() + minutes * 60_000L))
                return Outcome(
                    "Хорошо, сэр. Не слушаю до $until.",
                    sleepMinutes = minutes.coerceIn(1, 480)
                )
            }
        if (Regex("отключи голосовую активацию|выключи прослушивание|перестань слушать|выключи джарвиса|отключись совсем")
                .containsMatchIn(s)
        ) {
            return Outcome(
                "Прослушивание выключено, сэр. Включить можно кнопкой микрофона в приложении.",
                stopWake = true, silent = true
            )
        }
        return null
    }

    // ------------------------------------------------------ шумоподавление

    /**
     * Чистый разбор команды про шумоподавление (без Android — тестируется на JVM):
     * true — «включи», false — «выключи», null — фраза не про шумоподавление
     * или это вопрос о состоянии, а не приказ.
     */
    fun noiseRequest(s: String): Boolean? {
        if (!Regex("шумоподавл|шумоподавитель|шумодав").containsMatchIn(s)) return null
        // «шумоподавление включено?», «какое шумоподавление» — вопрос, не приказ
        if (Regex("включен|выключен|статус|состояние|работает|какое|какая|как сейчас").containsMatchIn(s)) {
            return null
        }
        val on = Regex("включ|вруб|актив|поставь").containsMatchIn(s)
        val off = Regex("выключ|отключ|выруб|убер|сними").containsMatchIn(s)
        if (on == off) return null
        return on
    }

    /** Голосовое управление шумоподавлением микрофона. */
    private fun noiseCmd(ctx: Context, s: String): Outcome? {
        if (!Regex("шумоподавл|шумоподавитель|шумодав").containsMatchIn(s)) return null

        noiseRequest(s)?.let { want ->
            Prefs.setNoiseSuppress(ctx, want)
            AudioFx.sync(ctx)
            return Outcome(
                when {
                    want && AudioFx.activeNames().isNotEmpty() ->
                        "Шумоподавление микрофона включено, сэр. Работают: " +
                            AudioFx.activeNames().joinToString(", ") + "."
                    want ->
                        "Включил, сэр, но прошивка не отдаёт аппаратное шумоподавление — " +
                            "на этом телефоне его нет."
                    else -> "Шумоподавление микрофона выключено, сэр."
                }
            )
        }

        // вопрос о состоянии
        if (Regex("включен|выключен|статус|состояние|работает|какое|какая|как сейчас").containsMatchIn(s)) {
            return Outcome(
                if (Prefs.noiseSuppress(ctx)) "Шумоподавление сейчас включено, сэр."
                else "Шумоподавление сейчас выключено, сэр."
            )
        }

        // «что такое шумоподавление» — пусть отвечает ИИ
        if (Regex("что такое|расскажи про|объясни|почему").containsMatchIn(s)) return null

        return Outcome("Скажите «включи шумоподавление» или «выключи шумоподавление», сэр.")
    }

    // --------------------------------------------------------- непрерывный диалог

    /** «Включи/выключи непрерывный диалог», «непрерывный диалог включен?» */
    private fun dialogCmd(ctx: Context, s: String): Outcome? {
        if (!AssistantModes.isAboutDialog(s)) return null

        AssistantModes.dialogRequest(s)?.let { want ->
            Prefs.setFollowUp(ctx, want)
            return Outcome(
                if (want) {
                    "Непрерывный диалог включён, сэр. После ответа я продолжаю слушать — " +
                        "следующую фразу можно говорить без «Джарвис». " +
                        "Вернусь к ожиданию слова после паузы в разговоре."
                } else {
                    "Непрерывный диалог выключен, сэр. Каждая команда теперь начинается со слова «Джарвис»."
                }
            )
        }

        if (Regex("включен|выключен|статус|состояние|работает|как сейчас|активен").containsMatchIn(s)) {
            return Outcome(
                if (Prefs.followUp(ctx)) {
                    "Непрерывный диалог включён, сэр: после ответа скажите следующую фразу без «Джарвис»."
                } else {
                    "Непрерывный диалог выключен, сэр. Скажите «включи непрерывный диалог», чтобы говорить подряд."
                }
            )
        }
        // «что такое непрерывный диалог» — пусть отвечает ИИ
        if (Regex("что такое|зачем|объясни|почему|расскажи про").containsMatchIn(s)) return null

        return Outcome(
            "Управление: «включи непрерывный диалог» или «выключи непрерывный диалог». " +
                "В непрерывном диалоге после моего ответа можно сразу говорить следующее, без «Джарвис»."
        )
    }

    // ---------------------------------------------------------- автоответчик

    /** «Включи автоответ», «автоответчик работает?», «добавь правило автоответа …» */
    private fun autoReplyCmd(ctx: Context, s: String): Outcome? {
        if (!AssistantModes.isAboutAutoReply(s) && !AssistantModes.isRuleCommand(s)) return null
        when (AssistantModes.autoReplyCommand(s)) {
            AssistantModes.AutoReplyCommand.ON -> {
                Prefs.setAutoReply(ctx, true)
                return Outcome(autoReplyOnReply(ctx))
            }
            AssistantModes.AutoReplyCommand.OFF -> {
                Prefs.setAutoReply(ctx, false)
                return Outcome(
                    "Автоответчик выключен, сэр. Входящие сообщения я больше не трогаю — " +
                        "отвечайте сами."
                )
            }
            AssistantModes.AutoReplyCommand.STATUS -> {
                return Outcome(autoReplyStatusText(ctx))
            }
            AssistantModes.AutoReplyCommand.DIAG -> {
                return Outcome(AutoReplyService.health(ctx))
            }
            AssistantModes.AutoReplyCommand.RULES_ADD -> {
                val rule = AssistantModes.autoRuleText(s)
                if (rule.isNullOrBlank()) {
                    return Outcome(
                        "Какую фразу запомнить, сэр? Скажите, например: «добавь правило: " +
                            "если зовут гулять — отвечай, что я занят»."
                    )
                }
                Prefs.addAutoReplyRule(ctx, rule)
                return Outcome("Правило записано, сэр: «$rule».")
            }
            AssistantModes.AutoReplyCommand.RULES_SHOW -> {
                val rules = Prefs.autoReplyRules(ctx)
                return Outcome(
                    if (rules.isBlank()) "Правил для автоответа пока нет, сэр."
                    else "Правила автоответа, сэр: $rules"
                )
            }
            AssistantModes.AutoReplyCommand.RULES_CLEAR -> {
                Prefs.setAutoReplyRules(ctx, "")
                return Outcome("Все правила автоответа удалены, сэр.")
            }
            null -> return null
        }
    }

    private fun autoReplyOnReply(ctx: Context): String {
        val extra = buildString {
            if (!Llm.ready(ctx)) {
                append(" Но для автоответов нужен настроенный провайдер ИИ — откройте «настройки Джарвиса» и впишите ключ.")
            }
            if (!AutoReplyService.isGranted(ctx)) {
                append(" Дайте доступ к уведомлениям: «настройки Джарвиса» → «Автоответчик» → кнопка «Доступ к уведомлениям».")
            }
            if (!AutoReplyService.contactsGranted(ctx)) {
                append(" Дайте доступ к контактам («настройки Джарвиса» → кнопка «Контакты») — иначе я не отличу своих от чужих.")
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                append(" Разрешите Джарвису «Уведомления» в системных настройках — иначе не покажу, что ответил.")
            }
            if (!Prefs.autoReplyScreenOff(ctx)) {
                append(" Отвечаю даже при включённом экране.")
            }
        }
        return "Автоответчик включён, сэр. В мессенджерах я сам отвечаю на сообщения личных контактов" +
            (if (Prefs.autoReplyScreenOff(ctx)) " (когда экран выключен)" else "") +
            ", пока не скажете «выключи автоответ»." + extra
    }

    private fun autoReplyStatusText(ctx: Context): String {
        if (!Prefs.autoReply(ctx)) {
            return "Автоответчик сейчас выключен, сэр. Скажите «включи автоответ» — и я буду " +
                "отвечать за вас в WhatsApp и Telegram, когда экран выключен."
        }
        val problems = ArrayList<String>()
        if (!Llm.ready(ctx)) problems.add("нет ключа ИИ — впишите в «настройках Джарвиса»")
        if (!AutoReplyService.isGranted(ctx)) {
            problems.add("не выдан «доступ к уведомлениям» — кнопка в настройках Джарвиса")
        }
        val rules = Prefs.autoReplyRules(ctx)
        return buildString {
            append("Автоответчик включён, сэр.")
            if (Prefs.autoReplyScreenOff(ctx)) append(" Отвечаю, когда экран выключен.")
            else append(" Отвечаю и при включённом экране.")
            if (problems.isNotEmpty()) append(" Но: ").append(problems.joinToString("; ")).append(".")
            if (rules.isNotBlank()) append(" Правила: ").append(rules).append(".")
        }
    }

    /** «Включи автоотправку в вацап», «автоотправка работает?» — сервис спец. возможностей. */
    private fun autoSendCmd(ctx: Context, s: String): Outcome? {
        val about = Regex("автоотправк|сам(?:ая)? отправк|отправк[а-я]* (?:в|через|по) (?:вацап|whatsapp|ватсап|вотсап)|отправля(?:й|ть) само", RegexOption.IGNORE_CASE)
        if (!about.containsMatchIn(s)) return null
        val status = if (AutoSend.enabled(ctx)) "работает" else "выключена"
        if (Regex("работает|включен|выключен|статус|проверь|проверить|как там").containsMatchIn(s)) {
            return Outcome(
                if (AutoSend.enabled(ctx)) "Автоотправка в WhatsApp включена, сэр: «напиши маме в вацап: привет» уйдёт само."
                else "Автоотправка в WhatsApp выключена, сэр. Скажите «включи автоотправку» — и включите «Джарвис — автоотправку» в системном списке."
            )
        }
        if (Regex("включ|вруб|настрой|как включить|хочу").containsMatchIn(s) &&
            !Regex("выключ|отключ|не надо").containsMatchIn(s)
        ) {
            return if (AutoSend.enabled(ctx)) {
                Outcome("Автоотправка в WhatsApp уже включена, сэр.")
            } else {
                Outcome(
                    "Открываю список специальных возможностей. Включите там «Джарвис — автоотправка» — и сообщения по команде будут уходить сами.",
                    AutoSend.openSettings(ctx)
                )
            }
        }
        if (Regex("выключ|отключ").containsMatchIn(s)) {
            return if (!AutoSend.enabled(ctx)) {
                Outcome("Автоотправка и так выключена, сэр.")
            } else {
                Outcome("Чтобы выключить автоотправку, выключите «Джарвис — автоотправку» в списке специальных возможностей (открываю).",
                    AutoSend.openSettings(ctx))
            }
        }
        return Outcome("Автоотправка в WhatsApp сейчас $status, сэр. «Включи автоотправку» — открою нужные настройки.")
    }

    // ------------------------------------------------------ напоминания

    private fun reminder(ctx: Context, s: String): Outcome? {
        if (Regex("список напоминаний|какие напоминания|покажи напоминания").containsMatchIn(s)) {
            return Outcome(ReminderScheduler.list(ctx, ReminderScheduler.KIND_REMINDER))
        }
        if (Regex("отмени (все )?напоминания|удали (все )?напоминания|сними напоминания").containsMatchIn(s)) {
            val n = ReminderScheduler.cancelAll(ctx, ReminderScheduler.KIND_REMINDER)
            return Outcome(if (n > 0) "Отменил напоминаний: $n, сэр." else "Напоминаний нет, сэр.")
        }

        val spec = TimeParse.reminder(s) ?: return null
        val now = System.currentTimeMillis()
        val at = when {
            spec.delayMs != null -> now + spec.delayMs
            spec.clock != null -> TimeParse.atClock(spec.clock, now)
            else -> return null
        }
        val text = spec.text.ifBlank { "Напоминание" }
        return schedule(ctx, at, text, spec.human, ReminderScheduler.KIND_REMINDER)
    }

    private fun schedule(
        ctx: Context,
        at: Long,
        text: String,
        human: String,
        kind: String = ReminderScheduler.KIND_REMINDER
    ): Outcome {
        val ok = ReminderScheduler.schedule(ctx, at, text, kind)
        val timer = kind == ReminderScheduler.KIND_TIMER
        if (!ok) {
            return Outcome(if (timer) "Не смог поставить таймер, сэр." else "Не смог поставить напоминание, сэр.")
        }
        val reply = if (timer) "Ставлю таймер на $human, сэр."
        else "Записал, сэр: напомню $human — «$text»."
        if (Build.VERSION.SDK_INT >= 31 && !ReminderScheduler.exactAllowed(ctx)) {
            val i = Intent("android.settings.REQUEST_SCHEDULE_EXACT_ALARM")
                .setData(Uri.parse("package:${ctx.packageName}"))
                .withTask(ctx)
            return Outcome(
                "$reply Чтобы сработало точно, дайте разрешение «Точные будильники».",
                i
            )
        }
        return Outcome(reply)
    }

    /** «запусти секундомер», «останови», «сбрось», «сколько на секундомере». */
    private fun stopwatch(ctx: Context, s: String): Outcome? {
        val cmd = Stopwatch.parse(s) ?: return null
        val now = System.currentTimeMillis()
        val running = Prefs.swRunning(ctx)
        val started = Prefs.swStartedAt(ctx)
        val accrued = Prefs.swAccrued(ctx)
        val elapsed = Stopwatch.elapsed(running, started, accrued, now)
        return when (cmd) {
            Stopwatch.Cmd.START -> {
                if (running) {
                    Outcome("Секундомер уже идёт, сэр: ${Stopwatch.spoken(elapsed)}.")
                } else {
                    Prefs.setStopwatch(ctx, true, now, accrued)
                    Outcome(
                        if (accrued > 0) "Продолжаю секундомер, сэр. Уже ${Stopwatch.spoken(accrued)}."
                        else "Секундомер запущен, сэр."
                    )
                }
            }
            Stopwatch.Cmd.STOP -> {
                if (!running && accrued == 0L) {
                    Outcome("Секундомер не запущен, сэр.")
                } else {
                    Prefs.setStopwatch(ctx, false, 0L, elapsed)
                    Outcome("Секундомер на паузе, сэр: ${Stopwatch.spoken(elapsed)}.")
                }
            }
            Stopwatch.Cmd.RESET -> {
                Prefs.setStopwatch(ctx, false, 0L, 0L)
                Outcome("Секундомер сброшен, сэр.")
            }
            Stopwatch.Cmd.STATUS -> {
                val state = when {
                    running -> "идёт"
                    elapsed > 0 -> "на паузе"
                    else -> "не запущен"
                }
                Outcome("Секундомер $state, сэр: ${Stopwatch.spoken(elapsed)}.")
            }
        }
    }

    // ------------------------------------------------ будильник / таймер

    private fun alarmOrTimer(ctx: Context, s: String): Outcome? {
        if (Regex("покажи будильники|открой будильник|мои будильники").containsMatchIn(s)) {
            return Outcome("Открываю будильники.", Intent(AlarmClock.ACTION_SHOW_ALARMS).withTask(ctx))
        }
        if (Regex("покажи таймеры|мои таймеры|какие таймеры|список таймеров").containsMatchIn(s)) {
            return Outcome(ReminderScheduler.list(ctx, ReminderScheduler.KIND_TIMER))
        }
        if (Regex("отмени (все )?таймеры|удали (все )?таймеры|сними таймеры").containsMatchIn(s)) {
            val n = ReminderScheduler.cancelAll(ctx, ReminderScheduler.KIND_TIMER)
            return Outcome(if (n > 0) "Отменил таймеров: $n, сэр." else "Таймеров нет, сэр.")
        }

        // 1) длительность: «таймер на 5 минут», «через 10 минут», «засеки 30 секунд»
        TimeParse.duration(s)?.let { d ->
            val at = System.currentTimeMillis() + d.seconds * 1000L
            return schedule(ctx, at, "Таймер", d.human, ReminderScheduler.KIND_TIMER)
        }

        // 2) момент дня: «будильник на 7:30», «разбуди меня в 6 вечера»
        TimeParse.clock(s)?.let { c ->
            val i = Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, c.hour)
                .putExtra(AlarmClock.EXTRA_MINUTES, c.minute)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                .withTask(ctx)
            return Outcome("Будильник на ${c.human}, сэр.", i)
        }

        if (Regex("^будильник|^разбуди|поставь будильник").containsMatchIn(s)) {
            return Outcome("Не разобрал время. Скажите, например: «будильник на 7:30».")
        }
        if (Regex("таймер").containsMatchIn(s)) {
            return Outcome("Не разобрал длительность. Скажите, например: «таймер на 5 минут».")
        }
        return null
    }

    // --------------------------------------------------------- калькулятор

    private fun math(s: String): Outcome? {
        val looksLikeMath = Regex(
            "сколько будет|сколько получится|посчитай|посчитать|вычисли|калькулятор|" +
                "процент|корень|плюс|минус|умножь|умножить|помножь|раздели|разделить|подели|" +
                "отними|вычти|прибавь|в квадрате|в кубе|в степени|сумма|^\\(?\\d"
        ).containsMatchIn(s)
        if (!looksLikeMath) return null
        val r = MathEngine.calc(s)
        return when {
            r.ok -> Outcome("Будет ${MathEngine.format(r.value!!)}.")
            r.error != null -> Outcome(r.error)
            else -> null // не математика — отдаём дальше
        }
    }

    // ---------------------------------------------------------- конвертер

    /** Единицы измерения: «5 км в милях», «100 фаренгейта в цельсиях», «2 гб в мб». */
    private fun convert(s: String): Outcome? {
        Units.convert(s)?.let { return Outcome(it) }
        Units.temperatureOnly(s)?.let { return Outcome(it) }
        return null
    }

    // --------------------------------------------------- бытовые расчёты

    /** ИМТ, чаевые, скидка, площадь, факториал, римские числа, зодиак… */
    private fun life(s: String): Outcome? = LifeCalc.ask(s)?.let { Outcome(it) }

    // ------------------------------------------------------ курсы валют

    /** «курс доллара», «100 долларов в тенге» — курсы приходят из сети. */
    private fun rates(s: String): Outcome? {
        val q = Rates.parse(s) ?: return null
        return Outcome(
            reply = "Смотрю курс, сэр…",
            async = { _, done -> done(Rates.answer(q)) }
        )
    }

    // --------------------------------------------------------- календарь

    /** «сколько дней до 31 декабря», «какой день недели 1 января 2030»… */
    private fun dateFacts(s: String): Outcome? = DateFacts.ask(s)?.let { Outcome(it) }

    // ------------------------------------------------- списки и заметки

    /** Офлайн-списки покупок и заметки — хранятся на телефоне. */
    private fun lists(ctx: Context, s: String): Outcome? {
        val shop = Regex("списк[а-яa-z0-9]*\\s+покупок|покупк|что купить|в магазин").containsMatchIn(s)
        val notes = Regex("заметк").containsMatchIn(s)
        if (!shop && !notes) return null
        val key = if (notes) Lists.NOTES else Lists.SHOP

        Regex("(?:удали|убери|вычеркни)\\s+(.+?)\\s+из\\s+(?:списка|покупок|заметок)")
            .find(s)?.let { m ->
                val item = m.groupValues[1].trim()
                if (item.length >= 2) return Outcome(Lists.remove(ctx, key, item))
            }
        Regex("(?:удали|убери)\\s+заметку\\s+(.+)").find(s)?.let { m ->
            return Outcome(Lists.remove(ctx, Lists.NOTES, m.groupValues[1].trim()))
        }
        if (Regex("очисти|очистить|удали все|удалить все|снеси|обнули").containsMatchIn(s)) {
            return Outcome(Lists.clear(ctx, key))
        }
        if (Regex("добавь|добавить|запиши|записать|внеси|напомнить купить|нужно купить").containsMatchIn(s)) {
            val body = Regex("(?:добавь|добавить|запиши|записать|внеси)\\s+" +
                "(?:в\\s+список\\s+покупок\\s+|в\\s+список\\s+|в\\s+заметки\\s+|заметку\\s+)?(.+)")
                .find(s)?.groupValues?.get(1)?.trim().orEmpty()
            val clean = body.removeSuffix("в список покупок").removeSuffix("в список").trim()
            if (clean.length >= 2) return Outcome(Lists.add(ctx, key, clean))
        }
        if (Regex("что в списке|список покупок|мои заметки|покажи заметки|покажи список|что купить|" +
                "список заметок|^заметки$|^покупки$").containsMatchIn(s)
        ) {
            return Outcome(Lists.show(ctx, key))
        }
        return null
    }

    // ------------------------------------------------------------ погода

    /**
     * Погода: текущая и на дни вперёд — «погода завтра», «погода на неделю»,
     * «погода в субботу», «будет ли дождь завтра».
     *
     * Раньше «на завтра» ловилось шаблоном «на <город>» и уходило в сервис как
     * город «завтра», поэтому всегда отвечало текущая погода. Теперь период
     * разбирает [Forecast], а город — только то, что не является словом времени.
     */
    private fun weather(ctx: Context, s: String): Outcome? {
        if (!Regex("погод[а-яa-z0-9]*|прогноз[а-яa-z0-9]*|какая температура|" +
                "температур[а-яa-z0-9]* на улице|что за окном|" +
                "будет ли (?:дождь|снег|солнце)|дождь (?:завтра|сегодня|послезавтра)|" +
                "снег (?:завтра|сегодня|послезавтра)").containsMatchIn(s)
        ) return null
        val city = Forecast.cityOf(s)
        val range = Forecast.rangeOf(s)
        val weekday = Forecast.weekdayOf(s)
        val reply = when (range) {
            Forecast.Range.NOW -> "Смотрю погоду, сэр…"
            Forecast.Range.TODAY -> "Смотрю погоду на сегодня, сэр…"
            Forecast.Range.TOMORROW -> "Смотрю прогноз на завтра, сэр…"
            Forecast.Range.DAY_AFTER -> "Смотрю прогноз на послезавтра, сэр…"
            Forecast.Range.THREE -> "Смотрю прогноз на три дня, сэр…"
            Forecast.Range.WEEK -> "Собираю прогноз на неделю, сэр…"
            Forecast.Range.WEEKDAY -> "Смотрю прогноз на этот день, сэр…"
        }
        return Outcome(
            reply = reply,
            async = { c, done -> done(Weather.answer(c, city, range, weekday)) }
        )
    }

    // -------------------------------------------------------- время / дата

    private fun timeDate(s: String): Outcome? {
        // время в другом часовом поясе
        Regex("время в ([\\p{L}\\s-]{3,30})|который час в ([\\p{L}\\s-]{3,30})").find(s)?.let { m ->
            val place = (m.groupValues[1] + m.groupValues[2]).trim()
            val zone = Timezones.find(place)
            return if (zone != null) {
                val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
                fmt.timeZone = java.util.TimeZone.getTimeZone(zone)
                Outcome("В городе ${place.replaceFirstChar { it.uppercase(Locale.getDefault()) }} сейчас ${fmt.format(Date())}.")
            } else {
                Outcome("Не знаю часовой пояс «$place», сэр.")
            }
        }
        if (Regex("настройк").containsMatchIn(s)) {
            // «настройки времени» — системная панель, не часы
        } else if (Regex(
                "который(?: сейчас)? час|" +
                    "сколько(?: сейчас)? времени|" +
                    "скажи(?: мне)? (?:текущее |точное )?время|" +
                    "время на (?:этом )?телефон|" +
                    "(?:текущее|точное) время|" +
                    "^время$|" +
                    "какое сейчас время|" +
                    "что на часах"
            ).containsMatchIn(s)
        ) {
            val t = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            val d = SimpleDateFormat("d MMMM", Locale("ru")).format(Date())
            return Outcome("На телефоне сейчас $t, $d, сэр.")
        }
        if (Regex("какое (сегодня )?(число|дата)|какая (сегодня )?дата|какой (сегодня )?день|^дата$").containsMatchIn(s)) {
            val d = SimpleDateFormat("EEEE, d MMMM yyyy", Locale("ru")).format(Date())
            return Outcome("Сегодня ${d.replaceFirstChar { it.uppercase(Locale.getDefault()) }}.")
        }
        if (Regex("какой день недели|день недели").containsMatchIn(s)) {
            val d = SimpleDateFormat("EEEE", Locale("ru")).format(Date())
            return Outcome("Сегодня ${d.replaceFirstChar { it.uppercase(Locale.getDefault()) }}.")
        }
        if (Regex("сколько дней до нового года|до нового года").containsMatchIn(s)) {
            val now = Calendar.getInstance()
            val ny = Calendar.getInstance().apply {
                set(now.get(Calendar.YEAR) + 1, Calendar.JANUARY, 1, 0, 0, 0)
            }
            val days = ((ny.timeInMillis - now.timeInMillis) / 86_400_000L)
            return Outcome("До Нового года $days дн., сэр.")
        }
        return null
    }

    // ------------------------------------------------------- состояние телефона

    private fun deviceInfo(ctx: Context, s: String): Outcome? {
        if (Regex("заряд|батаре|аккум|питание").containsMatchIn(s)) {
            val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val pct = try {
                bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            } catch (e: Exception) { -1 }
            val fi = try {
                ctx.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            } catch (e: Exception) { null }
            val status = fi?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            val temp = (fi?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
            val tempTxt = if (temp > 1f) ", температура ${MathEngine.format(temp.toDouble())}°" else ""
            return Outcome(
                when {
                    pct < 0 -> "Не смог прочитать заряд, сэр."
                    charging -> "Заряд — $pct%$tempTxt, на зарядке."
                    else -> "Заряд — $pct%$tempTxt."
                }
            )
        }
        if (Regex("сколько (свободной )?памяти|свободное место|место на (телефоне|диске)|хранилище").containsMatchIn(s)) {
            return try {
                val st = StatFs(Environment.getDataDirectory().path)
                val free = st.availableBytes / (1024L * 1024 * 1024)
                val total = st.totalBytes / (1024L * 1024 * 1024)
                Outcome("Свободно $free ГБ из $total ГБ, сэр.")
            } catch (e: Exception) {
                Outcome("Не смог прочитать хранилище: ${e.message?.take(80)}")
            }
        }
        if (Regex("модель (телефона|устройства)|какой у меня телефон|версия андроид|информация о (телефоне|устройстве)|о системе")
                .containsMatchIn(s)
        ) {
            return Outcome(
                "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})."
            )
        }
        return null
    }

    // ------------------------------------------------------------ фонарик

    private fun torch(ctx: Context, s: String): Outcome? {
        if (!Regex("фонарик|фонарь|вспышк").containsMatchIn(s)) return null

        // «фонарик на 10 секунд» — включаем и сами гасим
        Regex("на\\s+(\\d+)\\s*(секунд[а-яa-z0-9]*|минут[а-яa-z0-9]*|час[а-яa-z0-9]*)?").find(s)?.let { m ->
            val n = m.groupValues[1].toIntOrNull() ?: return@let
            val minutes = when {
                m.groupValues[2].startsWith("минут") -> n
                m.groupValues[2].startsWith("час") -> n * 60
                else -> 0
            }
            val ms = if (minutes > 0) minutes * 60_000L else n * 1000L
            if (ms in 1000..3_600_000L) return torchFor(ctx, ms)
        }

        // «мигни фонариком», «сигнал фонариком»
        if (Regex("мигни|мигать|моргн|сигнал|sos|моргни").containsMatchIn(s)) {
            return try {
                setTorch(ctx, true); torchOn = true
                Thread {
                    repeat(3) {
                        try {
                            setTorch(ctx, false); Thread.sleep(250)
                            setTorch(ctx, true); Thread.sleep(250)
                        } catch (e: Exception) { return@repeat }
                    }
                    try { setTorch(ctx, false); torchOn = false } catch (e: Exception) { }
                }.start()
                Outcome("Мигаю фонариком, сэр.")
            } catch (e: Exception) {
                Outcome("Не смог управлять фонариком: ${e.message?.take(120)}")
            }
        }

        val on = when {
            Regex("включи|зажги|давай|свети").containsMatchIn(s) -> true
            Regex("выключи|погаси|убери|потуши").containsMatchIn(s) -> false
            else -> !torchOn
        }
        return try {
            setTorch(ctx, on)
            torchOn = on
            Outcome(if (on) "Фонарик включён." else "Фонарик выключен.")
        } catch (e: Exception) {
            Outcome("Не смог управлять фонариком: ${e.message?.take(120)}")
        }
    }

    /** Включает фонарик и гасит его через [ms] миллисекунд. */
    private fun torchFor(ctx: Context, ms: Long): Outcome = try {
        setTorch(ctx, true)
        torchOn = true
        Thread {
            try { Thread.sleep(ms) } catch (e: Exception) { }
            try { setTorch(ctx, false); torchOn = false } catch (e: Exception) { }
        }.start()
        val human = if (ms % 60_000L == 0L) "${ms / 60_000L} мин." else "${ms / 1000L} сек."
        Outcome("Фонарик включён на $human, сэр.")
    } catch (e: Exception) {
        Outcome("Не смог включить фонарик: ${e.message?.take(120)}")
    }

    // ------------------------------------------------------------ громкость

    private fun volume(ctx: Context, s: String): Outcome? {
        // не трогаем аудиосистему, пока фраза не похожа на команду о звуке
        if (!Regex("громкост|громче|тише|звук|вибро|на всю|мьют|без звука").containsMatchIn(s)) return null
        val am = audio(ctx)
        val max = try { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) } catch (e: Exception) { 15 }
        val cur = try { am.getStreamVolume(AudioManager.STREAM_MUSIC) } catch (e: Exception) { 0 }

        Regex("громкость (?:на )?(\\d{1,3})\\s*(?:процентов|процента|процент|%)?").find(s)?.let { m ->
            val p = m.groupValues[1].toIntOrNull() ?: return@let
            if (p in 0..100) {
                val v = (max * p / 100f).roundToInt().coerceIn(0, max)
                try {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, v, AudioManager.FLAG_SHOW_UI)
                    return Outcome("Громкость $p процентов, сэр.")
                } catch (e: Exception) {
                    return Outcome("Не смог изменить громкость: ${e.message?.take(80)}")
                }
            }
        }
        if (Regex("максимальн[а-яa-z0-9]* громкость|громкость на (полную|максимум)|на всю").containsMatchIn(s)) {
            try {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, max, AudioManager.FLAG_SHOW_UI)
                return Outcome("Громкость на максимум, сэр.")
            } catch (e: Exception) { /* ниже */ }
        }
        if (Regex("сколько сейчас громкость|какая громкость").containsMatchIn(s)) {
            val p = if (max > 0) cur * 100 / max else 0
            return Outcome("Громкость $p процентов.")
        }
        if (Regex("громче|сделай громк|добавь звук|прибавь звук").containsMatchIn(s)) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            return Outcome("Делаю громче, сэр.")
        }
        if (Regex("тише|сделай тих|убавь звук").containsMatchIn(s)) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            return Outcome("Делаю тише.")
        }
        if (Regex("(выключи|убери|отключи) звук|без звука|режим без звука|мьют").containsMatchIn(s)) {
            try { am.ringerMode = AudioManager.RINGER_MODE_SILENT } catch (e: Exception) { }
            return Outcome("Звук выключен.")
        }
        if (Regex("включи звук|верни звук|включи звонок").containsMatchIn(s)) {
            try { am.ringerMode = AudioManager.RINGER_MODE_NORMAL } catch (e: Exception) { }
            return Outcome("Звук включён.")
        }
        if (Regex("вибро|вибрац").containsMatchIn(s)) {
            return try {
                am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                Outcome("Включил вибрацию.")
            } catch (e: Exception) {
                Outcome("Не смог переключить режим: откройте настройки звука.", Intent(Settings.ACTION_SOUND_SETTINGS).withTask(ctx))
            }
        }
        return null
    }

    // ------------------------------------------------------------- плеер

    private fun player(ctx: Context, s: String): Outcome? {
        // то же самое: сначала убеждаемся, что речь о плеере
        if (!Regex("пауз|стоп музыка|останови музык|следующ|предыдущ|продолжи музык|возобнови|играй дальше|" +
                "включи плеер|сними с паузы|плей|что .*играет|какая песня|музыка играет")
                .containsMatchIn(s)
        ) return null
        val am = audio(ctx)
        return when {
            Regex("^(пауза|стоп музыка|останови музыку|поставь на паузу|останови плеер|выключи музыку|музыку на паузу)$")
                .containsMatchIn(s) || Regex("поставь (музыку|трек|плеер) на паузу").containsMatchIn(s) -> {
                mediaKey(am, KeyEvent.KEYCODE_MEDIA_PAUSE)
                Outcome("Ставлю на паузу.")
            }
            Regex("следующ(ий|ая) (трек|песн)|переключи на следующий|дальше трек|перемотай вперёд|включи следующ").containsMatchIn(s) -> {
                mediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT)
                Outcome("Переключаю на следующий трек.")
            }
            Regex("предыдущ(ий|ая) (трек|песн)|переключи на предыдущ|верни предыдущ|назад трек").containsMatchIn(s) -> {
                mediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                Outcome("Возвращаю предыдущий трек.")
            }
            Regex("продолжи музыку|возобнови музыку|играй дальше|включи плеер|сними с паузы|^плей$").containsMatchIn(s) -> {
                mediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY)
                Outcome("Продолжаю воспроизведение.")
            }
            Regex("что (сейчас )?играет|какая песня играет|музыка играет").containsMatchIn(s) -> {
                val on = try { am.isMusicActive } catch (e: Exception) { false }
                Outcome(if (on) "Сейчас что-то играет, сэр." else "Плеер сейчас молчит, сэр.")
            }
            else -> null
        }
    }

    // -------------------------------------------------------- музыка / поиск

    private fun music(ctx: Context, s: String): Outcome? {
        Regex("^(?:включи|запусти|послушать|давай|поставь|скачай)\\s+(музыку|песню|трек|радио)(?:\\s+(.+))?$")
            .find(s)?.let { m ->
                val q = m.groupValues[2]?.trim().orEmpty()
                val i = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
                    .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                    .putExtra("query", q)
                    .withTask(ctx)
                return Outcome(
                    if (q.isEmpty()) "Включаю музыку." else "Ищу «$q» в вашем плеере.",
                    i
                )
            }
        return null
    }

    /**
     * «Включи песню X на ютубе», «включи X в спотифае», «включи ютуб»…
     * YouTube: сразу запускаем первое найденное видео (поиск по названию).
     * Spotify: открываем поиск в приложении (автозапуск трека требует API-ключа).
     */
    private fun mediaApp(ctx: Context, s: String): Outcome? {
        val yt = ChatMedia.youtubeQuery(s)
        if (yt != null) {
            if (yt.isEmpty()) return openMediaApp(ctx, "youtube")
            return Outcome(
                "Секунду, ищу на YouTube: $yt.",
                endDialog = true,
                async = { c, cb ->
                    var url: String? = null
                    try {
                        url = youtubeFirstResult(yt)
                    } catch (e: Throwable) { url = null }
                    launchView(
                        c,
                        url ?: "https://www.youtube.com/results?search_query=" + q(yt)
                    )
                    cb("Включаю «$yt» на YouTube.")
                }
            )
        }
        val sp = ChatMedia.spotifyQuery(s)
        if (sp != null) {
            if (sp.isEmpty()) return openMediaApp(ctx, "spotify")
            val enc = q(sp)
            val inApp = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:${Uri.encode(sp)}"))
                .withTask(ctx)
            return if (resolves(ctx, inApp)) {
                Outcome("Открываю в Spotify поиск: «$sp».", inApp)
            } else {
                Outcome(
                    "Spotify не установлен — открываю веб-версию.",
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://open.spotify.com/search/$enc"))
                        .withTask(ctx)
                )
            }
        }
        return null
    }

    /** Открыть само приложение («включи ютуб» / «включи спотифай» без названия). */
    private fun openMediaApp(ctx: Context, which: String): Outcome {
        val pkg = when (which) {
            "youtube" -> "com.google.android.youtube"
            else -> "com.spotify.music"
        }
        val launch = try {
            ctx.packageManager.getLaunchIntentForPackage(pkg)
        } catch (e: Exception) {
            null
        }
        val name = if (which == "youtube") "YouTube" else "Spotify"
        return if (launch != null) {
            Outcome("Открываю $name.", launch.withTask(ctx))
        } else {
            Outcome(
                "$name не установлен. " +
                    if (which == "youtube") "Открываю YouTube в браузере."
                    else "Открываю Spotify в браузере.",
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(if (which == "youtube") "https://www.youtube.com" else "https://open.spotify.com")
                ).withTask(ctx)
            )
        }
    }

    /** Достаёт ссылку на первое найденное видео (без ключей API). */
    private fun youtubeFirstResult(queryText: String): String? {
        val url = java.net.URL("https://www.youtube.com/results?search_query=" + q(queryText))
        val conn = url.openConnection() as java.net.HttpURLConnection
        try {
            conn.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"
            )
            conn.connectTimeout = 6000
            conn.readTimeout = 6000
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val m = Regex("\"videoId\":\"([A-Za-z0-9_-]{11})\"").find(body) ?: return null
            return "https://www.youtube.com/watch?v=${m.groupValues[1]}"
        } finally {
            try { conn.disconnect() } catch (e: Exception) { }
        }
    }

    private fun resolves(ctx: Context, i: Intent): Boolean = try {
        i.resolveActivity(ctx.packageManager) != null
    } catch (e: Exception) {
        false
    }

    /** Открыть ссылку из фонового потока (всегда в новой задаче). */
    private fun launchView(c: Context, url: String) {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            c.applicationContext.startActivity(i)
        } catch (e: Exception) {
            // если нет ни приложения, ни браузера — молча
        }
    }

    // ------------------------------------------------- сеть и системные настройки

    /**
     * Отдельный добровольный режим, а не обычное «включи Wi‑Fi»: перед первым
     * включением пользователь принимает предупреждение и разрешения Android.
     */
    private fun openWifi(ctx: Context, s: String): Outcome? {
        fun settings(reply: String) = Outcome(
            reply,
            Intent(ctx, SettingsActivity::class.java)
                .putExtra(SettingsActivity.EXTRA_OPEN_WIFI_SETUP, true)
                .withTask(ctx)
        )
        return when (OpenWifiLogic.command(s)) {
            OpenWifiLogic.Command.ENABLE -> {
                if (Prefs.openWifiOn(ctx)) {
                    OpenWifiService.scanNow(ctx)
                    Outcome("Автоподключение уже включено. Проверяю открытые сети, сэр.")
                } else {
                    settings("Открыл настройку бесплатного Wi‑Fi. Прочитайте предупреждение и подтвердите включение, сэр.")
                }
            }
            OpenWifiLogic.Command.DISABLE -> {
                OpenWifiService.disable(ctx)
                Outcome("Автоподключение к сетям без пароля выключено, сэр.")
            }
            OpenWifiLogic.Command.SCAN -> {
                if (!Prefs.openWifiOn(ctx)) {
                    settings("Сначала подтвердите безопасное использование открытых сетей в настройках, сэр.")
                } else {
                    OpenWifiService.scanNow(ctx)
                    Outcome("Проверяю бесплатные точки Wi‑Fi рядом, сэр.")
                }
            }
            OpenWifiLogic.Command.STATUS -> Outcome(OpenWifiService.status(ctx))
            null -> null
        }
    }

    private fun systemPanel(ctx: Context, s: String): Outcome? {
        fun panel(reply: String, intent: Intent) = Outcome(reply, intent.withTask(ctx))

        if (Regex("вай ?фай|wifi|wi-fi|вайфай").containsMatchIn(s)) {
            return if (Build.VERSION.SDK_INT >= 29)
                panel("Wi-Fi переключается вручную на новых Android — открыл панель сетей, сэр.",
                    Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
            else panel("Открываю настройки Wi-Fi.", Intent(Settings.ACTION_WIFI_SETTINGS))
        }
        if (Regex("блютус|bluetooth|синий зуб|блютуз").containsMatchIn(s)) {
            return panel("Открываю настройки Bluetooth.", Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }
        if (Regex("авиарежим|режим полета|режим полёта|самолет|самолёт").containsMatchIn(s)) {
            return panel("Открываю настройки сетей.", Intent(Settings.ACTION_WIRELESS_SETTINGS))
        }
        if (Regex("точка доступа|режим модема|раздать интернет").containsMatchIn(s)) {
            return panel("Открываю настройки точки доступа.", Intent(Settings.ACTION_WIRELESS_SETTINGS))
        }
        if (Regex("мобильн[а-яa-z0-9]* (интернет|данные|сеть)|передача данных|мобильная сеть").containsMatchIn(s)) {
            return panel("Открываю настройки мобильной сети.", Intent(Settings.ACTION_DATA_ROAMING_SETTINGS))
        }
        if (Regex("nfc|нфс|энфс").containsMatchIn(s)) {
            return panel("Открываю настройки NFC.", Intent(Settings.ACTION_NFC_SETTINGS))
        }
        if (Regex("яркост").containsMatchIn(s) || Regex("тёмная тема|темная тема|ночной режим").containsMatchIn(s)) {
            return panel("Открываю настройки экрана.", Intent(Settings.ACTION_DISPLAY_SETTINGS))
        }
        if (Regex("настройки звука|звуковые настройки|мелодия звонка|рингтон").containsMatchIn(s)) {
            return panel("Открываю настройки звука.", Intent(Settings.ACTION_SOUND_SETTINGS))
        }
        if (Regex("не беспокоить|режим сна|тихий режим|днд").containsMatchIn(s)) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            return try {
                if (nm.isNotificationPolicyAccessGranted) {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                    Outcome("Режим «Не беспокоить» включён, сэр.")
                } else panel("Нужно разрешение на режим «Не беспокоить» — откройте настройки.",
                    Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            } catch (e: Exception) {
                panel("Открываю настройки уведомлений.", Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            }
        }
        if (Regex("энергосбережени|режим энергосбережения|экономия (заряда|батареи)").containsMatchIn(s)) {
            return panel("Открываю настройки энергосбережения.", Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
        }
        if (Regex("настройки (приложений|программ)|установленные приложения").containsMatchIn(s)) {
            return panel("Открываю список приложений.", Intent(Settings.ACTION_APPLICATION_SETTINGS))
        }
        if (Regex("настройки (памяти|хранилища)").containsMatchIn(s)) {
            return panel("Открываю настройки хранилища.", Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))
        }
        if (Regex("настройки (даты|времени|языка)").containsMatchIn(s)) {
            val i = if (Regex("языка").containsMatchIn(s)) Settings.ACTION_LOCALE_SETTINGS else Settings.ACTION_DATE_SETTINGS
            return panel("Открываю настройки.", Intent(i))
        }
        if (Regex("настройки (безопасности|парол)").containsMatchIn(s)) {
            return panel("Открываю настройки безопасности.", Intent(Settings.ACTION_SECURITY_SETTINGS))
        }
        if (Regex("^настройки$|открой настройки|системные настройки").containsMatchIn(s)) {
            return panel("Открываю настройки.", Intent(Settings.ACTION_SETTINGS))
        }
        return null
    }

    // --------------------------------------------------------- интернет

    private fun web(ctx: Context, s: String): Outcome? {
        fun q(text: String) = URLEncoder.encode(text, "UTF-8")

        // «переведи на английский hello», «переведи hello»
        Regex("переведи\\s+(.+?)(?:\\s+на\\s+(английск[а-яa-z0-9]*|русск[а-яa-z0-9]*|казахск[а-яa-z0-9]*|немецк[а-яa-z0-9]*|французск[а-яa-z0-9]*|испанск[а-яa-z0-9]*|турецк[а-яa-z0-9]*|китайск[а-яa-z0-9]*|украинск[а-яa-z0-9]*))?$|переведи\\s+(.+?)\\s+как\\s+будет")
            .find(s)?.let { m ->
                val text = (m.groupValues[1] + m.groupValues[3]).trim()
                if (text.isNotEmpty()) {
                    val tl = when {
                        m.groupValues[2].startsWith("английск") -> "en"
                        m.groupValues[2].startsWith("казахск") -> "kk"
                        m.groupValues[2].startsWith("немецк") -> "de"
                        m.groupValues[2].startsWith("французск") -> "fr"
                        m.groupValues[2].startsWith("испанск") -> "es"
                        m.groupValues[2].startsWith("турецк") -> "tr"
                        m.groupValues[2].startsWith("китайск") -> "zh-CN"
                        m.groupValues[2].startsWith("украинск") -> "uk"
                        else -> "ru"
                    }
                    return Outcome(
                        "Перевод: $text",
                        Intent(Intent.ACTION_VIEW, Uri.parse(
                            "https://translate.google.com/?sl=auto&tl=$tl&text=${q(text)}&op=translate"
                        )).withTask(ctx)
                    )
                }
            }
        Regex("(?:картинки|фото|изображения)\\s+(.+)").find(s)?.let { m ->
            val text = m.groupValues[1].trim()
            return Outcome("Ищу картинки: $text.", Intent(Intent.ACTION_VIEW,
                Uri.parse("https://www.google.com/search?tbm=isch&q=${q(text)}")).withTask(ctx))
        }
        Regex("новости(?:\\s+(.+))?").find(s)?.let { m ->
            val text = m.groupValues[1].trim()
            val url = if (text.isEmpty()) "https://news.google.com"
            else "https://news.google.com/search?q=${q(text)}"
            return Outcome(if (text.isEmpty()) "Открываю новости." else "Новости: $text.",
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).withTask(ctx))
        }
        Regex("(?:википедия|вики)\\s+(.+)").find(s)?.let { m ->
            val text = m.groupValues[1].trim()
            return Outcome("Ищу в Википедии: $text.", Intent(Intent.ACTION_VIEW,
                Uri.parse("https://ru.wikipedia.org/w/index.php?search=${q(text)}")).withTask(ctx))
        }
        Regex("(?:включи|запусти|поставь|посмотрим?|найди|поищи|ищи)\\s+(?:мне\\s+)?(?:музыку|песню|клип|видео|ролик)?\\s*(.*?)\\s*(?:на ютубе|в ютубе|ютуб|youtube)")
            .find(s)?.let { m ->
                val query = m.groupValues[1].trim()
                val url = if (query.isEmpty()) "https://www.youtube.com"
                else "https://www.youtube.com/results?search_query=" + q(query)
                return Outcome(
                    if (query.isEmpty()) "Открываю YouTube." else "Ищу на YouTube: $query.",
                    Intent(Intent.ACTION_VIEW, Uri.parse(url)).withTask(ctx)
                )
            }
        // «открой сайт example.com», «зайди на сайт …»
        Regex("(?:открой|зайди на|открыть)\\s+(?:сайт|страницу|страничку|ссылку)\\s+(\\S+)").find(s)?.let { m ->
            val host = m.groupValues[1].trim().trim('.', ',')
            val url = if (host.startsWith("http")) host else "https://$host"
            return Outcome("Открываю сайт $host.",
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).withTask(ctx))
        }
        // магазин приложений разбирается отдельно — не превращаем его в поиск
        if (!Regex("плей ?маркет|магазин|приложение|игру").containsMatchIn(s)) {
            Regex("^(?:найди|поищи|загугли|погугли|поиск|глянь|ищи)\\s+(?:в интернете\\s+)?(.+)$")
                .find(s)?.let { m ->
                    val query = m.groupValues[1].trim()
                    return Outcome(
                        "Ищу в интернете: $query.",
                        Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://www.google.com/search?q=" + q(query))).withTask(ctx)
                    )
                }
        }
        return null
    }

    // --------------------------------------------------------------- камера

    private fun camera(ctx: Context, s: String): Outcome? {
        if (Regex("сними видео|запиши видео|видеокамер").containsMatchIn(s)) {
            return Outcome("Включаю камеру.", Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA).withTask(ctx))
        }
        if (Regex("сделай фото|сфотографируй|фотографируй|сними фото").containsMatchIn(s)) {
            return Outcome("Включаю камеру.", Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).withTask(ctx))
        }
        return null
    }

    // ------------------------------------------------------- запуск приложений

    private fun openCmd(ctx: Context, s: String): Outcome? {
        Regex("^(?:открой|запусти|включи|входи в|зайди в)\\s+(.+)$").find(s)?.let { m ->
            val target = m.groupValues[1].trim()
            if (target.length >= 2) return openApp(ctx, target)
        }
        return null
    }

    private val appAliases: Map<String, Pair<String, String>> = mapOf(
        "ютуб" to Pair("youtube", "https://www.youtube.com"),
        "ютюб" to Pair("youtube", "https://www.youtube.com"),
        "youtube" to Pair("youtube", "https://www.youtube.com"),
        "телеграм" to Pair("telegram", "https://web.telegram.org"),
        "телеграмм" to Pair("telegram", "https://web.telegram.org"),
        "telegram" to Pair("telegram", "https://web.telegram.org"),
        "вконтакте" to Pair("vk", "https://vk.com"),
        "вк" to Pair("vk", "https://vk.com"),
        "инстаграм" to Pair("instagram", "https://www.instagram.com"),
        "инстаграмм" to Pair("instagram", "https://www.instagram.com"),
        "вотсап" to Pair("whatsapp", "https://web.whatsapp.com"),
        "ватсап" to Pair("whatsapp", "https://web.whatsapp.com"),
        "вотсапп" to Pair("whatsapp", "https://web.whatsapp.com"),
        "whatsapp" to Pair("whatsapp", "https://web.whatsapp.com"),
        "тикток" to Pair("tiktok", "https://www.tiktok.com"),
        "тик ток" to Pair("tiktok", "https://www.tiktok.com"),
        "твиттер" to Pair("twitter", "https://twitter.com"),
        "твитер" to Pair("twitter", "https://twitter.com"),
        "фейсбук" to Pair("facebook", "https://www.facebook.com"),
        "одноклассники" to Pair("ok.ru", "https://ok.ru"),
        "нетфликс" to Pair("netflix", "https://www.netflix.com"),
        "spotify" to Pair("spotify", "https://open.spotify.com"),
        "спотифай" to Pair("spotify", "https://open.spotify.com"),
        "карты" to Pair("maps", "https://maps.google.com"),
        "гугл карты" to Pair("maps", "https://maps.google.com"),
        "2гис" to Pair("2gis", "https://2gis.ru"),
        "калькулятор" to Pair("calc", "https://calculator.apps.url"),
        "камера" to Pair("camera", "https://camera.apps.url"),
        "почта" to Pair("gmail", "https://mail.google.com"),
        "gmail" to Pair("gmail", "https://mail.google.com"),
        "гугл" to Pair("google", "https://www.google.com"),
        "хром" to Pair("chrome", "https://www.google.com"),
        "chrome" to Pair("chrome", "https://www.google.com"),
        "браузер" to Pair("chrome", "https://www.google.com"),
        "галерея" to Pair("gallery", "https://photos.google.com"),
        "фото" to Pair("gallery", "https://photos.google.com"),
        "часы" to Pair("clock", "https://clock.apps.url"),
        "будильник" to Pair("clock", "https://clock.apps.url"),
        "диктофон" to Pair("recorder", "https://recorder.apps.url"),
        "заметки" to Pair("notes", "https://keep.google.com"),
        "keep" to Pair("keep", "https://keep.google.com"),
        "календарь" to Pair("calendar", "https://calendar.google.com"),
        "диск" to Pair("drive", "https://drive.google.com"),
        "контакты" to Pair("contacts", "https://contacts.google.com"),
        "телефон" to Pair("phone", "https://phone.apps.url"),
        "сообщения" to Pair("messages", "https://messages.apps.url"),
        "настройки" to Pair("settings", "https://settings.apps.url"),
        "плей маркет" to Pair("play", "https://play.google.com"),
        "гугл плей" to Pair("play", "https://play.google.com"),
        "переводчик" to Pair("translate", "https://translate.google.com"),
        "яндекс" to Pair("yandex", "https://yandex.ru"),
        "kaspi" to Pair("kaspi", "https://kaspi.kz"),
        "каспи" to Pair("kaspi", "https://kaspi.kz")
    )

    private fun openApp(ctx: Context, target: String): Outcome {
        val t = target.trim().trim('.', '!', '?', ',')
        if (Regex("настройки").containsMatchIn(t)) {
            return Outcome("Открываю настройки.", Intent(Settings.ACTION_SETTINGS).withTask(ctx))
        }
        if (Regex("плей маркет|гугл плей|play market").containsMatchIn(t)) {
            return Outcome(
                "Открываю Play Market.",
                Intent(Intent.ACTION_VIEW, Uri.parse("market://search")).withTask(ctx)
            )
        }
        val key = appAliases.keys.firstOrNull { t == it || t.startsWith("$it ") || t.startsWith(it) }
        val expected = key?.let { appAliases[it]!!.first }
        val pm = ctx.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = try {
            pm.queryIntentActivities(main, 0)
        } catch (e: Exception) {
            emptyList()
        }

        if (expected != null) {
            for (ri in apps) {
                val label = try {
                    ri.loadLabel(pm).toString().lowercase(Locale.getDefault())
                } catch (e: Exception) { "" }
                val pkg = ri.activityInfo.packageName.lowercase(Locale.getDefault())
                if (label.contains(expected) || pkg.contains(expected)) {
                    return Outcome(
                        "Открываю ${ri.loadLabel(pm)}.",
                        pm.getLaunchIntentForPackage(ri.activityInfo.packageName)?.withTask(ctx)
                    )
                }
            }
            val url = key?.let { appAliases[it]!!.second }
            if (url != null && url.startsWith("http")) {
                return Outcome("Приложение не установлено — открываю веб-версию.",
                    Intent(Intent.ACTION_VIEW, Uri.parse(url)).withTask(ctx))
            }
            return Outcome("Не нашёл «$t», сэр.")
        }

        if (t.length >= 2) {
            for (ri in apps) {
                val label = try {
                    ri.loadLabel(pm).toString().lowercase(Locale.getDefault())
                } catch (e: Exception) { "" }
                if (label == t || label.startsWith(t) || (label.contains(t) && t.length >= 4)) {
                    return Outcome(
                        "Открываю ${ri.loadLabel(pm)}.",
                        pm.getLaunchIntentForPackage(ri.activityInfo.packageName)?.withTask(ctx)
                    )
                }
            }
        }
        if (Regex("интернет|браузер|броузер").containsMatchIn(t)) {
            return Outcome("Открываю браузер.", Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")).withTask(ctx))
        }
        return Outcome("Не нашёл приложение «$t», сэр.")
    }

    // ------------------------------------------------ созвон в сети Джарвисов

    /**
     * «Созвон со вторым джарвисом», «покажи экран второму», «ответить» на
     * входящий созвон, «заверши созвон».
     *
     * Экран и голос идут по тому же шифрованному каналу, что и сообщения
     * ([NetCall]); здесь только разбор фразы и выбор устройства.
     */
    private fun netCall(ctx: Context, s: String): Outcome? {
        val callWord = Regex("созвон|видеосозвон|видео-?звонок по сети|по сети позвони|" +
            "покажи экран|поделись экраном|покажи свой экран")
        val isCall = callWord.containsMatchIn(s) ||
            (Regex("позвони|созвонись").containsMatchIn(s) &&
                Regex("второму|джарвис|по сети|сеть").containsMatchIn(s))
        if (!isCall) {
            // управление идущим созвоном
            if (!NetCall.isBusy()) return null
            return when {
                Regex("^(ответить|ответь|принять|прими|приступай|да)$").matches(s) ->
                    Outcome(
                        NetCall.accept(ctx),
                        // сразу показываем экран звонка: иначе человек слышит
                        // голос, но картинки не видит
                        launch = Intent(ctx, NetCallActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        endDialog = true
                    )
                Regex("отклони|откажись|не отвечай").containsMatchIn(s) ->
                    Outcome(NetCall.decline(ctx), endDialog = true)
                Regex("заверши|положи|конец|отбой|хватит|закрой").containsMatchIn(s) &&
                    Regex("созвон|звонок|трубк|связь").containsMatchIn(s) ->
                    Outcome(NetCall.hangUp(ctx), endDialog = true)
                else -> null
            }
        }
        val peers = NetStore.peers(ctx)
        if (peers.isEmpty()) {
            return Outcome(
                "В сети Джарвисов пока никого, сэр. Подключите второй телефон: " +
                    "«Сеть Джарвисов» → QR-код."
            )
        }
        val target = peers.firstOrNull { NetHub.isOnline(it.deviceId) } ?: peers.first()
        val online = NetHub.isOnline(target.deviceId)
        if (!online) {
            return Outcome(
                "«${target.name}» не на связи, сэр. Созвон возможен, когда оба узла в сети — " +
                    "нажмите «Переподключиться» в «Сети Джарвисов»."
            )
        }
        if (NetCall.isBusy()) return Outcome(NetStream.busySpeech())
        val speech = NetCall.invite(ctx, target.deviceId, target.name)
        return Outcome(
            speech,
            launch = Intent(ctx, NetCallActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            endDialog = true
        )
    }

    // ------------------------------------------------- входящие звонки WhatsApp

    /**
     * «Ответить», «отклонить», «положи звонок» — но только когда звонок
     * действительно идёт: иначе «да» и «нет» остаются обычными словами.
     *
     * Сами кнопки жмёт служба спец. возможностей ([AutoSendService]); здесь
     * только слово человека и ответ голосом.
     */
    private fun callAction(ctx: Context, s: String): Outcome? {
        val ringing = WaCallIncoming.ringing()
        val inCall = WaCallIncoming.inCall()
        if (!ringing && !inCall) return null
        val said = WaCallIncoming.said(s, ringing, inCall)
        if (said == WaCallIncoming.Action.NONE) return null
        val who = WaCallIncoming.callerName
        if (!AutoSend.enabled(ctx)) return Outcome(WaCallIncoming.needServiceSpeech())
        WaCallIncoming.request(said)
        return when (said) {
            WaCallIncoming.Action.ANSWER ->
                Outcome(WaCallIncoming.answeredSpeech(who), endDialog = true)
            WaCallIncoming.Action.DECLINE ->
                Outcome(WaCallIncoming.declinedSpeech(who), endDialog = true)
            else -> Outcome(WaCallIncoming.hungUpSpeech(who), endDialog = true)
        }
    }

    // --------------------------------------- отложенные действия и выбор

    /**
     * «Подтверждаю»/«второму»/«в 15:00» — ответ на начатое действие.
     * Возвращает null, если ничего не ждёт ответа: тогда фраза идёт дальше.
     */
    private fun pendingAction(ctx: Context, s: String): Outcome? {
        // «позвони по видео маме» → список контактов: ответ «мама»/«второму»
        // должен стать звонком, а не новой темой разговора
        if (WaCall.hasChoice()) {
            val video = WaCall.choiceWasVideo()
            if (Regex("^(?:отмена|отмени|никому|не надо|нет)$").matches(s)) {
                WaCall.clearChoice()
                return Outcome("Хорошо, никому не звоню, сэр.")
            }
            // это новая команда, а не выбор — уточнение снимаем
            val newCommand = WaCall.isCommand(s) || Regex(
                "^(?:позвони|набери|звони|напиши|отправь|открой|включи|выключи|поставь|" +
                    "скажи|напомни|что|как|когда|где|сколько|какая|какой|какие|почему|зачем)"
            ).containsMatchIn(s)
            if (!newCommand) {
                val picked = WaCall.resolveChoice(s)
                if (picked != null) {
                    WaCall.clearChoice()
                    return waDial(ctx, picked.name, picked.number, video)
                }
                return null
            }
            WaCall.clearChoice()
            return null
        }

        if (SmartCall.hasChoice()) {
            if (Regex("^(?:отмена|отмени|никому|не надо|нет)$").matches(s)) {
                SmartCall.clearChoice()
                return Outcome("Хорошо, никому не звоню, сэр.")
            }
            val looksLikeChoice = CallMatch.ordinal(s) != null ||
                SmartCall.choiceNames().any { CallMatch.score(s, it) > 0 }
            if (looksLikeChoice) {
                SmartCall.resolveChoice(ctx, s)?.let { return it }
            }
            return null
        }

        val p = Briefing.pending(ctx) ?: return null
        if (BriefingParse.decline(s)) {
            Briefing.clearPending(ctx)
            return Outcome("Отменил, сэр.")
        }
        if (BriefingParse.confirm(s)) return Outcome(Briefing.confirmPending(ctx))
        if (p.action == "add" && p.start == 0L) {
            val at = BriefingParse.clockAnswer(s, System.currentTimeMillis())
            if (at != null) return Outcome(Briefing.setPendingTime(ctx, at))
        }
        return null
    }

    // ------------------------------------------------------------ обновления

    /**
     * «Проверь обновления», «обнови джарвиса», «какая версия», автообновление.
     * Проверка и скачивание — только в фоне, установку подтверждает система.
     */
    private fun updates(ctx: Context, s: String): Outcome? {
        val version = Updater.localVersion(ctx)

        if (Regex("какая (?:у тебя |твоя )?верси|версия джарвиса|когда обновлял").containsMatchIn(s)) {
            return Outcome("Установлена версия $version, сэр. Обновления — из релизов GitHub.")
        }
        if (Regex("выключи автообновление|не проверяй обновления").containsMatchIn(s)) {
            Prefs.setUpdateAuto(ctx, false)
            return Outcome("Хорошо, сэр: сам проверять обновления не буду. " +
                "Проверить вручную — «проверь обновления».")
        }
        if (Regex("включи автообновление|проверяй обновления").containsMatchIn(s)) {
            Prefs.setUpdateAuto(ctx, true)
            return Outcome("Включил, сэр. Буду смотреть раз в сутки при запуске.")
        }
        if (Regex("обнови(?:сь|ть)?(?: джарвис[а-я]*)?|установи обновление|поставь обновление")
                .containsMatchIn(s) &&
            !Regex("проверь|есть ли|доступн").containsMatchIn(s)
        ) {
            return Outcome(
                "Проверяю и качаю обновление, сэр. Это может занять минуту.",
                async = { c, cb -> cb(Updater.downloadAndInstall(c)) }
            )
        }
        if (Regex("проверь обновлени|есть (?:ли )?обновлени|новую версию").containsMatchIn(s)) {
            return Outcome(
                "Проверяю обновления, сэр.",
                async = { c, cb -> cb(Updater.checkAndSpeak(c)) }
            )
        }
        return null
    }

    // ---------------------------------------------------- оплата проезда

    /**
     * «Джарвис, оплати проезд».
     *
     * Номер оплаты (пять цифр) виден только на валидаторе в салоне, поэтому
     * окно [FareActivity] смотрит камерой на него, а приложение оплаты
     * открывается уже с номером в буфере. Платёж подтверждает человек.
     */
    private fun fare(ctx: Context, s: String): Outcome? {
        // «какой номер проезда», «что с оплатой проезда» — просто состояние
        if (!Fare.isCommand(s)) {
            if (Regex("номер (?:для )?проезда|код проезда").containsMatchIn(s) &&
                Prefs.lastFareCode(ctx).isNotBlank()
            ) {
                val code = Prefs.lastFareCode(ctx)
                return Outcome("Последний номер проезда: ${Fare.spoken(code)}. " +
                    "Скажите «оплати проезд» — открою оплату с этим номером.")
            }
            return null
        }
        if (!CameraShot.available(ctx)) {
            return Outcome(
                "Камеры нет, сэр, а номер проезда виден только на валидаторе. " +
                    "Назовите пять цифр: «оплати проезд 4 5 2 1 7»."
            )
        }
        val code = Fare.parseCode(s)
        return Outcome(
            if (code != null) "Готовлю оплату с номером ${Fare.spoken(code)}, сэр."
            else "Смотрю, где вы, и читаю номер на валидаторе, сэр.",
            launch = FareActivity.intent(ctx, s, code)
        )
    }

    // ----------------------------------------------------------- камера

    /**
     * «Джарвис, посмотри вокруг», «что ты видишь», «что это за цветок».
     *
     * Кадр делает окно [CameraActivity]: Android разрешает камеру только
     * видимому приложению, из фона снимать не будем и не пытаемся.
     */
    private fun cameraLook(ctx: Context, s: String): Outcome? {
        if (Regex("не смотри (?:в )?камер|выключи камеру|камера не нужна").containsMatchIn(s)) {
            Prefs.setCameraLook(ctx, false)
            return Outcome("Хорошо, сэр: камерой больше не смотрю. Вернуть — «смотри камерой».")
        }
        if (Regex("смотри камерой|включи камеру|разреши камеру").containsMatchIn(s)) {
            Prefs.setCameraLook(ctx, true)
            return Outcome(
                "Камера разрешена, сэр. Скажите «посмотри вокруг» — сниму один кадр и опишу.",
                launch = CameraActivity.intent(ctx, "", VisionPrompt.Mode.FULL)
            )
        }
        if (!VisionPrompt.isCamera(s)) return null
        if (!Prefs.cameraLook(ctx)) {
            return Outcome("Камерой я не смотрю, сэр: это выключено. Скажите «смотри камерой».")
        }
        if (!Llm.ready(ctx)) return Outcome(Llm.missingKeyText(ctx), openApp = true)
        return Outcome(
            "Смотрю, сэр.",
            launch = CameraActivity.intent(ctx, s, VisionPrompt.cameraMode(s))
        )
    }

    // --------------------------------------------------- анализ экрана

    /**
     * «Скажи ответ», «объясни полностью», «что мне ответить»,
     * «проанализируй экран полностью». Снимок — только с разрешения системы.
     */
    private fun screenIntel(ctx: Context, s: String): Outcome? {
        if (Regex("не отправляй (?:снимки|экран|скриншот)|выключи (?:отправку )?(?:снимков|экрана) в ии")
                .containsMatchIn(s)
        ) {
            Prefs.setScreenSendImage(ctx, false)
            return Outcome("Хорошо, сэр: снимки экрана больше не уходят в ИИ.")
        }
        if (Regex("разреши (?:отправку )?(?:снимков|экрана)|включи отправку снимков")
                .containsMatchIn(s)
        ) {
            Prefs.setScreenSendImage(ctx, true)
            return Outcome("Отправка снимков экрана в ИИ включена, сэр. " +
                "Разрешение на снимок по-прежнему спрашивает система.")
        }
        if (Regex("нет доступа к экрану|что с анализом экрана").containsMatchIn(s)) {
            return Outcome(
                ScreenIntel.lastError ?: "Анализ экрана работает: скажите «скажи ответ»."
            )
        }
        val mode = VisionPrompt.modeOf(s) ?: return null
        return ScreenIntel.outcome(ctx, mode, s)
    }

    // ----------------------------------------------------- сеть Джарвисов

    /**
     * «Сеть Джарвисов»: включение узла, список устройств, сообщения другому
     * Джарвису и запросы о его состоянии.
     */
    private fun jarvisNet(ctx: Context, s: String): Outcome? {
        val mentionsNet = Regex("сеть джарвис|джарвис сеть|сеть джарвисов|джарвисов сеть")
            .containsMatchIn(s)

        // Созвон в сети Джарвисов: экран второго телефона и голос.
        netCall(ctx, s)?.let { return it }

        // Туннель: «через туннель», «tailscale», «не трогай роутер».
        // Отвечаем раньше глобального подключения: это другой способ.
        val tunnelAsk = Regex("туннел|tailscale|тейлскейл|wireguard|вайргард|zerotier|меш|mesh")
            .containsMatchIn(s) ||
            (Regex("впн|vpn|не трогай роутер|без роутера").containsMatchIn(s) &&
                (mentionsNet || Regex("сеть|джарвис|подключ").containsMatchIn(s)))
        if (tunnelAsk) {
            if (Regex("выключи|отключи|не надо|не используй").containsMatchIn(s)) {
                Prefs.setNetTunnel(ctx, false)
                return Outcome("Хорошо, сэр: туннель в приглашениях не использую.")
            }
            Prefs.setNetTunnel(ctx, true)
            if (Regex("как|что|объясни|расскажи|почему").containsMatchIn(s) &&
                !Regex("включи|поставь|проверь|настрой").containsMatchIn(s)
            ) {
                return Outcome(NetTunnel.explain())
            }
            if (Regex("проверь|видишь|есть").containsMatchIn(s)) {
                return Outcome(NetTunnel.speech())
            }
            return Outcome(
                NetTunnel.speech() + " Если туннеля нет — " + NetTunnel.explain(),
                launch = try {
                    Intent(Intent.ACTION_VIEW, Uri.parse(NetTunnel.TAILSCALE_MARKET))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                } catch (e: Exception) {
                    null
                }
            )
        }

        // Глобальное подключение: «открой порт», «глобальная сеть», «адрес из интернета»
        val globalAsk = Regex(
            "глобальн|из интернета|через интернет|внешн(ий|яя|ее) (адрес|сеть)|" +
                "открой порт|пробрось порт|проброс порта|порт на роутере"
        ).containsMatchIn(s) &&
            // только как просьба, а не вопрос «что такое глобальная сеть»
            Regex("открой|включи|пробрось|подключи|дай|покажи|какой|мой|адрес|" +
                "сделай|настрой").containsMatchIn(s)
        if (globalAsk) {
            if (Regex("выключи|отключи|закрой").containsMatchIn(s)) {
                Prefs.setNetGlobal(ctx, false)
                return Outcome("Глобальное подключение выключено: работаем только в своей Wi-Fi.")
            }
            Prefs.setNetGlobal(ctx, true)
            Prefs.setNetUpnp(ctx, true)
            // если туннель уже есть — проброс роутера не нужен, говорим об этом
            val tunnel = if (Prefs.netTunnel(ctx)) NetTunnel.current() else null
            if (tunnel != null) {
                return Outcome(
                    "Проброс роутера не нужен, сэр: вижу ${NetTunnel.label(tunnel.ifName)} " +
                        "с адресом ${tunnel.ip} — сеть пойдёт через туннель. " +
                        "Приглашение уже с этим адресом."
                )
            }
            return Outcome(
                "Открываю порт на роутере для глобальной сети, сэр. Это несколько секунд.",
                async = { c, cb ->
                    val lan = NetUpnp.lanAddress()
                    if (lan == null) {
                        cb("Не вижу локального адреса, сэр: телефон не в Wi-Fi.")
                    } else {
                        val port = Prefs.netPort(c)
                        val result = NetUpnp.open(port, lan)
                        Prefs.setNetUpnpStatus(c, result.message)
                        Prefs.setNetUpnpAt(c, System.currentTimeMillis())
                        if (result.ok) {
                            val ext = result.externalIp.ifBlank {
                                NetGlobal.refresh(c, force = true)
                            }
                            val addr = if (ext.isBlank()) "" else "$ext:$port"
                            cb(
                                if (addr.isBlank())
                                    "${result.message} Откройте «Сеть Джарвисов» — приглашение " +
                                        "для второго телефона уже с внешним адресом."
                                else
                                    "${result.message} Приглашение для второго телефона: " +
                                        "«$addr» и код в приложении. Скажите второму телефону " +
                                        "«подключись к сети джарвисов», и он вставит этот QR."
                            )
                        } else {
                            cb(result.message)
                        }
                    }
                }
            )
        }

        // включить / выключить узел
        if (mentionsNet || Regex("включи сеть|запусти сеть").containsMatchIn(s)) {
            if (Regex("выключи|отключи|останови|закрой").containsMatchIn(s)) {
                return Outcome(
                    "Выключаю сеть Джарвисов, сэр. Подключённые устройства потеряют связь.",
                    async = { c, cb -> NetHub.stop(c); cb("Сеть Джарвисов выключена, сэр.") }
                )
            }
            if (Regex("включи|запусти|подними|открой").containsMatchIn(s)) {
                return Outcome(
                    "Запускаю сеть Джарвисов, сэр.",
                    async = { c, cb ->
                        val started = NetHub.start(c)
                        val invite = NetHub.invite(c)
                        val code = invite?.code ?: NetStore.pairCode(c)
                        cb(
                            "$started\nКод подключения: $code. " +
                                "Откройте «Сеть Джарвисов» в приложении — там QR-код для второго телефона."
                        )
                    }
                )
            }
            if (Regex("код|приглаш|qr|куар").containsMatchIn(s)) {
                val invite = NetHub.invite(ctx)
                return if (invite == null) {
                    Outcome("Не вижу локальный адрес, сэр. Проверьте, что телефон в Wi-Fi.")
                } else {
                    Outcome(
                        "Код подключения: ${invite.code}. Адрес ${invite.host}:${invite.port}. " +
                            "QR-код — в разделе «Сеть Джарвисов»."
                    )
                }
            }
        }

        // список устройств
        if (Regex("какие устройства|кто (?:сейчас )?(?:подключ|в сети)|устройства в сети|" +
                "список устройств|кто в сети джарвис").containsMatchIn(s)
        ) {
            return Outcome(NetHub.devicesSpeech(ctx))
        }

        // сообщение всем устройствам сети
        val toAll = Regex(
            "^(?:передай|скажи|сообщи|напиши)\\s+всем(?:\\s+джарвис[а-я]*)?\\s*[,:]?\\s*" +
                "(?:что\\s+|чтобы\\s+)?(.+)$"
        ).find(s)
        if (toAll != null) {
            val body = toAll.groupValues[1].trim()
            if (body.length < 2) return Outcome("Что передать всем, сэр?")
            return Outcome(
                "Передаю всем устройствам сети…",
                async = { c, cb -> cb(NetHub.sendAll(c, body)) }
            )
        }

        // ответ последнему, кто писал
        val replyTo = Regex(
            "^(?:ответь|отвечай)\\s+(?:второму\\s+)?джарвис[а-я]*\\s*[,:]?\\s*(.+)$"
        ).find(s)
        if (replyTo != null) {
            val body = replyTo.groupValues[1].trim()
            val target = NetHub.resolveTarget(ctx, "второму")
                ?: NetHub.lastIncomingPeer(ctx)
                ?: return Outcome("Отвечать некому, сэр: в сети нет устройств.")
            if (body.length < 1) return Outcome("Что ответить, сэр?")
            return Outcome(
                "Отвечаю «${target.name}»…",
                async = { c, cb -> cb(NetHub.sendText(c, target.deviceId, body)) }
            )
        }

        // «скажи второму джарвису поставь громкость на максимум», «второму
        // джарвису громкость на максимум», «скажи второму, что я задержусь».
        // Слово «на» и даже слово «Джарвис» тут не обязательны.
        NetProtocol.peerTarget(s)?.let { (who, body) ->
            val target = NetHub.resolveTarget(ctx, who)
                ?: return Outcome(
                    "Второго телефона сейчас нет в сети, сэр. Скажите «включи сеть " +
                        "джарвисов» и подключите его — сама команда к нему не ушла."
                )
            if (NetProtocol.looksLikeCommand(body)) {
                return Outcome(
                    "Передаю «${target.name}»: $body",
                    endDialog = true,
                    async = { c, cb ->
                        cb("«${target.name}»: " + NetHub.askCommand(c, target.deviceId, body))
                    }
                )
            }
            return Outcome(
                "Передаю «${target.name}»…",
                async = { c, cb -> cb(NetHub.sendText(c, target.deviceId, body)) }
            )
        }

        // сообщение другому Джарвису
        val textMsg = Regex(
            "^(?:передай|скажи|сообщи|напиши)\\s+(.+?)\\s+джарвис[а-я]*\\s*[,:]?\\s*(?:что\\s+|чтобы\\s+)?(.+)$"
        ).find(s)
        if (textMsg != null) {
            val targetText = textMsg.groupValues[1]
            val body = textMsg.groupValues[2].trim()
            val target = NetHub.resolveTarget(ctx, targetText)
                ?: return Outcome(
                    "В сети пока нет устройств, сэр. Скажите «включи сеть джарвисов» " +
                        "и подключите второй телефон."
                )
            if (body.length < 1) return Outcome("Что именно передать, сэр?")
            // «скажи второму джарвису поставь громкость на максимум» — не записка,
            // а команда: выполнится там и ответит словами
            if (NetProtocol.looksLikeCommand(body)) {
                return Outcome(
                    "Передаю «${target.name}»: $body",
                    endDialog = true,
                    async = { c, cb ->
                        cb("«${target.name}»: " + NetHub.askCommand(c, target.deviceId, body))
                    }
                )
            }
            return Outcome(
                "Передаю «${target.name}»…",
                async = { c, cb -> cb(NetHub.sendText(c, target.deviceId, body)) }
            )
        }

        // голосовое сообщение
        val voiceMsg = Regex(
            "^(?:передай|отправь)\\s+голосовое\\s+(.+?)\\s+джарвис[а-я]*\\s*$"
        ).find(s)
        if (voiceMsg != null) {
            val target = NetHub.resolveTarget(ctx, voiceMsg.groupValues[1])
                ?: return Outcome("В сети нет устройств, сэр. Сначала подключите второй телефон.")
            if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                return Outcome("Для голосового сообщения нужен доступ к микрофону, сэр.")
            }
            return Outcome(
                "Записываю голосовое для «${target.name}», сэр. Говорите.",
                // микрофон на время записи забирает сам sendVoice — иначе
                // служба распознавания и запись тянут его одновременно
                async = { c, cb -> cb(NetHub.sendVoice(c, target.deviceId, 5)) }
            )
        }

        // полное управление по сети: «на втором телефоне включи фонарик»
        remoteCommand(ctx, s)?.let { return it }

        // запрос состояния другого Джарвиса
        val ask = Regex(
            "^(?:спроси|узнай|поинтересуйся)\\s+(?:у\\s+)?(.+?)\\s+джарвис[а-я]*\\s*[,:]?\\s*(.*)$"
        ).find(s)
        if (ask != null) {
            val target = NetHub.resolveTarget(ctx, ask.groupValues[1])
                ?: return Outcome("В сети нет устройств, сэр. Сначала подключите второй телефон.")
            val what = ask.groupValues[2]
            // «спроси у второго джарвиса про заряд / планы / память» — единая таблица
            val task = NetProtocol.Task.fromSpeech(what) ?: NetProtocol.Task.STATUS
            return Outcome(
                "Спрашиваю у «${target.name}», сэр.",
                async = { c, cb -> cb(NetHub.askTask(c, target.deviceId, task)) }
            )
        }

        // «найди телефон»: громкий сигнал на втором устройстве
        if (Regex("(?:найди|поищи|подай сигнал)(?:\\s+на)?\\s+(?:мой\\s+|этот\\s+|второй\\s+)?" +
                "телефон|где (?:мой\\s+|второй\\s+)?(?:телефон|джарвис)")
                .containsMatchIn(s)
        ) {
            val target = NetHub.lastIncomingPeer(ctx) ?: NetHub.resolveTarget(ctx, "")
                ?: return Outcome(
                    "Искать негде, сэр: в сети нет других устройств. Скажите «включи сеть джарвисов»."
                )
            return Outcome(
                "Сигналю на «${target.name}», сэр.",
                async = { c, cb -> cb(NetHub.askTask(c, target.deviceId, NetProtocol.Task.FIND)) }
            )
        }

        // фонарик на втором устройстве: только если явно про Джарвиса
        if (Regex("фонар|фонарик|вспышк").containsMatchIn(s) &&
            Regex("джарвис|второ[йге]|устройств").containsMatchIn(s)
        ) {
            val target = NetHub.resolveTarget(ctx, s.substringBefore("джарвис"))
                ?: return Outcome("В сети нет устройств, сэр. Сначала подключите второй телефон.")
            val task = if (Regex("выключи|отключи|погаси|потуши").containsMatchIn(s))
                NetProtocol.Task.FLASH_OFF else NetProtocol.Task.FLASH_ON
            return Outcome(
                "Передаю «${target.name}»…",
                async = { c, cb -> cb(NetHub.askTask(c, target.deviceId, task)) }
            )
        }

        // что нового из сети
        if (Regex("что нового в сети|прочитай (?:сообщения|переписку) из сети|" +
                "сообщения из сети|кто мне писал из сети|что писали джарвисы")
                .containsMatchIn(s)
        ) {
            return Outcome(NetHub.messagesSpeech(ctx))
        }

        // «А ты видишь второй Джарвис?», «подключись ко второму джарвису»
        // Раньше такие фразы уходили в ИИ, и он отвечал «у меня нет доступа к
        // другим ИИ-системам» — хотя сеть Джарвисов своя и её надо просто включить.
        if (Regex("второ[йго]\\s+(?:джарвис|телефон|устройств)|друг(?:ой|ому)\\s+джарвис|" +
                "другие джарвисы|другое устройство|соседн[а-я]*\\s+телефон")
                .containsMatchIn(s)
        ) {
            return Outcome(netStatus(ctx))
        }

        return null
    }

    /**
     * Честное состояние сети в ответ на вопрос про «второго Джарвиса»:
     * что есть, что не так и один конкретный следующий шаг.
     */
    private fun netStatus(c: Context): String {
        val peers = NetStore.peers(c)
        val online = peers.filter { NetHub.isOnline(it.deviceId) }.map { it.name }
        val running = NetHub.isRunning() || Prefs.netEnabled(c)
        return when {
            peers.isEmpty() ->
                "Сеть Джарвисов пока пуста, сэр: второй телефон ещё не сопряжён. " +
                    "Скажите «включи сеть джарвисов» — покажу код и QR, а на втором телефоне " +
                    "откройте «Сеть Джарвисов» и отсканируйте его. Сопрягать нужно один раз, " +
                    "дальше связь поднимается сама."
            !running ->
                "Устройства в сети есть (${peers.joinToString(", ") { it.name }}), но узел выключен. " +
                    "Скажите «включи сеть джарвисов» — подниму связь."
            online.isEmpty() ->
                "Второй Джарвис сопряжён, сэр, но сейчас не отвечает. Проверьте, что оба телефона " +
                    "в одной Wi-Fi сети и на втором включена «Сеть Джарвисов». Я продолжаю искать " +
                    "его сам, в том числе по новому адресу после перезагрузки роутера."
            else ->
                "Да, сэр, на связи: ${online.joinToString(", ")}. Можно сказать " +
                    "«спроси у второго джарвиса про заряд» или «передай второму джарвису, что я скоро буду»."
        }
    }

    // -------------------------------------------- ежедневный доклад и календарь

    /**
     * «Что сегодня по плану», «что у меня завтра», «добавь встречу…»,
     * «перенеси…», «удали событие…», настройки доклада и тихих часов.
     */
    private fun briefing(ctx: Context, s: String): Outcome? {
        briefSettings(ctx, s)?.let { return it }

        // события календаря голосом
        BriefingParse.newEvent(s, System.currentTimeMillis())?.let { parsed ->
            return Outcome(
                "Секунду, сэр.",
                async = { c, cb -> cb(Briefing.addByVoice(c, parsed)) }
            )
        }
        BriefingParse.moveEvent(s, System.currentTimeMillis())?.let { move ->
            return Outcome(
                "Ищу событие, сэр.",
                async = { c, cb -> cb(Briefing.moveByVoice(c, move)) }
            )
        }
        BriefingParse.deleteEvent(s)?.let { query ->
            return Outcome(
                "Ищу событие, сэр.",
                async = { c, cb -> cb(Briefing.deleteByVoice(c, query)) }
            )
        }

        val kind = BriefingParse.kindOf(s)
        val range = when (kind) {
            BriefingParse.Kind.EVENING -> BriefingParse.Range.TOMORROW
            BriefingParse.Kind.MORNING -> BriefingParse.Range.TODAY
            else -> BriefingParse.rangeOf(s)
        } ?: return null

        return Outcome(
            if (kind == null) "Собираю расписание, сэр." else "Готовлю доклад, сэр.",
            async = { c, cb ->
                val weather = if (Prefs.briefingWeather(c) && range != BriefingParse.Range.WEEK) {
                    try { Weather.fetch("") } catch (e: Exception) { null }
                } else null
                val greeting = when (kind) {
                    BriefingParse.Kind.MORNING -> "Доброе утро, сэр."
                    BriefingParse.Kind.EVENING -> "Добрый вечер, сэр."
                    else -> null
                }
                cb(Briefing.compose(c, range, System.currentTimeMillis(), weather, greeting))
            }
        )
    }

    /** Настройки доклада: время, включение, тихие часы. */
    private fun briefSettings(ctx: Context, s: String): Outcome? {
        val morning = Regex("утренн").containsMatchIn(s)
        val evening = Regex("вечерн").containsMatchIn(s)
        val quiet = Regex("тих[а-я]* час").containsMatchIn(s)

        if (quiet) {
            val range = Regex(
                "с\\s+(\\d{1,2}(?::\\d{2})?)\\s+до\\s+(\\d{1,2}(?::\\d{2})?)"
            ).find(s)
            if (range != null) {
                val from = BriefingParse.minuteOfDay(range.groupValues[1])
                val to = BriefingParse.minuteOfDay(range.groupValues[2])
                if (from != null && to != null) {
                    Prefs.setQuietOn(ctx, true)
                    Prefs.setQuietFrom(ctx, BriefingParse.clockText(from))
                    Prefs.setQuietTo(ctx, BriefingParse.clockText(to))
                    return Outcome(
                        "Тихие часы: с ${BriefingParse.clockText(from)} до " +
                            "${BriefingParse.clockText(to)}, сэр. В это время доклад не звучит."
                    )
                }
            }
            if (Regex("выключи|отключи").containsMatchIn(s)) {
                Prefs.setQuietOn(ctx, false)
                return Outcome("Тихие часы выключены, сэр.")
            }
            if (Regex("включи").containsMatchIn(s)) {
                Prefs.setQuietOn(ctx, true)
                return Outcome(
                    "Тихие часы включены: с ${Prefs.quietFrom(ctx)} до ${Prefs.quietTo(ctx)}."
                )
            }
            return Outcome(
                if (Prefs.quietOn(ctx))
                    "Тихие часы: с ${Prefs.quietFrom(ctx)} до ${Prefs.quietTo(ctx)}. " +
                        "Сказать иначе: «тихие часы с 23 до 7»."
                else "Тихие часы выключены."
            )
        }

        if (!morning && !evening) return null

        val what = if (morning) "утренний" else "вечерний"
        val time = Regex("(?:в|на)\\s+(\\d{1,2}(?::\\d{2})?)(?:\\s|$)").find(s)
        if (time != null) {
            val minute = BriefingParse.minuteOfDay(time.groupValues[1])
            if (minute != null) {
                if (morning) {
                    Prefs.setBriefingMorning(ctx, true)
                    Prefs.setBriefingMorningTime(ctx, BriefingParse.clockText(minute))
                } else {
                    Prefs.setBriefingEvening(ctx, true)
                    Prefs.setBriefingEveningTime(ctx, BriefingParse.clockText(minute))
                }
                Briefing.scheduleAll(ctx)
                return Outcome(
                    "Хорошо, сэр: $what доклад в ${BriefingParse.clockText(minute)}."
                )
            }
        }
        if (Regex("выключи|отключи").containsMatchIn(s)) {
            if (morning) Prefs.setBriefingMorning(ctx, false) else Prefs.setBriefingEvening(ctx, false)
            Briefing.scheduleAll(ctx)
            return Outcome("Выключил $what доклад, сэр.")
        }
        if (Regex("включи").containsMatchIn(s)) {
            if (morning) Prefs.setBriefingMorning(ctx, true) else Prefs.setBriefingEvening(ctx, true)
            Briefing.scheduleAll(ctx)
            return Outcome(
                "Включил $what доклад: " +
                    (if (morning) Prefs.briefingMorningTime(ctx) else Prefs.briefingEveningTime(ctx)) + "."
            )
        }
        if (Regex("во сколько|когда|время").containsMatchIn(s)) {
            return Outcome(
                if (morning) "Утренний доклад в ${Prefs.briefingMorningTime(ctx)}."
                else "Вечерний доклад в ${Prefs.briefingEveningTime(ctx)}."
            )
        }
        return null
    }

    // ------------------------------------------------- журнал и завершение звонка

    /** Журнал звонков, пропущенные, SIM и «заверши звонок». */
    private fun callExtras(ctx: Context, s: String): Outcome? {
        if (Regex("заверши звонок|закончи звонок|сбрось звонок|положи трубку|отмени звонок|повесь трубку")
                .containsMatchIn(s)
        ) {
            return SmartCall.endCall(ctx)
        }
        if (Regex("сколько сим|какие сим|какой сим|сим-карт|какую сим|две сим").containsMatchIn(s) &&
            !Regex("позвони|набери").containsMatchIn(s)
        ) {
            return Outcome(SmartCall.simInfo(ctx))
        }
        if (Regex("кто (?:мне )?звонил|кто набирал|какие (?:были )?пропущенн|" +
                "пропущенные звонки|сколько пропущенн|журнал звонков|последние звонки|" +
                "какие звонки|звонки за сегодня").containsMatchIn(s)
        ) {
            return SmartCall.logAnswer(ctx, s)
        }
        return null
    }

    // ------------------------------------------------------- связь: звонок / смс

    /**
     * Звонки: номер или контакт. Вся работа с контактами, SIM и неоднозначными
     * именами живёт в [SmartCall] — здесь только разбор фразы.
     */
    private fun call(ctx: Context, s: String): Outcome? {
        // «позвони маме по видео» — обычный звонок видео не умеет, ведём в WhatsApp
        if (WaCall.video(s) && Regex("позвони|набери|звони|созвонись|видеозвонок")
                .containsMatchIn(s)
        ) {
            waCall(ctx, s)?.let { return it }
        }
        val sim = CallMatch.simChoice(s)
        Regex("позвони (?:по )?(?:номеру\\s+)?([+\\d][\\d\\s()-]{5,})").find(s)?.let { m ->
            return SmartCall.dialNumber(ctx, m.groupValues[1].trim(), sim)
        }
        Regex("^(?:позвони|набери|вызови|позвонить)(?:\\s+(?:на|по|в))?\\s+(.+)$")
            .find(s)?.let { m ->
                return SmartCall.dialByName(ctx, m.groupValues[1].trim(), sim)
            }
        return null
    }

    // ------------------------------------------------- звонки через WhatsApp

    /**
     * «Позвони по ватсапу маме», «видеозвонок в ватсап Айгуль».
     *
     * API звонков у WhatsApp нет, поэтому открываем чат с контактом, а кнопку
     * «Звонок»/«Видеозвонок» жмёт служба спец. возможностей ([WaCall]).
     */
    private fun waCall(ctx: Context, s: String): Outcome? {
        if (!WaCall.isCommand(s)) return null
        val video = WaCall.video(s)
        val who = WaCall.contactOf(s)
            ?: return Outcome("Кому звонить в WhatsApp, сэр? Скажите «позвони по ватсапу Айгуль».")
        if (!hasContacts(ctx)) return contactsNeeded(ctx)

        // прямой номер вместо имени
        val digits = CallMatch.digits(who)
        if (digits.length >= 5 && digits.length >= who.length - 2) {
            return waDial(ctx, who, who, video)
        }

        val found = SmartCall.search(ctx, who)
        if (found.isEmpty()) {
            return Outcome(
                "Контакт «$who» не найден, сэр. Скажите «позвони в ватсап +7 701 …» — " +
                    "так номер возьму напрямую."
            )
        }
        if (found.size == 1) return waDial(ctx, found[0].name, found[0].number, video)

        // один контакт совпал целиком — переспрашивать не о чем
        val winner = CallMatch.clearWinner(
            who, found.map { CallMatch.Candidate(it.name, it.number, it.label) }
        )
        if (winner != null) return waDial(ctx, winner.name, winner.number, video)

        // несколько — запоминаем выбор, чтобы ответ «второму»/«Мама 2 номер»
        // попал сюда, а не в общий разговор
        WaCall.watchChoice(video, found.map { WaCall.Candidate(it.name, it.number) })
        return Outcome(
            "По запросу «$who» несколько контактов, сэр:\n" + WaCall.choicePrompt() +
                "\nСкажите номер или имя — и я позвоню."
        )
    }

    /** Сам звонок в WhatsApp: чат по номеру + автоматическое нажатие кнопки. */
    private fun waDial(ctx: Context, name: String, number: String, video: Boolean): Outcome {
        val wa = ChatMedia.phoneForWa(number)
            ?: return Outcome("Не разобрал номер «$number» для WhatsApp, сэр (нужен код страны).")
        val pkg = installedWa(ctx)
            ?: return Outcome(
                "WhatsApp не установлен, сэр. Звонок через него возможен только с WhatsApp.",
                Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$wa")).withTask(ctx)
            )
        val auto = AutoSend.enabled(ctx)
        if (auto) WaCall.arm(pkg, video)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(WaCall.chatUri(wa))).apply {
            setPackage(pkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val resolved = try { intent.resolveActivity(ctx.packageManager) } catch (e: Exception) { null }
        val target = if (resolved != null) intent
        else Intent(Intent.ACTION_VIEW, Uri.parse(WaCall.chatLink(wa))).withTask(ctx)

        val shown = name.replaceFirstChar { it.uppercase() }
        return Outcome(
            WaCall.speech(shown, number, video, auto),
            target,
            endDialog = true,
            async = if (auto) {
                { _, cb ->
                    Thread.sleep(9_000)
                    val hit = WaCall.clicked
                    WaCall.stop()
                    cb(
                        if (hit) "Звонок в WhatsApp начат, сэр."
                        else WaCall.notFoundSpeech(video)
                    )
                }
            } else null
        )
    }

    // ---------------------------------------------- полное управление по сети

    /**
     * «На втором телефоне включи фонарик», «выполни на кухонном джарвисе
     * будильник на 7:30». Команда уходит целиком и выполняется на том
     * устройстве обычным движком — если там разрешено полное управление.
     */
    private fun remoteCommand(ctx: Context, s: String): Outcome? {
        if (NetStore.peers(ctx).isEmpty()) return null
        val patterns = listOf(
            Regex("^(?:выполни|сделай|запусти)\\s+на\\s+(.+?)\\s+(.+)$"),
            Regex("^на\\s+(.+?)\\s*[:,-]\\s*(.+)$"),
            Regex("^на\\s+(.+?)\\s+(включи|выключи|открой|запусти|поставь|скажи|позвони|напиши|покажи)\\s*(.*)$")
        )
        for (re in patterns) {
            val m = re.find(s) ?: continue
            val target = NetHub.resolveTarget(ctx, m.groupValues[1]) ?: continue
            val command = if (re.pattern.contains("включи|выключи")) {
                (m.groupValues[3] + " " + m.groupValues[4]).trim()
            } else {
                m.groupValues[2].trim()
            }
            if (command.length < 3) continue
            return Outcome(
                "Передаю «${target.name}»: $command",
                endDialog = true,
                async = { c, cb ->
                    cb("«${target.name}»: " + NetHub.askCommand(c, target.deviceId, command))
                }
            )
        }
        // «второму джарвису громкость на максимум» — без «на» и без запятой
        Regex("^(.+?)\\s+джарвис[а-я]*\\s*[,:]?\\s*(.+)$").find(s)?.let { m ->
            val body = m.groupValues[2].trim()
            if (body.length >= 3 && NetProtocol.looksLikeCommand(body)) {
                val target = NetHub.resolveTarget(ctx, m.groupValues[1])
                if (target != null) {
                    return Outcome(
                        "Передаю «${target.name}»: $body",
                        endDialog = true,
                        async = { c, cb ->
                            cb("«${target.name}»: " + NetHub.askCommand(c, target.deviceId, body))
                        }
                    )
                }
            }
        }

        // «по сети …» — на последнее устройство, с которым была связь
        Regex("^по\\s+сети\\s+(.+)$").find(s)?.let { m ->
            val command = m.groupValues[1].trim()
            val target = NetHub.lastIncomingPeer(ctx) ?: NetHub.resolveTarget(ctx, "")
                ?: return null
            return Outcome(
                "Передаю «${target.name}»: $command",
                endDialog = true,
                async = { c, cb ->
                    cb("«${target.name}»: " + NetHub.askCommand(c, target.deviceId, command))
                }
            )
        }
        return null
    }

    private fun sms(ctx: Context, s: String): Outcome? {
        Regex("^(?:напиши|отправь|сообщи)(?:\\s+смс|\\s+сообщение|\\s+сэмс)?\\s+(?:к\\s+|в\\s+|на\\s+)?(\\S+)\\s*(.*)$")
            .find(s)?.let { m ->
                val name = m.groupValues[1].trim()
                if (name.length < 2) return null
                val body = m.groupValues[2]
                    .removePrefix("что ").removePrefix("текст ").removePrefix("сообщение ")
                    .trim().trim(',', ':')
                if (!hasContacts(ctx)) return contactsNeeded(ctx)
                val num = contactNumber(ctx, name)
                if (num == null) {
                    return Outcome("Контакт «$name» не найден, сэр.",
                        Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")).withTask(ctx))
                }
                val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$num")).apply {
                    if (body.isNotBlank()) putExtra("sms_body", body)
                }.withTask(ctx)
                return Outcome(
                    if (body.isBlank()) "Открываю сообщение для $name."
                    else "Сообщение для $name готово — подтвердите отправку.",
                    i
                )
            }
        return null
    }

    private fun hasContacts(ctx: Context) =
        ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun contactsNeeded(ctx: Context): Outcome =
        if (ctx is Activity) {
            ctx.requestPermissions(arrayOf(android.Manifest.permission.READ_CONTACTS), 41)
            Outcome("Дайте доступ к контактам (появился запрос) и повторите команду, сэр.")
        } else {
            Outcome("Нужен доступ к контактам, сэр. Откройте приложение и выдайте разрешение.", openApp = true)
        }

    private fun contactNumber(ctx: Context, name: String): String? {
        if (!hasContacts(ctx)) return null
        val variants = linkedSetOf(name, name.dropLast(1), name.dropLast(2)).filter { it.length >= 2 }
        for (v in variants) {
            val cur = try {
                ctx.contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.NUMBER,
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
                    ),
                    "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                    arrayOf("%$v%"),
                    null
                )
            } catch (e: Exception) { null }
            cur?.use { c ->
                if (c.moveToFirst()) {
                    val num = c.getString(0)
                    if (!num.isNullOrBlank()) return num
                }
            }
        }
        return null
    }

    // --------------------------------------------- отправка в WhatsApp голосом

    /**
     * «Напиши маме в вацап: я уже еду», «отправь в вацап папе что я занят»…
     * Открывает чат WhatsApp с набранным текстом; если включена автоотправка
     * (наш сервис спец. возможностей) — сообщение уходит само.
     */
    private fun waSend(ctx: Context, s: String): Outcome? {
        if (!ChatMedia.isWaPhrase(s)) return null
        // «позвони в ватсап маме», «видеозвонок в ватсап маме» — это звонок,
        // а не сообщение: им занимается waCall
        if (WaCall.isCommand(s)) return null
        val msg = ChatMedia.parseWa(s)
        if (msg == null) {
            return Outcome(
                "Кому и что написать в WhatsApp, сэр? Например: «напиши маме в вацап: я уже еду»."
            )
        }
        val name = msg.name
        if (!hasContacts(ctx)) return contactsNeeded(ctx)
        val raw = contactNumber(ctx, name)
        if (raw == null) {
            return Outcome(
                "Контакт «$name» не найден, сэр. Скажите имя, как оно записано в телефонной книге."
            )
        }
        val num = ChatMedia.phoneForWa(raw)
        if (num == null) {
            return Outcome("Не разобрал номер «$name» для WhatsApp, сэр (нужен номер с кодом страны).")
        }
        val text = msg.body
        val pkg = installedWa(ctx)
        val auto = pkg != null && AutoSend.enabled(ctx)

        if (pkg != null) {
            AutoSend.arm(pkg, text)
            val chat = waChatIntent(num, text, pkg)
            return if (auto) {
                Outcome(
                    "Открываю WhatsApp и отправляю «$text».",
                    chat,
                    endDialog = true,
                    async = { _, cb ->
                        val ok = AutoSend.waitResult()
                        cb(
                            if (ok) "Готово, сэр: сообщение «$text» ушло в WhatsApp."
                            else "Не смог нажать «Отправить» сам — текст набран в чате, нажмите отправку, сэр."
                        )
                    }
                )
            } else {
                Outcome(
                    "Открываю чат «$name» в WhatsApp — текст набран. Нажмите «Отправить», сэр. " +
                        "Чтобы сообщения уходили сами, скажите «включи автоотправку».",
                    chat
                )
            }
        }
        // WhatsApp не установлен — веб-версия wa.me (откроется в браузере)
        return Outcome(
            "WhatsApp не установлен — открываю wa.me с готовым текстом, сэр.",
            Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://wa.me/$num?text=${Uri.encode(text)}")
            ).withTask(ctx)
        )
    }

    /** Установлен ли WhatsApp (обычный или Business); null — нет. */
    private fun installedWa(ctx: Context): String? =
        ChatMedia.WA_PACKAGES.firstOrNull { (pkg, _) ->
            try {
                ctx.packageManager.getLaunchIntentForPackage(pkg) != null
            } catch (e: Exception) {
                false
            }
        }?.first

    /** Интент «открыть чат WhatsApp с набранным текстом» (jid — прямой путь к чату). */
    private fun waChatIntent(num: String, text: String, pkg: String): Intent =
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            setPackage(pkg)
            putExtra(Intent.EXTRA_TEXT, text)
            putExtra("jid", "$num@s.whatsapp.net")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    // -------------------------------------------------------------- карта

    private fun nav(ctx: Context, s: String): Outcome? {
        Regex("^(?:маршрут(?:\\s+до)?|проложи(?:\\s+маршрут)?|как доехать(?:\\s+до)?|как добраться(?:\\s+до)?|веди(?:\\s+до)?|проведи(?:\\s+до)?|довези(?:\\s+до)?)\\s+(.+)$")
            .find(s)?.let { m ->
                val place = m.groupValues[1].trim()
                val q = URLEncoder.encode(place, "UTF-8")
                var i = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$q")).withTask(ctx)
                if (i.resolveActivity(ctx.packageManager) == null) {
                    i = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q")).withTask(ctx)
                }
                return Outcome("Прокладываю маршрут: $place.", i)
            }
        Regex("^(?:где находится|покажи на карте|найди на карте|карта)\\s+(.+)$").find(s)?.let { m ->
            val place = m.groupValues[1].trim()
            val q = URLEncoder.encode(place, "UTF-8")
            return Outcome("Ищу на карте: $place.",
                Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q")).withTask(ctx))
        }
        return null
    }

    // ======================================================= вспомогательные

    /** Добавляет NEW_TASK, если контекст — не Activity (вызов из службы). */
    private fun Intent.withTask(ctx: Context): Intent = apply {
        if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** URL-кодирование запроса. */
    private fun q(text: String): String = URLEncoder.encode(text, "UTF-8")

    private fun audio(c: Context): AudioManager =
        c.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** Отправляет медиа-клавишу в систему — работает и в фоне, без UI. */
    private fun mediaKey(am: AudioManager, code: Int) {
        val t = SystemClock.uptimeMillis()
        try {
            am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
            am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
        } catch (e: Exception) { /* плеер может не поддерживать */ }
    }

    private fun setTorch(c: Context, on: Boolean) {
        val cm = c.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull() ?: throw IllegalStateException("камера не найдена")
        cm.setTorchMode(id, on)
    }
}
