package kz.jarvis.tools

import kz.jarvis.app.AssistantModes
import kz.jarvis.app.BriefingParse
import kz.jarvis.app.CallMatch
import kz.jarvis.app.NetCrypto
import kz.jarvis.app.NetProtocol
import kz.jarvis.app.Update
import kz.jarvis.app.QrCode
import kz.jarvis.app.VisionPrompt
import kz.jarvis.app.AutoReplyLogic
import kz.jarvis.app.ChatMedia
import kz.jarvis.app.DateFacts
import kz.jarvis.app.Deck
import kz.jarvis.app.Emotion
import kz.jarvis.app.Energy
import kz.jarvis.app.Fare
import kz.jarvis.app.FarePilot
import kz.jarvis.app.WaCall
import kz.jarvis.app.WaCallIncoming
import kz.jarvis.app.NetSpeech
import kz.jarvis.app.NetUpnp
import kz.jarvis.app.NetTunnel
import kz.jarvis.app.VoiceNote
import kz.jarvis.app.NetStream
import kz.jarvis.app.TapParse
import kz.jarvis.app.CrashText
import kz.jarvis.app.LanScan
import kz.jarvis.app.LifeCalc
import kz.jarvis.app.LlmRequests
import kz.jarvis.app.OpenWifiLogic
import kz.jarvis.app.Persona
import kz.jarvis.app.Providers
import kz.jarvis.app.MathEngine
import kz.jarvis.app.Randoms
import kz.jarvis.app.TextTools
import kz.jarvis.app.Stopwatch
import kz.jarvis.app.TimeParse
import kz.jarvis.app.Timezones
import kz.jarvis.app.Units
import kz.jarvis.app.ResearchPlan
import kz.jarvis.app.VoiceProfile
import kz.jarvis.app.Know
import kz.jarvis.app.Forecast
import kz.jarvis.app.WakeWords
import kz.jarvis.app.WebSearch
import kz.jarvis.app.WindowCmd
import java.util.Calendar
import kotlin.random.Random

/**
 * Проверка «чистой» логики (MathEngine, WakeWords) на обычной JVM.
 * Запуск: scripts/test-logic.sh — компилируются ТЕ ЖЕ файлы, что попадают в APK.
 */

private var passed = 0
private var failed = 0

private fun check(name: String, expected: Any?, actual: Any?) {
    if (expected == actual) {
        passed++
    } else {
        failed++
        println("  FAIL  $name\n        ожидали: $expected\n        получили: $actual")
    }
}

private fun calc(phrase: String): String? {
    val r = MathEngine.calc(phrase)
    return if (r.ok) MathEngine.format(r.value!!) else r.error
}

fun main() {
    println("== MathEngine ==")
    check("12 умножить на 7", "84", calc("сколько будет 12 умножить на 7"))
    check("250 плюс 30", "280", calc("посчитай 250 плюс 30"))
    check("2+2*3", "8", calc("2+2*3"))
    check("дроби с запятой", "4", calc("1,5 плюс 2,5"))
    check("проценты от", "30", calc("20 процентов от 150"))
    check("сколько процентов", "10", calc("сколько процентов составляет 20 от 200"))
    check("корень", "12", calc("корень из 144"))
    check("деление с остатком", "2,5", calc("сколько будет 10 разделить на 4"))
    check("квадрат", "25", calc("5 в квадрате"))
    check("степень", "1024", calc("2 в степени 10"))
    check("кириллическое х", "12", calc("3 х 4"))
    check("скобки", "5", calc("(12+8)/4"))
    check("отрицательное", "5", calc("-5 плюс 10"))
    check("вычитание", "97", calc("отними 3 от 100"))
    check("цепочка", "33,3333", calc("раздели 100 на 3"))
    check("умножь X на Y", "84", calc("умножь 12 на 7"))
    check("прибавь X к Y", "15", calc("прибавь 5 к 10"))
    check("деление на ноль", "На ноль делить нельзя, сэр.", calc("10 разделить на 0"))
    check("не математика (привет)", null, calc("привет джарвис"))
    check("не математика (ютуб)", null, calc("открой ютуб"))
    check("не математика (фонарик)", null, calc("включи фонарик"))
    check("answer() оформляет", "12 * 7 = 84", MathEngine.answer("сколько будет 12 умножить на 7"))
    check("answer() не врёт про текст", null, MathEngine.answer("открой телеграм"))

    println("== WakeWords ==")
    check("точное слово", true, WakeWords.contains("Джарвис"))
    check("в середине фразы", true, WakeWords.contains("окей Джарвис который час"))
    check("английское", true, WakeWords.contains("jarvis turn on the light"))
    check("опечатка распознавателя", true, WakeWords.contains("Джервис, включи фонарик"))
    check("ложное срабатывание", false, WakeWords.contains("привет, как дела"))
    check("слипшееся «Джарвис он»", true, WakeWords.contains("джарвисон не при чём"))
    check("жарко — не триггер", false, WakeWords.contains("сегодня жарко"))
    check("джакузи — не триггер", false, WakeWords.contains("включи джакузи"))
    check("джаз — не триггер", false, WakeWords.contains("включи джаз"))
    check("пусто", false, WakeWords.contains(""))
    check("strip в начале", "который час", WakeWords.strip("Джарвис, который час"))
    check("strip в конце", "включи фонарик", WakeWords.strip("включи фонарик, джарвис"))
    check("strip только слово", "", WakeWords.strip("Джарвис"))

    println("== TimeParse ==")
    check("таймер на 5 минут", 300, TimeParse.duration("таймер на 5 минут")?.seconds)
    check("человекочитаемо 5 минут", "5 мин.", TimeParse.duration("таймер на 5 минут")?.human)
    check("через 10 минут", 600, TimeParse.duration("через 10 минут")?.seconds)
    check("через 2 часа", 7200, TimeParse.duration("напомни через 2 часа")?.seconds)
    check("30 секунд", 30, TimeParse.duration("таймер на 30 секунд")?.seconds)
    // регрессия: «будильник на 7:30» НЕ должен превращаться в таймер на 7 минут
    check("будильник 7:30 не таймер", null, TimeParse.duration("будильник на 7:30"))
    check("будильник 7:30", "07:30", TimeParse.clock("будильник на 7:30")?.human)
    check("разбуди в 6 вечера", 18, TimeParse.clock("разбуди меня в 6 вечера")?.hour)
    check("будильник на 7", "07:00", TimeParse.clock("будильник на 7")?.human)
    check("таймер — не будильник", null, TimeParse.clock("таймер на 5 минут"))
    check("через пять минут", 300, TimeParse.duration("через пять минут")?.seconds)
    check("через час без цифры", 3600, TimeParse.duration("через час")?.seconds)
    check("через полчаса", 1800, TimeParse.duration("через полчаса")?.seconds)
    check("двадцать пять минут", 1500, TimeParse.duration("таймер на двадцать пять минут")?.seconds)
    check("календарь через 40 дней — не таймер", null, TimeParse.duration("какая дата будет через 40 дней"))
    check("засеки 10 секунд", 10, TimeParse.duration("засеки 10 секунд")?.seconds)
    check("разбуди в шесть вечера", 18, TimeParse.clock("разбуди меня в шесть вечера")?.hour)
    check("напомни через пять минут — задержка", 300_000L,
        TimeParse.reminder("напомни через пять минут выключить духовку")?.delayMs)
    check("напомни через пять минут — текст", "выключить духовку",
        TimeParse.reminder("напомни через пять минут выключить духовку")?.text)
    check("напомни без текста всё равно ставится", 300_000L,
        TimeParse.reminder("напомни через 5 минут")?.delayMs)
    check("напомни в 18:30", "18:30",
        TimeParse.reminder("напомни в 18:30 позвонить маме")?.clock?.human)
    check("напомни в семь вечера", 19,
        TimeParse.reminder("напомни в семь вечера")?.clock?.hour)
    check("foldNumbers пять", true, TimeParse.foldNumbers("через пять минут").contains("5"))

    println("== Stopwatch ==")
    check("запусти секундомер", Stopwatch.Cmd.START, Stopwatch.parse("запусти секундомер"))
    check("останови секундомер", Stopwatch.Cmd.STOP, Stopwatch.parse("останови секундомер"))
    check("сбрось секундомер", Stopwatch.Cmd.RESET, Stopwatch.parse("сбрось секундомер"))
    check("сколько на секундомере", Stopwatch.Cmd.STATUS, Stopwatch.parse("сколько на секундомере"))
    check("просто секундомер — статус", Stopwatch.Cmd.STATUS, Stopwatch.parse("секундомер"))
    check("засеки время — старт", Stopwatch.Cmd.START, Stopwatch.parse("засеки время"))
    check("засеки 5 минут — не секундомер", null, Stopwatch.parse("засеки 5 минут"))
    check("фонарик — не секундомер", null, Stopwatch.parse("включи фонарик"))
    check("формат 1:05", "1:05", Stopwatch.format(65_000))
    check("формат часов", "1:02:03", Stopwatch.format(((1 * 3600) + (2 * 60) + 3) * 1000L))
    check("elapsed идёт", 8_000L, Stopwatch.elapsed(true, 1_000L, 5_000L, 4_000L))
    check("elapsed пауза", 5_000L, Stopwatch.elapsed(false, 1_000L, 5_000L, 9_000L))
    check("spoken 65 сек", "1 мин. 5 сек.", Stopwatch.spoken(65_000))

    println("== Timezones ==")
    check("лондон (падеж)", "Europe/London", Timezones.find("лондоне"))
    check("питер с пробелом", "Europe/Moscow", Timezones.find("санкт петербурге"))
    check("нью-йорк с дефисом", "America/New_York", Timezones.find("нью-йорк"))
    check("алматы", "Asia/Almaty", Timezones.find("алматы"))
    check("неизвестный город", null, Timezones.find("марсианске"))

    println("== Units ==")
    check("5 км в милях", "5 км — это 3,1069 миль.", Units.convert("5 км в милях"))
    check("сколько метров в 5 километрах", "5 км — это 5000 м.", Units.convert("сколько метров в 5 километрах"))
    check("70 кг в фунтах", "70 кг — это 154,3237 фунтов.", Units.convert("70 кг в фунтах"))
    check("180 см в дюймах", "180 см — это 70,8661 дюймов.", Units.convert("180 см в дюймах"))
    check("2 гб в мб", "2 ГБ — это 2048 МБ.", Units.convert("2 гб в мб"))
    check("100 фаренгейта в цельсиях", "100 °F — это 37,7778 °C.",
        Units.convert("100 градусов фаренгейта в цельсиях"))
    check("0 кельвинов в цельсиях", "0 K — это -273,15 °C.", Units.convert("0 кельвинов в цельсиях"))
    check("3 дня в часах", "3 дн. — это 72 ч.", Units.convert("3 дня в часах"))
    check("100 км/ч в м/с", "100 км/ч — это 27,7778 м/с.", Units.convert("100 км в час в м/с"))
    check("1 гектар в акрах", "1 га — это 2,4711 акров.", Units.convert("1 гектар в акрах"))
    check("2 литра в галлонах", "2 л — это 0,5283 галлонов.", Units.convert("2 литра в галлонах"))
    check("5 фунтов в килограммах", "5 фунтов — это 2,268 кг.", Units.convert("5 фунтов в килограммах"))
    check("6 соток в м2", "6 соток — это 600 м².", Units.convert("6 соток в квадратных метрах"))
    check("100 по фаренгейту", "100 °F — это 37,7778 °C.", Units.temperatureOnly("100 по фаренгейту"))
    check("не конвертация (привет)", null, Units.convert("привет джарвис"))
    check("не конвертация (ютуб)", null, Units.convert("открой ютуб"))
    check("не конвертация (время в лондоне)", null, Units.convert("время в лондоне"))
    check("не конвертация (громкость)", null, Units.convert("громкость 40 процентов"))
    check("разные категории", null, Units.convert("5 км в килограммах"))

    println("== LifeCalc ==")
    check("ИМТ", "ИМТ 24,6914 — это норма. Нормальный вес для вашего роста: 59,94–80,676 кг.",
        LifeCalc.ask("мой вес 80 рост 180"))
    check("чаевые", "Чаевые 10% от 3500 — это 350. Итого 3850.",
        LifeCalc.ask("чаевые 10 процентов от 3500"))
    check("чаевые по умолчанию", "Чаевые 10% от 5000 — это 500. Итого 5500.",
        LifeCalc.ask("сколько чаевых от 5000"))
    check("скидка", "Со скидкой 20% — 4000, экономия 1000.", LifeCalc.ask("скидка 20 процентов с 5000"))
    check("разделить счёт", "На каждого из 3 — 3000.", LifeCalc.ask("раздели 9000 на троих"))
    check("разделить на людей", "На каждого из 4 — 2500.", LifeCalc.ask("раздели 10000 на 4 человек"))
    check("обычное деление — не счёт", null, LifeCalc.ask("раздели 100 на 4"))
    check("площадь круга", "Площадь круга — 78,5398 (радиус 5).", LifeCalc.ask("площадь круга радиус 5"))
    check("площадь комнаты", "Площадь — 12 м², периметр — 14 м.", LifeCalc.ask("площадь комнаты 3 на 4"))
    check("среднее", "Среднее из 3 чисел — 5.", LifeCalc.ask("среднее 4 5 6"))
    check("факториал", "Факториал 5 — 120.", LifeCalc.ask("факториал 5"))
    check("нод", "НОД(12, 18) = 6.", LifeCalc.ask("нод 12 и 18"))
    check("нок", "НОК(4, 6) = 12.", LifeCalc.ask("нок 4 и 6"))
    check("римскими", "1994 римскими — MCMXCIV.", LifeCalc.ask("1994 римскими"))
    check("из римского", "MCMXCIV — это 1994.", LifeCalc.ask("сколько будет MCMXCIV"))
    check("на сколько процентов", "120 больше 100 на 20%.",
        LifeCalc.ask("на сколько процентов 120 больше 100"))
    check("знак зодиака", "Знак зодиака — Телец.", LifeCalc.ask("какой знак зодиака 5 мая"))
    check("знак зодиака 1 января", "Знак зодиака — Козерог.", LifeCalc.ask("какой знак зодиака 1 января"))
    check("норма воды", "При весе 80 кг стоит пить около 2,64 литра воды в день — это 11 стаканов.",
        LifeCalc.ask("сколько воды пить при весе 80"))
    check("не бытовой расчёт", null, LifeCalc.ask("сколько будет 2 плюс 2"))

    println("== DateFacts ==")
    val now = Calendar.getInstance().apply {
        clear(); set(2026, Calendar.SEPTEMBER, 7, 12, 0, 0)
    }.timeInMillis
    check("месяц по падежу (мая)", 4, DateFacts.monthIndex("мая"))
    check("месяц по падежу (марта)", 2, DateFacts.monthIndex("марта"))
    check("месяц по падежу (декабре)", 11, DateFacts.monthIndex("декабре"))
    check("не месяц (минут)", null, DateFacts.monthIndex("минут"))
    check("дней до 31 декабря", "До 31 декабря — 115 дн., сэр.", DateFacts.ask("сколько дней до 31 декабря", now))
    check("дней между датами", "Между этими датами 19 дн., сэр.",
        DateFacts.ask("сколько дней между 1 мая и 20 мая", now))
    check("день недели 2030", "1 января 2030 — это вторник, сэр.",
        DateFacts.ask("какой день недели 1 января 2030", now))
    check("високосный", "2028 — високосный, в нём 366 дней.", DateFacts.ask("високосный ли 2028 год", now))
    check("не високосный", "2027 — не високосный, в нём 365 дней.", DateFacts.ask("високосный ли 2027 год", now))
    check("дней в феврале", "В феврале 2026 года 28 дн., сэр.", DateFacts.ask("сколько дней в феврале", now))
    check("секунд в сутках", "В сутках 86400 секунд, сэр.", DateFacts.ask("сколько секунд в сутках", now))
    check("возраст в днях", "С этой даты прошло 13274 дн. — примерно 36,3422 года.",
        DateFacts.ask("сколько мне дней если я родился 5 мая 1990", now))
    check("30 лет в днях", "30 лет — это примерно 10957 дн., сэр.",
        DateFacts.ask("мне 30 лет сколько это дней", now))
    check("до конца года", "До конца года — 115 дн., сэр.", DateFacts.ask("сколько дней до конца года", now))
    check("не календарь", null, DateFacts.ask("привет джарвис", now))
    check("через 40 дней", true, DateFacts.ask("какая дата будет через 40 дней", now)?.contains("17 октября 2026"))
    check("завтра", true, DateFacts.ask("какое число завтра", now)?.contains("8 сентября 2026"))

    println("== TextTools ==")
    check("сколько слов", "В этой фразе 3 слова.", TextTools.ask("сколько слов в тексте раз два три"))
    check("сколько букв", "Всего символов: 6, из них букв: 6.", TextTools.ask("сколько букв в фразе привет"))
    check("переверни фразу", "«ирт авд зар»", TextTools.ask("переверни фразу раз два три"))
    check("переверни слово", "«тевирп»", TextTools.ask("переверни слово привет"))
    check("заглавными", "«ПРИВЕТ МИР»", TextTools.ask("заглавными привет мир"))
    check("морзе", "... --- ... /", TextTools.ask("морзе сос"))
    check("транслит", "«privet»", TextTools.ask("транслит привет"))
    check("порядок слов", "«три два раз»", TextTools.ask("поменяй порядок слов раз два три"))
    check("повтори за мной", "Привет мир.", TextTools.ask("повтори за мной привет мир"))
    check("не текст", null, TextTools.ask("включи фонарик"))
    check("склонение 1", "пункт", TextTools.plural(1, "пункт", "пункта", "пунктов"))
    check("склонение 3", "пункта", TextTools.plural(3, "пункт", "пункта", "пунктов"))
    check("склонение 5", "пунктов", TextTools.plural(5, "пункт", "пункта", "пунктов"))
    check("склонение 11", "пунктов", TextTools.plural(11, "пункт", "пункта", "пунктов"))
    check("склонение 21", "пункт", TextTools.plural(21, "пункт", "пункта", "пунктов"))

    println("== Randoms ==")
    check("выбор из «между … и …»", listOf("чаем", "кофе"), Randoms.options("выбери между чаем и кофе"))
    check("выбор из списка", listOf("чай", "кофе", "сок"), Randoms.options("выбери из: чай, кофе, сок"))
    check("монетка", true, Randoms.ask("подбрось монетку", Random(42)) in listOf("Орёл, сэр.", "Решка, сэр."))
    check("кубик", true, Randoms.ask("кинь кубик", Random(7))?.startsWith("Выпало "))
    check("три кубика", true,
        Regex("^Выпало: \\d \\+ \\d \\+ \\d = \\d+\\.$").matches(Randoms.ask("брось 3 кубика", Random(7)) ?: ""))
    check("случайное число", true,
        Regex("^Ваше число: \\d+\\.$").matches(Randoms.ask("случайное число от 1 до 100", Random(3)) ?: ""))
    check("да или нет", true, Randoms.ask("да или нет", Random(1)) in listOf("Да, сэр.", "Нет, сэр."))
    check("загадка", true, Randoms.ask("загадай загадку", Random(2))?.endsWith("если сдаётесь."))
    check("ответ на загадку", true, Randoms.ask("ответ на загадку", Random(2))?.startsWith("Ответ: "))
    check("пароль", true, Randoms.ask("придумай пароль на 8 символов", Random(5))?.length == "Пароль: ".length + 8)
    check("код", true, Regex("^Ваш код: \\d{6}\\.$").matches(Randoms.ask("случайный код из 6 цифр", Random(9)) ?: ""))
    check("анекдот", true, (Randoms.ask("расскажи анекдот", Random(11))?.length ?: 0) > 10)
    check("не развлечение", null, Randoms.ask("включи фонарик", Random(11)))

    println("== Провайдеры ИИ ==")
    check("по умолчанию — Gemini", "gemini", Providers.byId(null).id)
    check("неизвестный id — Gemini", "gemini", Providers.byId("такого-нет").id)
    check("Groq — формат OpenAI", Providers.Api.OPENAI, Providers.byId("groq").api)
    check("Claude — свой формат", Providers.Api.ANTHROPIC, Providers.byId("anthropic").api)
    check("Ollama — без ключа", true, Providers.byId("ollama").keyOptional)
    check("Ollama — локальный адрес", "http://127.0.0.1:11434/v1", Providers.byId("ollama").baseUrl)
    check("индекс найденного", Providers.ALL.indexOfFirst { it.id == "deepseek" }, Providers.indexOf("deepseek"))
    check("индекс неизвестного — 0", 0, Providers.indexOf("хм"))
    check("id уникальны", Providers.ALL.size, Providers.ALL.map { it.id }.distinct().size)
    check("имена уникальны", Providers.ALL.size, Providers.names().distinct().size)
    check("у всех есть адрес", true, Providers.ALL.all { it.baseUrl.startsWith("http") })
    check("источник ключа неизвестен только у своего сервера", listOf("custom"),
        Providers.ALL.filter { !it.keyOptional && it.keyUrl.isBlank() }.map { it.id })
    check("модель по умолчанию", "deepseek-chat", Providers.byId("deepseek").defaultModel)
    check("у своего сервера моделей нет", "", Providers.byId("custom").defaultModel)

    println("== Личность ==")
    check("системный промпт — про Джарвиса", true, Persona.SYSTEM_PROMPT.contains("Джарвис"))
    check("системный промпт — по-русски", true, Persona.SYSTEM_PROMPT.contains("по-русски"))
    check("промпт запрещает Markdown", true, Persona.SYSTEM_PROMPT.contains("Markdown"))
    check("промпт описывает интонацию по тексту, без меток", true,
        Persona.SYSTEM_PROMPT.contains("читает ответ с интонацией"))
    check("промпт просит тихий поиск", true, Persona.SYSTEM_PROMPT.contains("[поиск]"))
    check("промпт предлагает произнести голосовую команду", true,
        Persona.SYSTEM_PROMPT.contains("предложи произнести команду"))
    check("промпт больше не говорит, что время неизвестно", false,
        Persona.SYSTEM_PROMPT.contains("время ты не знаешь"))
    check("live подставляет часы телефона", true,
        Persona.live(0L).contains("Сейчас на телефоне владельца"))
    check("live содержит HH:mm", true,
        Regex("\\d{2}:\\d{2}").containsMatchIn(Persona.live(0L)))

    println("== Запросы к модели ==")
    check("экранирование кавычки", "\"он сказал \\\"привет\\\"\"", LlmRequests.json("он сказал \"привет\""))
    check("экранирование переноса", "\"а\\nб\"", LlmRequests.json("а\nб"))
    check("экранирование слэша", "\"c:\\\\temp\"", LlmRequests.json("c:\\temp"))
    check("кириллица без \\u", "\"привет, сэр\"", LlmRequests.json("привет, сэр"))
    check("табуляция", "\"а\\tб\"", LlmRequests.json("а\tб"))

    check("адрес Gemini", "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
        LlmRequests.geminiUrl("https://generativelanguage.googleapis.com", "gemini-2.5-flash"))
    check("адрес Gemini со слэшем на конце",
        "https://api.example.com/v1beta/models/m1:generateContent",
        LlmRequests.geminiUrl("https://api.example.com/", " m1 "))
    check("адрес OpenAI", "https://api.openai.com/v1/chat/completions",
        LlmRequests.openAiUrl("https://api.openai.com/v1/"))
    check("адрес Anthropic", "https://api.anthropic.com/v1/messages",
        LlmRequests.anthropicUrl("https://api.anthropic.com/v1"))

    val hist = listOf(true to "привет", false to "здравствуй, сэр")
    check("тело OpenAI",
        "{\"model\":\"gpt-4o-mini\",\"messages\":[{\"role\":\"system\",\"content\":\"Ты — Джарвис\"}," +
            "{\"role\":\"user\",\"content\":\"привет\"},{\"role\":\"assistant\",\"content\":\"здравствуй, сэр\"}," +
            "{\"role\":\"user\",\"content\":\"как дела?\"}],\"temperature\":0.7,\"max_tokens\":10}",
        LlmRequests.openAiBody("gpt-4o-mini", "Ты — Джарвис", hist, "как дела?", 10))
    check("тело Anthropic",
        "{\"model\":\"claude-sonnet-4-5\",\"max_tokens\":10,\"temperature\":0.7," +
            "\"system\":\"Ты — Джарвис\",\"messages\":[{\"role\":\"user\",\"content\":\"привет\"}," +
            "{\"role\":\"assistant\",\"content\":\"здравствуй, сэр\"},{\"role\":\"user\",\"content\":\"как дела?\"}]}",
        LlmRequests.anthropicBody("claude-sonnet-4-5", "Ты — Джарвис", hist, "как дела?", 10))
    check("тело Gemini",
        "{\"systemInstruction\":{\"parts\":[{\"text\":\"Ты — Джарвис\"}]},\"contents\":[" +
            "{\"role\":\"user\",\"parts\":[{\"text\":\"привет\"}]}," +
            "{\"role\":\"model\",\"parts\":[{\"text\":\"здравствуй, сэр\"}]}," +
            "{\"role\":\"user\",\"parts\":[{\"text\":\"как дела?\"}]}" +
            "],\"generationConfig\":{\"temperature\":0.7,\"maxOutputTokens\":10}}",
        LlmRequests.geminiBody("Ты — Джарвис", hist, "как дела?", 10))

    val long = (1..30).map { (it % 2 == 1) to "реплика $it" }
    check("история OpenAI ограничена", 14,
        LlmRequests.openAiBody("m", "s", long, "вопрос").split("\"content\"").size - 1)
    check("история Anthropic ограничена", 13,
        LlmRequests.anthropicBody("m", "s", long, "вопрос").split("\"content\"").size - 1)
    check("история Gemini ограничена", 14,
        LlmRequests.geminiBody("s", long, "вопрос").split("\"parts\"").size - 1)
    check("последняя реплика — от пользователя", true,
        LlmRequests.openAiBody("m", "s", long, "вопрос").endsWith(
            "{\"role\":\"user\",\"content\":\"вопрос\"}],\"temperature\":0.7,\"max_tokens\":600}"))


    // =========================================================== голос Джарвиса
    println("== Голос ==")
    check("профиль по умолчанию", "jarvis", VoiceProfile.byId(null).id)
    check("профиль джарвиса ниже обычного", true, VoiceProfile.byId("jarvis").pitch < 1f)
    check("неизвестный профиль → джарвис", "jarvis", VoiceProfile.byId("нет такого").id)
    check("профилей пять", 5, VoiceProfile.ALL.size)
    check("границы тона снизу", VoiceProfile.PITCH_MIN, VoiceProfile.clampPitch(0.1f))
    check("границы тона сверху", VoiceProfile.PITCH_MAX, VoiceProfile.clampPitch(9f))
    check("границы скорости", VoiceProfile.RATE_MAX, VoiceProfile.clampRate(5f))

    check("мужской голос по имени", true, VoiceProfile.looksMasculine("ru-ru-x-rum-local"))
    check("женский голос по имени", true, VoiceProfile.looksFeminine("ru-RU-Standard-A#female_1"))
    check("женский не считается мужским", false, VoiceProfile.looksMasculine("ru-ru-x-female-local"))

    val voices = listOf(
        VoiceProfile.VoiceInfo("ru-ru-x-ruf-local", "ru_RU", 400, false),
        VoiceProfile.VoiceInfo("ru-ru-x-rum-local", "ru_RU", 400, false),
        VoiceProfile.VoiceInfo("en-us-x-sfg-local", "en_US", 500, false)
    )
    check("для Джарвиса выбираем мужской", "ru-ru-x-rum-local",
        VoiceProfile.bestVoice(voices, VoiceProfile.byId("jarvis")))
    check("для Пятницы выбираем женский", "ru-ru-x-ruf-local",
        VoiceProfile.bestVoice(voices, VoiceProfile.byId("friday")))
    check("английский голос не годится", true,
        VoiceProfile.scoreVoice("en-us-x-sfg-local", "en_US", 500, false,
            VoiceProfile.byId("jarvis")) < -100)
    check("офлайн-голос лучше сетевого", true,
        VoiceProfile.scoreVoice("ru-ru-x-rum-local", "ru_RU", 300, false, VoiceProfile.byId("jarvis")) >
            VoiceProfile.scoreVoice("ru-ru-x-rum-network", "ru_RU", 300, true, VoiceProfile.byId("jarvis")))

    fun voiceCmd(s: String): String = when (val c = VoiceProfile.parse(s)) {
        null -> "нет"
        is VoiceProfile.Cmd.Set -> "профиль:${c.id}"
        is VoiceProfile.Cmd.Pitch -> if (c.delta < 0) "тон:ниже" else "тон:выше"
        is VoiceProfile.Cmd.Rate -> if (c.delta < 0) "темп:медленнее" else "темп:быстрее"
        VoiceProfile.Cmd.Reset -> "сброс"
        VoiceProfile.Cmd.Test -> "проверка"
        VoiceProfile.Cmd.Info -> "инфо"
        VoiceProfile.Cmd.Settings -> "настройки"
    }
    check("голос джарвиса", "профиль:jarvis", voiceCmd("включи голос джарвиса"))
    check("голос брони", "профиль:stark", voiceCmd("голос брони"))
    check("деловой голос", "профиль:agent", voiceCmd("деловой голос"))
    check("женский голос", "профиль:friday", voiceCmd("женский голос"))
    check("обычный голос", "профиль:classic", voiceCmd("обычный голос"))
    check("говори ниже", "тон:ниже", voiceCmd("говори ниже"))
    check("говори быстрее", "темп:быстрее", voiceCmd("говори быстрее"))
    check("говори медленнее", "темп:медленнее", voiceCmd("говори медленнее"))
    check("сброс голоса", "сброс", voiceCmd("сбрось голос"))
    check("проверь голос", "проверка", voiceCmd("проверь голос"))
    check("какой у тебя голос", "инфо", voiceCmd("какой у тебя голос"))
    check("настройки голоса", "настройки", voiceCmd("смени голос"))
    check("не про голос", "нет", voiceCmd("включи фонарик"))
    check("громче — это громкость, не голос", "нет", voiceCmd("сделай громче"))

    // ============================================== поиск, Клод и презентации
    println("== Поиск и презентации ==")
    fun plan(s: String): String {
        val p = ResearchPlan.parse(s) ?: return "нет"
        return "${p.kind}|${p.topic}|${p.slides}|${p.viaClaudeApp}"
    }
    check("поищи инфу и презентация", "PRESENTATION|квантовые компьютеры|8|false",
        plan("поищи инфу про квантовые компьютеры и сделай презентацию"))
    check("сделай презентацию на 12 слайдов", "PRESENTATION|марс|12|false",
        plan("сделай презентацию про марс на 12 слайдов"))
    check("доклад", "PRESENTATION|нейросети в медицине|8|false",
        plan("подготовь доклад о нейросетях в медицине").replace("нейросетях в медицине", "нейросети в медицине"))
    check("поиск без презентации", "RESEARCH|рынок кофе в казахстане|8|false",
        plan("поищи информацию про рынок кофе в казахстане"))
    check("презентация через клод", true,
        (ResearchPlan.parse("сделай презентацию про марс через клод")?.viaClaudeApp) == true)
    check("вопрос клоду", "CLAUDE|как настроить роутер|8|false",
        plan("спроси у клода как настроить роутер"))
    check("открой презентацию", "OPEN_LAST||8|false", plan("открой презентацию"))
    check("обычный поиск не трогаем", "нет", plan("найди пиццу"))
    check("команда телефона не трогается", "нет", plan("включи фонарик"))
    check("погода не трогается", "нет", plan("какая погода в алматы"))

    check("число слайдов по умолчанию", 8, ResearchPlan.slidesCount("сделай презентацию про марс"))
    check("число слайдов из фразы", 15, ResearchPlan.slidesCount("презентация на 15 слайдов"))
    check("слайдов не больше максимума", ResearchPlan.MAX_SLIDES,
        ResearchPlan.slidesCount("презентация на 90 слайдов"))
    check("тема без мусора", "искусственный интеллект",
        ResearchPlan.cleanTopic("поищи мне инфу про искусственный интеллект и сделай презентацию"))
    check("тема без хвоста про слайды", "древний рим",
        ResearchPlan.cleanTopic("сделай презентацию про древний рим на 10 слайдов"))
    check("запросов к поиску три", 3, ResearchPlan.searchQueries("марс").size)
    check("в промпте есть тема и формат", true,
        ResearchPlan.deckPrompt("марс", "выжимка", 7).contains("СЛАЙД:") &&
            ResearchPlan.deckPrompt("марс", "выжимка", 7).contains("марс"))
    check("сообщение для приложения Клода", true,
        ResearchPlan.claudeAppMessage("марс", "выжимка", 7, true).contains("презентацию на 7 слайдов"))

    // ------------------------------------------------------------- слайды
    val modelAnswer = """
        ЗАГОЛОВОК: Квантовые компьютеры
        ПОДЗАГОЛОВОК: Что это и зачем нужно
        СЛАЙД: Что это такое
        - Считают на кубитах, а не на битах
        - Кубит хранит суперпозицию состояний
        ЗАМЕТКА: Начните с бытовой аналогии.
        СЛАЙД: Где применяют
        - Химия и материалы
        - Криптография
        - Логистика
        ИТОГ: Технология молодая, но уже меняет расчёты.
    """.trimIndent()
    val deck = Deck.parse("квантовые компьютеры", modelAnswer,
        listOf(Deck.Source("Википедия", "https://ru.wikipedia.org/wiki/Тест")))
    check("слайдов разобрано", 2, deck.slides.size)
    check("заголовок презентации", "Квантовые компьютеры", deck.title)
    check("подзаголовок", "Что это и зачем нужно", deck.subtitle)
    check("название первого слайда", "Что это такое", deck.slides[0].title)
    check("пунктов на первом слайде", 2, deck.slides[0].bullets.size)
    check("заметка докладчику", "Начните с бытовой аналогии.", deck.slides[0].note)
    check("пунктов на втором слайде", 3, deck.slides[1].bullets.size)
    check("итог", "Технология молодая, но уже меняет расчёты.", deck.summary)
    check("презентация валидна", true, deck.ok)

    val markdownDeck = Deck.parse("тест", "## Первый слайд\n* пункт один\n* пункт два\n## Второй\n- ещё пункт")
    check("markdown-формат тоже понимаем", 2, markdownDeck.slides.size)
    check("звёздочки как пункты", 2, markdownDeck.slides[0].bullets.size)

    val boldDeck = Deck.parse(
        "тест",
        "ЗАГОЛОВОК: Тест\n**Слайд 1: Первый**\n- пункт\n**Слайд 2:** Второй\n- ещё пункт"
    )
    check("жирные заголовки слайдов не роняют Regex", 2, boldDeck.slides.size)
    check("жирный заголовок внутри маркеров", "Первый", boldDeck.slides[0].title)
    check("жирным выделен только префикс", "Второй", boldDeck.slides[1].title)

    val html = Deck.html(deck)
    check("html самодостаточен", true, html.startsWith("<!DOCTYPE html>") && html.contains("</html>"))
    check("html содержит слайды", true, html.contains("Что это такое") && html.contains("Где применяют"))
    check("html экранирует опасное", "&lt;b&gt;x&lt;/b&gt;", Deck.esc("<b>x</b>"))
    check("markdown содержит источники", true, Deck.markdown(deck).contains("## Источники"))
    check("озвучка короткая и по делу", true,
        Deck.speech(deck).startsWith("Готово, сэр.") && Deck.speech(deck).contains("2 слайдов"))
    check("имя файла транслитом", "kvantovye-kompyutery", Deck.slug("Квантовые компьютеры"))
    check("имя файла без пустоты", "prezentaciya", Deck.slug("!!!"))

    // ------------------------------------------------------- разбор выдачи
    println("== Разбор поисковой выдачи ==")
    val wikiJson = """{"query":{"pages":{"42":{"pageid":42,"title":"Марс",
        "extract":"Марс — четвёртая планета от Солнца."}}}}""".trimIndent()
    val wiki = WebSearch.parseWikipedia(wikiJson)
    check("википедия: одна статья", 1, wiki.size)
    check("википедия: заголовок", "Марс", wiki[0].title)
    check("википедия: текст", true, wiki[0].snippet.startsWith("Марс — четвёртая"))
    check("википедия: ссылка", true, wiki[0].url.startsWith("https://ru.wikipedia.org/wiki/"))

    val duckJson = """{"Heading":"Mars","AbstractText":"Mars is the fourth planet.",
        "AbstractURL":"https://en.wikipedia.org/wiki/Mars","AbstractSource":"Wikipedia",
        "RelatedTopics":[{"FirstURL":"https://duckduckgo.com/Phobos","Text":"Phobos - moon of Mars"}]}""".trimIndent()
    val duck = WebSearch.parseDuckJson(duckJson)
    check("duckduckgo: справка + связанное", 2, duck.size)
    check("duckduckgo: заголовок", "Mars", duck[0].title)

    val duckHtml = """<div class="result"><a rel="nofollow" class="result__a"
        href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fmars&amp;rut=x">Марс &amp; спутники</a>
        <a class="result__snippet" href="#">Планета <b>Марс</b> и её спутники.</a></div>""".trimIndent()
    val hits = WebSearch.parseDuckHtml(duckHtml)
    check("html-выдача: одна находка", 1, hits.size)
    check("html-выдача: заголовок без тегов", "Марс & спутники", hits[0].title)
    check("html-выдача: настоящая ссылка", "https://example.com/mars", hits[0].url)
    check("html-выдача: домен как источник", "example.com", hits[0].source)
    check("html-выдача: описание", "Планета Марс и её спутники.", hits[0].snippet)

    check("редирект duckduckgo разворачивается", "https://ya.ru/x",
        WebSearch.realUrl("//duckduckgo.com/l/?uddg=https%3A%2F%2Fya.ru%2Fx&amp;rut=1"))
    check("html-сущности", "«тест» — да", WebSearch.unescapeHtml("&laquo;тест&raquo; &mdash; да"))
    check("теги вырезаются", "жирный текст", WebSearch.stripTags("<b>жирный</b>  текст"))
    check("json-экранирование", "строка\nдальше", WebSearch.jsonUnescape("строка\\nдальше"))

    val digest = WebSearch.digest("марс", hits, "8 сентября 2025")
    check("выжимка содержит тему", true, digest.contains("Тема запроса: марс"))
    check("выжимка содержит ссылку", true, digest.contains("https://example.com/mars"))
    check("выжимка ограничена по размеру", true, WebSearch.digest("t", hits, "", 40).length <= 200)

    val draft = WebSearch.draft("марс", listOf(
        WebSearch.Hit("Марс", "Марс — четвёртая планета Солнечной системы и вторая по малости. " +
            "Атмосфера очень разрежена и состоит в основном из углекислого газа.",
            "https://ru.wikipedia.org/wiki/Марс", "Википедия"),
        WebSearch.Hit("Миссии", "К Марсу отправлено более сорока аппаратов разных стран мира. " +
            "Успешными оказались меньше половины запусков за всю историю.",
            "https://example.com/missions", "example.com")
    ))
    check("черновик собирается без модели", true, draft.ok)
    check("в черновике есть источники", 2, draft.sources.size)

    println("== Непрерывный диалог ==")
    check("включи непрерывный диалог", true, AssistantModes.dialogRequest("включи непрерывный диалог"))
    check("выключи непрерывный диалог", false, AssistantModes.dialogRequest("выключи непрерывный диалог"))
    check("вопрос о состоянии — не приказ", null,
        AssistantModes.dialogRequest("непрерывный диалог включен?"))
    check("не про диалог", null, AssistantModes.dialogRequest("расскажи анекдот"))
    check("говорить подряд — про диалог", true,
        AssistantModes.dialogRequest("включи говорить подряд"))
    check("после ответа слушай без джарвис", true,
        AssistantModes.dialogRequest("после ответа продолжай слушать без джарвис"))

    println("== Автоответчик: разбор команд ==")
    check("включи автоответ", AssistantModes.AutoReplyCommand.ON,
        AssistantModes.autoReplyCommand("включи автоответ"))
    check("выключи автоответ", AssistantModes.AutoReplyCommand.OFF,
        AssistantModes.autoReplyCommand("выключи автоответ"))
    check("выключи автоответчик", AssistantModes.AutoReplyCommand.OFF,
        AssistantModes.autoReplyCommand("выключи автоответчик"))
    check("статус-вопрос", AssistantModes.AutoReplyCommand.STATUS,
        AssistantModes.autoReplyCommand("автоответчик работает?"))
    check("что такое автоответчик — статус", AssistantModes.AutoReplyCommand.STATUS,
        AssistantModes.autoReplyCommand("что такое автоответчик"))
    check("отвечай за меня — включить", AssistantModes.AutoReplyCommand.ON,
        AssistantModes.autoReplyCommand("отвечай за меня в мессенджерах"))
    check("добавь правило", AssistantModes.AutoReplyCommand.RULES_ADD,
        AssistantModes.autoReplyCommand("добавь правило: если зовут гулять — отвечай, что я занят"))
    check("какие правила", AssistantModes.AutoReplyCommand.RULES_SHOW,
        AssistantModes.autoReplyCommand("какие правила автоответа"))
    check("очисти правила", AssistantModes.AutoReplyCommand.RULES_CLEAR,
        AssistantModes.autoReplyCommand("очисти правила автоответа"))
    check("не про автоответ (погода)", null,
        AssistantModes.autoReplyCommand("какая погода"))
    check("не про автоответ (правила без слова)", null,
        AssistantModes.autoReplyCommand("покажи правила"))
    check("проверь автоответчик — диагностика", AssistantModes.AutoReplyCommand.DIAG,
        AssistantModes.autoReplyCommand("проверь автоответчик"))
    check("почему не работает — диагностика", AssistantModes.AutoReplyCommand.DIAG,
        AssistantModes.autoReplyCommand("почему не работает автоответчик"))
    check("жалоба, что молчит — диагностика", AssistantModes.AutoReplyCommand.DIAG,
        AssistantModes.autoReplyCommand("автоответчик не срабатывает"))
    check("проверь мессенджеры — диагностика", AssistantModes.AutoReplyCommand.DIAG,
        AssistantModes.autoReplyCommand("проверь, почему автоответ не отвечает в вацапе"))
    check("статус «работает?» — не диагностика", AssistantModes.AutoReplyCommand.STATUS,
        AssistantModes.autoReplyCommand("автоответчик работает?"))

    println("== Автоответчик: правила и мессенджеры ==")
    check("правило после двоеточия", "если зовут гулять — отвечай, что я занят",
        AssistantModes.autoRuleText("добавь правило: если зовут гулять — отвечай, что я занят"))
    check("правило после тире", "не отвечай маме после 22 часов",
        AssistantModes.autoRuleText("добавь правило автоответа — не отвечай маме после 22 часов"))
    check("правило без знака", "не соглашайся на встречи",
        AssistantModes.autoRuleText("запомни правило не соглашайся на встречи"))
    check("whatsapp в списке", "WhatsApp", AutoReplyLogic.messengerLabel("com.whatsapp"))
    check("telegram в списке", "Telegram", AutoReplyLogic.messengerLabel("org.telegram.messenger"))
    check("посторонний пакет", null, AutoReplyLogic.messengerLabel("com.example.app"))
    check("контакт «Мама» найден", true,
        AutoReplyLogic.isKnownPerson("Мама", listOf("Мама (дом)", "Папа")))
    check("номер — личный чат", true,
        AutoReplyLogic.isKnownPerson("+7 912 345-67-89", emptyList()))
    check("группа не совпадает с контактами", false,
        AutoReplyLogic.isKnownPerson("Семья и друзья", listOf("Мама")))
    check("служебный мусор пропускаем", true,
        AutoReplyLogic.shouldSkip("Мама", "🔒 Сообщения защищены сквозным шифрованием."))
    check("обычный вопрос не мусор", false, AutoReplyLogic.shouldSkip("Мама", "ты где?"))
    check("вопрос «где ты» распознан", true, AutoReplyLogic.asksLocation("мама пишет: ты где?"))
    check("не-вопрос про место", false, AutoReplyLogic.asksLocation("пришли документы"))

    println("== Автоответчик: ответ модели и лимиты ==")
    check("json-ответ разобран", "Я скоро буду дома",
        AutoReplyLogic.parseReply("{\"reply\": \"Я скоро буду дома\"}"))
    check("json с пустым ответом", "", AutoReplyLogic.parseReply("{\"reply\": \"\"}"))
    check("json в код-блоке", "нет", AutoReplyLogic.parseReply("```json\n{\"reply\": \"нет\"}\n```"))
    check("ответ без json", "Конечно", AutoReplyLogic.parseReply("Конечно"))
    check("экранированные кавычки в ответе", "он сказал \"ок\"",
        AutoReplyLogic.parseReply("{\"reply\": \"он сказал \\\"ок\\\"\"}"))
    check("отбивка мусора после json", "", AutoReplyLogic.parseReply("Подумаю. {\"reply\": \"\"} Надеюсь помог"))
    check("чистка ответа убирает переносы", "да конечно",
        AutoReplyLogic.cleanReply("да\n  конечно  "))
    val prompt = AutoReplyLogic.decisionPrompt(
        "Мама", listOf("ты дома?"), "если зовут гулять — говори, что занят",
        "Местоположение владельца: Астана", "8 сентября 2025")
    check("промпт знает собеседника", true, prompt.contains("Мама"))
    check("промпт знает правила", true, prompt.contains("говори, что занят"))
    check("промпт знает геолокацию", true, prompt.contains("Астана"))
    check("промпт требует json", true, prompt.contains("\"reply\""))
    val nowMs = System.currentTimeMillis()
    check("лимит: пусто можно", true, AutoReplyLogic.allowed(emptyList(), nowMs))
    check("лимит: 3 из 4 можно", true,
        AutoReplyLogic.allowed(listOf(nowMs - 10_000, nowMs - 20_000, nowMs - 30_000), nowMs))
    check("лимит: 4 из 4 нельзя", false,
        AutoReplyLogic.allowed(listOf(nowMs - 1_000, nowMs - 2_000, nowMs - 3_000, nowMs - 4_000), nowMs))
    check("лимит: старые не считаются", true,
        AutoReplyLogic.allowed(listOf(nowMs - 120_000, nowMs - 61_000), nowMs))

    println("== WhatsApp: разбор «напиши … в вацап» ==")
    fun wa(name: String, msg: ChatMedia.WaMsg?, expName: String, expBody: String) {
        check(name, expName, msg?.name)
        check(name + " (текст)", expBody, msg?.body)
    }
    check("это про вацап", true, ChatMedia.isWaPhrase("напиши маме в вацап: привет"))
    check("это про ватсап", true, ChatMedia.isWaPhrase("отправь в ватсап папе привет"))
    check("это про whatsapp", true, ChatMedia.isWaPhrase("напиши маме в whatsapp привет"))
    check("смс — не вацап", false, ChatMedia.isWaPhrase("напиши маме смс привет"))
    check("телеграм — не вацап", false, ChatMedia.isWaPhrase("напиши маме в телеграм привет"))
    wa("текст после двоеточия", ChatMedia.parseWa("напиши маме в вацап: я уже еду"), "маме", "я уже еду")
    wa("текст после «что»", ChatMedia.parseWa("напиши маме в вацап что я занят"), "маме", "я занят")
    wa("вацап перед именем", ChatMedia.parseWa("отправь в вацап папе что я люблю его"), "папе", "я люблю его")
    wa("текст сразу после имени", ChatMedia.parseWa("скажи маме в вацапе привет как дела"), "маме", "привет как дела")
    wa("по вацапу", ChatMedia.parseWa("напиши маме по вацапу: скоро буду"), "маме", "скоро буду")
    check("без текста — не разбор", null, ChatMedia.parseWa("напиши маме в вацап"))

    println("== YouTube и Spotify: чистый запрос ==")
    check("ютуб: песня", "shape of you", ChatMedia.youtubeQuery("включи песню shape of you на ютубе"))
    check("ютуб: видео после платформы", "как собрать стол",
        ChatMedia.youtubeQuery("включи на ютубе видео как собрать стол"))
    check("ютуб: клип", "despacito", ChatMedia.youtubeQuery("поставь клип despacito на ютубе"))
    check("ютуб: просто открыть", "", ChatMedia.youtubeQuery("включи ютуб"))
    check("не ютуб", null, ChatMedia.youtubeQuery("включи музыку"))
    check("спотифай: песня", "джаз", ChatMedia.spotifyQuery("включи джаз в спотифае"))
    check("спотифай: открыть", "", ChatMedia.spotifyQuery("открой спотифай"))
    check("спотифай: нет платформы", null, ChatMedia.spotifyQuery("включи песню на ютубе"))

    println("== WhatsApp: номер в международный вид ==")
    check("8 771 234-56-78", "77712345678", ChatMedia.phoneForWa("8 771 234-56-78"))
    check("+7 771 234 56 78", "77712345678", ChatMedia.phoneForWa("+7 771 234 56 78"))
    check("местный 10 цифр", "77712345678", ChatMedia.phoneForWa("7712345678"))
    check("сломанный номер", null, ChatMedia.phoneForWa("номер не найден"))
    check("пусто", null, ChatMedia.phoneForWa(""))

    println("== Пробуждение одной фразой ==")
    val splitPlain = WakeWords.split("Джарвис, включи фонарик")
    check("слово найдено", true, splitPlain.first)
    check("команда отделена", "включи фонарик", splitPlain.second)
    val splitMerged = WakeWords.split("джарвискоторый час")
    check("слипшееся слово", true, splitMerged.first)
    check("команда после слипшегося", "который час", splitMerged.second)
    check("только слово — пустая команда", "", WakeWords.split("Джарвис").second)
    check("без слова", false, WakeWords.split("включи музыку").first)
    check("слово в середине", "какая погода", WakeWords.split("слушай джарвис какая погода").second)
    check("цифры не теряются", "поставь будильник на 7 30",
        WakeWords.split("Джарвис, поставь будильник на 7 30").second)

    println("== Слово-триггер издалека ==")
    check("жарвис без 'д'", true, WakeWords.isWakeToken("жарвис"))
    check("джарвиз", true, WakeWords.isWakeToken("джарвиз"))
    check("джарвис с опечаткой", true, WakeWords.isWakeToken("джарвит"))
    check("укороченное джарвис", true, WakeWords.isWakeToken("джарвис"))
    check("джавис", true, WakeWords.isWakeToken("джавис"))
    check("джарбис", true, WakeWords.isWakeToken("джарбис"))
    check("латиница Jarvis", true, WakeWords.isWakeToken("Jarvis"))
    check("латиница с опечаткой", true, WakeWords.isWakeToken("Jarvys"))
    check("в кавычках и с запятой", true, WakeWords.isWakeToken("«Джарвис»,"))
    check("обычное слово — не триггер", false, WakeWords.isWakeToken("включи"))
    check("короткое созвучие — не триггер", false, WakeWords.isWakeToken("джем"))
    check("цифры — не триггер", false, WakeWords.isWakeToken("2026"))
    check("пустое — не триггер", false, WakeWords.isWakeToken("   "))
    check("распознано «жарвис» — это вызов", true, WakeWords.split("жарвис какая погода").first)
    check("команда после «жарвис»", "какая погода",
        WakeWords.split("жарвис какая погода").second)
    check("слипшееся с опечаткой", true, WakeWords.split("джарвизкоторый час").first)
    check("команда после слипшегося", "который час",
        WakeWords.split("джарвизкоторый час").second)
    check("в середине фразы", "включи свет", WakeWords.split("ну жарвис включи свет").second)
    check("обычная фраза не будит", false, WakeWords.split("включи свет в комнате").first)
    check("убираем имя из команды", "включи фонарик", WakeWords.trimWake("жарвис включи фонарик"))
    check("убираем латиницу", "включи фонарик", WakeWords.trimWake("Jarvis включи фонарик"))
    check("одна опечатка: расстояние 1", 1, WakeWords.distance("джарвит", "джарвис"))
    check("перестановка букв: расстояние 2", 2, WakeWords.distance("джарвис", "джварис"))

    println("== Быстрый отклик и слышимость ==")
    check("по умолчанию — баланс", Energy.Sensitivity.BALANCED, Energy.Sensitivity.DEFAULT)
    check("неизвестная чувствительность — баланс", Energy.Sensitivity.BALANCED,
        Energy.Sensitivity.byId(99))
    check("начеку: пауза короче", 900L,
        Energy.adjustWakeDelay(2_500L, Energy.Mode.BALANCED, Energy.Sensitivity.ALWAYS, false))
    check("начеку сразу после вызова", 250L,
        Energy.adjustWakeDelay(900L, Energy.Mode.BALANCED, Energy.Sensitivity.ALWAYS, true))
    check("баланс после вызова — слушаем почти сразу", 500L,
        Energy.adjustWakeDelay(2_500L, Energy.Mode.BALANCED, Energy.Sensitivity.BALANCED, true))
    check("баланс без вызова — как в профиле", 2_500L,
        Energy.adjustWakeDelay(2_500L, Energy.Mode.BALANCED, Energy.Sensitivity.BALANCED, false))
    check("экономия не даёт паузу меньше 3 с", 3_000L,
        Energy.adjustWakeDelay(2_500L, Energy.Mode.BALANCED, Energy.Sensitivity.ECONOMY, true))
    check("экономия не трогает отзывчивый режим", 150L,
        Energy.adjustWakeDelay(150L, Energy.Mode.RESPONSIVE, Energy.Sensitivity.ECONOMY, true))
    check("на зарядке экономить нечего", 150L,
        Energy.adjustWakeDelay(150L, Energy.Mode.BALANCED, Energy.Sensitivity.ECONOMY, false, true))
    check("в Doze пауза остаётся большой", 30_000L,
        Energy.adjustWakeDelay(30_000L, Energy.Mode.BALANCED, Energy.Sensitivity.ALWAYS, false,
            idle = true))
    check("в Doze после вызова — короче, но не мгновенно", 5_000L,
        Energy.adjustWakeDelay(30_000L, Energy.Mode.BALANCED, Energy.Sensitivity.ALWAYS, true,
            idle = true))
    check("в Doze экономный профиль не сокращает", 60_000L,
        Energy.adjustWakeDelay(60_000L, Energy.Mode.SAVER, Energy.Sensitivity.ECONOMY, true,
            idle = true))
    check("начеку: watchdog чаще", 12_000L,
        Energy.watchdogMs(Energy.Mode.BALANCED, false, false, Energy.Sensitivity.ALWAYS))
    check("8 минут — ещё начеку", true, Energy.RECENT_WAKE_MS > 8 * 60_000L)
    check("слышимость через профиль батареи", 500L,
        Energy.wakeRestartDelayMs(
            Energy.Mode.BALANCED, false, false, false, false, 80,
            Energy.Sensitivity.BALANCED, true
        ))
    check("экономия при погашенном экране — 3 с", 3_000L,
        Energy.wakeRestartDelayMs(
            Energy.Mode.BALANCED, false, false, false, false, 80,
            Energy.Sensitivity.ECONOMY, false
        ))
    check("начеку в экономном профиле — 900 мс", 900L,
        Energy.wakeRestartDelayMs(
            Energy.Mode.SAVER, false, false, false, false, 80,
            Energy.Sensitivity.ALWAYS, false
        ))

    println("== Поиск своих устройств после смены IP ==")
    check("домашний адрес приватный", true, LanScan.isPrivate("192.168.1.7"))
    check("10.x приватный", true, LanScan.isPrivate("10.0.0.5"))
    check("172.20 приватный", true, LanScan.isPrivate("172.20.3.4"))
    check("172.32 — публичный", false, LanScan.isPrivate("172.32.3.4"))
    check("внешний адрес не сканируем", false, LanScan.isPrivate("8.8.8.8"))
    check("мусор — не адрес", false, LanScan.isPrivate("не адрес"))
    val hosts = LanScan.hostsFor("192.168.1.7")
    check("в подсети 253 чужих адреса", 253, hosts.size)
    check("свой адрес не сканируем", false, hosts.contains("192.168.1.7"))
    check("сосед в списке", true, hosts.contains("192.168.1.8"))
    check("шлюз в списке", true, hosts.contains("192.168.1.1"))
    check("последний адрес в списке", true, hosts.contains("192.168.1.254"))
    check("сломанный IP — пусто", 0, LanScan.hostsFor("192.168.1").size)
    check("кандидаты не пустые при живой сети или пустые без неё", true,
        LanScan.candidates().all { LanScan.isPrivate(it) })

    println("== Энергопотребление ==")
    check("по умолчанию сбалансированный", Energy.Mode.BALANCED, Energy.Mode.DEFAULT)
    check("неизвестный режим — сбалансированный", Energy.Mode.BALANCED, Energy.Mode.byId(99))
    check("сбалансированный, экран включён", 300L,
        Energy.wakeRestartDelayMs(Energy.Mode.BALANCED, true, false, false))
    check("сбалансированный, экран выключен", 2_500L,
        Energy.wakeRestartDelayMs(Energy.Mode.BALANCED, false, false, false))
    check("на зарядке без пауз", 150L,
        Energy.wakeRestartDelayMs(Energy.Mode.BALANCED, false, true, false))
    check("системная экономия усиливает паузу", 5_000L,
        Energy.wakeRestartDelayMs(Energy.Mode.BALANCED, false, false, true))
    check("сбалансированный при низком заряде", 4_000L,
        Energy.wakeRestartDelayMs(Energy.Mode.BALANCED, false, false, false, false, 12))
    check("в Doze не дёргаем микрофон", 30_000L,
        Energy.wakeRestartDelayMs(Energy.Mode.BALANCED, false, false, false, true))
    check("в Doze экономный ждёт минуту", 60_000L,
        Energy.wakeRestartDelayMs(Energy.Mode.SAVER, false, false, false, true))
    check("Doze важнее зарядки", 150L,
        Energy.wakeRestartDelayMs(Energy.Mode.BALANCED, false, true, false, true))
    check("watchdog на зарядке частый", 12_000L,
        Energy.watchdogMs(Energy.Mode.BALANCED, false, true))
    check("watchdog при погашенном экране реже", 30_000L,
        Energy.watchdogMs(Energy.Mode.BALANCED, false, false))
    check("watchdog в экономном ещё реже", 45_000L,
        Energy.watchdogMs(Energy.Mode.SAVER, false, false))
    check("экономный режим", 6_000L,
        Energy.wakeRestartDelayMs(Energy.Mode.SAVER, false, false, false))
    check("экономный + системная экономия", 10_000L,
        Energy.wakeRestartDelayMs(Energy.Mode.SAVER, false, false, true))
    check("максимальная отзывчивость", 150L,
        Energy.wakeRestartDelayMs(Energy.Mode.RESPONSIVE, false, false, false))
    check("Wi-Fi backoff 1", 5 * 60_000L,
        Energy.wifiEmptyRetryMs(Energy.Mode.BALANCED, 1, false))
    check("Wi-Fi backoff 2", 10 * 60_000L,
        Energy.wifiEmptyRetryMs(Energy.Mode.BALANCED, 2, false))
    check("Wi-Fi backoff максимум", 30 * 60_000L,
        Energy.wifiEmptyRetryMs(Energy.Mode.BALANCED, 20, false))
    check("Wi-Fi в системной экономии", 30 * 60_000L,
        Energy.wifiEmptyRetryMs(Energy.Mode.BALANCED, 1, true))
    check("Wi-Fi нашёл сеть — ждёт Android", 15 * 60_000L,
        Energy.wifiFoundRetryMs(Energy.Mode.BALANCED, false))
    check("Wi-Fi ноль промахов ограничен первым", 5 * 60_000L,
        Energy.wifiEmptyRetryMs(Energy.Mode.BALANCED, 0, false))
    check("отзывчивый Wi-Fi начинает с двух минут", 2 * 60_000L,
        Energy.wifiEmptyRetryMs(Energy.Mode.RESPONSIVE, 1, false))
    check("отзывчивый Wi-Fi имеет верхнюю границу", 15 * 60_000L,
        Energy.wifiEmptyRetryMs(Energy.Mode.RESPONSIVE, 99, false))
    check("экономный Wi-Fi начинает с 10 минут", 10 * 60_000L,
        Energy.wifiEmptyRetryMs(Energy.Mode.SAVER, 1, false))
    check("экономный Wi-Fi имеет верхнюю границу", 60 * 60_000L,
        Energy.wifiEmptyRetryMs(Energy.Mode.SAVER, 99, false))
    check("отзывчивый Wi-Fi при системной экономии", 10 * 60_000L,
        Energy.wifiEmptyRetryMs(Energy.Mode.RESPONSIVE, 1, true))
    check("отзывчивый Wi-Fi после находки", 5 * 60_000L,
        Energy.wifiFoundRetryMs(Energy.Mode.RESPONSIVE, false))
    check("экономный Wi-Fi после находки", 30 * 60_000L,
        Energy.wifiFoundRetryMs(Energy.Mode.SAVER, false))
    check("экономный Wi-Fi после находки + power saver", 30 * 60_000L,
        Energy.wifiFoundRetryMs(Energy.Mode.SAVER, true))
    check("экономный Wi-Fi при системной экономии", 60 * 60_000L,
        Energy.wifiEmptyRetryMs(Energy.Mode.SAVER, 1, true))

    println("== Публичный Wi-Fi без пароля ==")
    check("открытая сеть", OpenWifiLogic.Security.OPEN,
        OpenWifiLogic.security("[ESS]"))
    check("WPA2-PSK защищена", OpenWifiLogic.Security.PROTECTED,
        OpenWifiLogic.security("[WPA2-PSK-CCMP][ESS]"))
    check("WPA3-SAE защищена", OpenWifiLogic.Security.PROTECTED,
        OpenWifiLogic.security("[RSN-SAE-CCMP][ESS]"))
    check("Enterprise EAP защищена", OpenWifiLogic.Security.PROTECTED,
        OpenWifiLogic.security("[RSN-EAP/SHA1-CCMP][ESS]"))
    check("WEP защищена", OpenWifiLogic.Security.PROTECTED,
        OpenWifiLogic.security("[WEP][ESS]"))
    check("необычный WPA-NONE не считается открытым", OpenWifiLogic.Security.PROTECTED,
        OpenWifiLogic.security("[WPA-NONE-TKIP][IBSS]"))
    check("WPS не считается открытым", OpenWifiLogic.Security.PROTECTED,
        OpenWifiLogic.security("[WPS][ESS]"))
    check("OWE без пароля и шифруется", OpenWifiLogic.Security.ENHANCED_OPEN,
        OpenWifiLogic.security("[RSN-OWE-CCMP][ESS]"))

    val wifiCandidates = OpenWifiLogic.candidates(listOf(
        OpenWifiLogic.Seen("Cafe", "[ESS]", -62),
        OpenWifiLogic.Seen("Cafe", "[ESS]", -45),
        OpenWifiLogic.Seen("Office", "[WPA2-PSK-CCMP][ESS]", -20),
        OpenWifiLogic.Seen("SafeCafe", "[RSN-OWE-CCMP][ESS]", -49),
        OpenWifiLogic.Seen("", "[ESS]", -10),
        OpenWifiLogic.Seen("<unknown ssid>", "[ESS]", -5)
    ))
    check("защищённая сеть отсеяна", false, wifiCandidates.any { it.ssid == "Office" })
    check("дубли SSID объединены", 1, wifiCandidates.count { it.ssid == "Cafe" })
    check("у дубля взят сильный сигнал", -45, wifiCandidates.first { it.ssid == "Cafe" }.level)
    check("OWE получает небольшой приоритет", "SafeCafe", wifiCandidates.first().ssid)
    check("скрытый SSID не используется", false, wifiCandidates.any { it.ssid.isBlank() })
    check("заблокированная сеть пропущена", emptyList<OpenWifiLogic.Candidate>(),
        OpenWifiLogic.candidates(
            listOf(OpenWifiLogic.Seen("Cafe", "[ESS]", -30)),
            blockedSsids = setOf("Cafe")
        ))
    val encodedWifi = OpenWifiLogic.encode(OpenWifiLogic.Candidate("Free:WiFi", -40, true))
    check("тип предложения сохраняется", true, OpenWifiLogic.decode(encodedWifi)?.enhancedOpen)
    check("SSID предложения сохраняется", "Free:WiFi", OpenWifiLogic.decode(encodedWifi)?.ssid)
    check("кавычки SSID экранируются", "\"Cafe \\\"24\\\"\"",
        OpenWifiLogic.quotedSsid("Cafe \"24\""))

    check("команда включить бесплатный Wi-Fi", OpenWifiLogic.Command.ENABLE,
        OpenWifiLogic.command("включи автоподключение к бесплатному вайфаю"))
    check("команда найти сеть без пароля", OpenWifiLogic.Command.SCAN,
        OpenWifiLogic.command("найди вайфай без пароля"))
    check("команда выключить открытые сети", OpenWifiLogic.Command.DISABLE,
        OpenWifiLogic.command("выключи автоподключение к открытым сетям"))
    check("статус публичного Wi-Fi", OpenWifiLogic.Command.STATUS,
        OpenWifiLogic.command("автоподключение к бесплатному wifi работает?"))
    check("обычное включение Wi-Fi не перехвачено", null,
        OpenWifiLogic.command("включи вайфай"))

    println("== Эмоции: настроение ответа ==")
    check("радость", Emotion.Mood.JOY, Emotion.detect("Готово, сэр! Презентация сохранена."))
    check("восторг", Emotion.Mood.EXCITED, Emotion.detect("Ура, всё получилось!!"))
    check("ошибка", Emotion.Mood.ERROR, Emotion.detect("Не получилось, сэр: ошибка сети."))
    check("предупреждение", Emotion.Mood.WARNING, Emotion.detect("Внимание, заряд почти на нуле."))
    check("тревога", Emotion.Mood.CONCERN, Emotion.detect("К сожалению, сервер не отвечает."))
    check("грусть", Emotion.Mood.SAD, Emotion.detect("Увы, жаль."))
    check("ирония", Emotion.Mood.IRONIC, Emotion.detect("Разумеется, сэр."))
    check("вопрос", Emotion.Mood.CURIOUS, Emotion.detect("Что прикажете дальше?"))
    check("тепло", Emotion.Mood.WARM, Emotion.detect("Всегда пожалуйста, сэр."))
    check("спокойствие", Emotion.Mood.CALM, Emotion.detect("Системы в норме."))
    check("пусто — спокойствие", Emotion.Mood.CALM, Emotion.detect(""))
    check("слово-интонация «грустно»", Emotion.Mood.SAD, Emotion.moodByWord("грустно"))
    check("слово-интонация «с иронией»", Emotion.Mood.IRONIC, Emotion.moodByWord("с иронией"))
    check("неизвестное слово", null, Emotion.moodByWord("задумчиво"))

    println("== Эмоции: чистка текста для голоса ==")
    check("markdown и эмодзи убраны", "Готово, сэр",
        Emotion.cleanForSpeech("**Готово**, сэр \uD83D\uDE80"))
    check("заголовок и список", "Итоги. Первое. Второе",
        Emotion.cleanForSpeech("## Итоги\n\n* Первое\n* Второе"))
    check("ссылка оставляет текст", "открыть документацию",
        Emotion.cleanForSpeech("открыть [документацию](https://example.com/doc)"))
    check("пустая строка", "", Emotion.cleanForSpeech("   \n  "))

    println("== Эмоции: план озвучки ==")
    val offChunks = Emotion.plan("Готово, сэр! Всё получилось!", 0.80f, 1.02f, Emotion.Level.OFF)
    check("уровень «выключено» — один кусок", 1, offChunks.size)
    check("в выключенном режиме тон профиля", 0.80f, offChunks[0].pitch)
    check("в выключенном режиме темп профиля", 1.02f, offChunks[0].rate)
    check("в выключенном режиме без паузы", 0, offChunks[0].pauseAfterMs)
    check("весь текст одним куском", "Готово, сэр! Всё получилось!", offChunks[0].text)
    check("пустой текст — пустой план", 0, Emotion.plan("   ", 0.8f, 1f, Emotion.Level.FULL).size)

    val joy = Emotion.plan("Готово, сэр. Всё получилось.", 0.80f, 1.02f, Emotion.Level.FULL)
    check("фраза порезана на куски", true, joy.size >= 3)
    check("между кусками есть пауза", true, joy[0].pauseAfterMs > 0)
    check("радость: тон выше профиля", true, joy.all { it.pitch > 0.80f })
    check("радость: темп быстрее", true, joy.all { it.rate > 1.02f })
    check("куски произносятся по очереди", true, joy.all { it.text.isNotBlank() })

    val light = Emotion.plan("Готово, сэр. Всё получилось.", 0.80f, 1.02f, Emotion.Level.LIGHT)
    val fullJoy = joy[0].pitch - 0.80f
    val lightJoy = light[0].pitch - 0.80f
    check("«слегка» слабее «выразительно»", true, kotlin.math.abs(lightJoy) < kotlin.math.abs(fullJoy))
    check("«слегка» тоже выше ровного тона", true, lightJoy > 0f)

    val warning = Emotion.plan("Внимание, заряд почти на нуле.", 0.80f, 1.02f, Emotion.Level.FULL)
    check("предупреждение: темп медленнее", true, warning[0].rate < 1.02f)
    check("предупреждение: пауза для веса", true, warning[0].pauseAfterMs >= 200)

    val question = Emotion.plan("Что прикажете дальше?", 0.80f, 1.02f, Emotion.Level.FULL)
    check("вопрос: тон выше", true, question[0].pitch > 0.80f)
    check("вопрос: темп чуть медленнее", true, question[0].rate < 1.02f)

    val sad = Emotion.plan("Увы, жаль…", 0.80f, 1.02f, Emotion.Level.FULL)
    check("многоточие: тише", true, sad.last().volume < 1f)
    check("многоточие: длинная пауза", true, sad.last().pauseAfterMs >= 300)

    val neutral = Emotion.plan("Я закончил проект", 0.80f, 1.02f, Emotion.Level.FULL)
    val forced = Emotion.plan("Я закончил проект", 0.80f, 1.02f, Emotion.Level.FULL, Emotion.Mood.EXCITED)
    check("принудительная интонация поднимает тон", true, forced[0].pitch > neutral[0].pitch + 0.1f)
    val forcedSad = Emotion.plan("Я закончил проект", 0.80f, 1.02f, Emotion.Level.FULL, Emotion.Mood.SAD)
    check("принудительная грусть опускает тон", true, forcedSad[0].pitch < neutral[0].pitch)

    println("== Эмоции: голосовые команды ==")
    check("покажи эмоции", Emotion.Cmd.Test, Emotion.parse("покажи эмоции"))
    check("проверь эмоции", Emotion.Cmd.Test, Emotion.parse("проверь эмоции"))
    check("выключи эмоции", Emotion.Cmd.Set(Emotion.Level.OFF), Emotion.parse("выключи эмоции"))
    check("говори ровно", Emotion.Cmd.Set(Emotion.Level.OFF), Emotion.parse("говори ровно"))
    check("поменьше эмоций", Emotion.Cmd.Set(Emotion.Level.LIGHT), Emotion.parse("поменьше эмоций"))
    check("говори эмоциональнее", Emotion.Cmd.Set(Emotion.Level.FULL), Emotion.parse("говори эмоциональнее"))
    check("больше эмоций", Emotion.Cmd.Set(Emotion.Level.FULL), Emotion.parse("больше эмоций"))
    check("какие эмоции включены", Emotion.Cmd.Info, Emotion.parse("какие эмоции включены"))
    val say = Emotion.parse("скажи радостно: я закончил проект") as? Emotion.Cmd.Say
    check("«скажи радостно» — настроение", Emotion.Mood.JOY, say?.mood)
    check("«скажи радостно» — текст", "я закончил проект", say?.text)
    val say2 = Emotion.parse("произнеси строго: не трогай мой кофе") as? Emotion.Cmd.Say
    check("«произнеси строго»", Emotion.Mood.STERN, say2?.mood)
    check("«произнеси строго» — текст", "не трогай мой кофе", say2?.text)
    check("команда про голос — не про эмоции", null, Emotion.parse("голос брони"))
    check("«проверь голос» — не про эмоции", null, Emotion.parse("проверь голос"))

    val demo = Emotion.demoText(Emotion.Level.FULL)
    check("демо знает восклицание", true, demo.contains("!"))
    check("демо знает вопрос", true, demo.contains("?"))
    check("демо знает многоточие", true, demo.contains("…"))
    val demoChunks = Emotion.plan(demo, 0.80f, 1.02f, Emotion.Level.FULL)
    check("демо богато на интонации", true, demoChunks.size >= 6)
    check("демо меняет тон", true,
        (demoChunks.maxOf { it.pitch } - demoChunks.minOf { it.pitch }) > 0.15f)
    check("уровень по умолчанию — выразительно", Emotion.Level.FULL, Emotion.Level.DEFAULT)
    check("уровень по номеру", Emotion.Level.LIGHT, Emotion.Level.byId(1))
    check("неизвестный номер — по умолчанию", Emotion.Level.DEFAULT, Emotion.Level.byId(9))
    check("описание знает уровень", true,
        Emotion.describe(Emotion.Level.OFF).startsWith("Эмоции выключены"))
    println("== Окна: «закрой это» ==")
    check("закрой это", WindowCmd.Kind.CLOSE, WindowCmd.parse("закрой это"))
    check("закрой окно", WindowCmd.Kind.CLOSE, WindowCmd.parse("закрой окно"))
    check("закрой", WindowCmd.Kind.CLOSE, WindowCmd.parse("закрой"))
    check("назад", WindowCmd.Kind.BACK, WindowCmd.parse("назад"))
    check("вернись", WindowCmd.Kind.BACK, WindowCmd.parse("вернись"))
    check("сверни", WindowCmd.Kind.HOME, WindowCmd.parse("сверни"))
    check("закрой приложение", WindowCmd.Kind.HOME, WindowCmd.parse("закрой приложение"))
    check("закрой ютуб", WindowCmd.Kind.HOME, WindowCmd.parse("закрой ютуб"))
    check("недавние приложения", WindowCmd.Kind.RECENTS, WindowCmd.parse("покажи недавние приложения"))
    check("закрой джарвиса — не окно", null, WindowCmd.parse("закрой джарвиса"))
    check("закрой фонарик — не окно", null, WindowCmd.parse("закрой фонарик"))
    check("закрой заметки — не окно", null, WindowCmd.parse("закрой заметки"))
    check("перемотай назад — не окно", null, WindowCmd.parse("перемотай назад"))
    check("открой ютуб — не окно", null, WindowCmd.parse("открой ютуб"))
    check("ответ закрываю", "Закрываю, сэр.", WindowCmd.reply(WindowCmd.Kind.CLOSE))

    println("== Тихий поиск, если не знает ==")
    check("что такое", "квантовый компьютер", Know.directQuery("что такое квантовый компьютер"))
    check("кто такой", "илон маск", Know.directQuery("кто такой илон маск"))
    check("что значит", "дедлайн", Know.directQuery("что значит дедлайн"))
    check("объясни что такое", "фотосинтез", Know.directQuery("объясни что такое фотосинтез"))
    check("что ты умеешь — не поиск", null, Know.directQuery("что ты умеешь"))
    check("что такое автоответчик — не поиск", null, Know.directQuery("что такое автоответчик"))
    check("привет — не факт", null, Know.directQuery("привет"))
    check("не знаю", true, Know.looksUnknown("К сожалению, я не знаю, что это такое."))
    check("нет данных", true, Know.looksUnknown("У меня нет информации по этому вопросу, сэр."))
    check("обычный ответ — знает", false, Know.looksUnknown("Марс — четвёртая планета от Солнца."))
    check("метка поиск", true, Know.hasSearchTag("[поиск] "))
    check("метка с запросом", "марс", Know.parseSearchTag("[поиск: марс] текст"))
    check("strip метки", "текст", Know.stripMeta("[поиск] текст"))
    check("follow-up по незнанию", "криптон",
        Know.followUpQuery("что такое криптон", "Я не знаю, сэр."))
    check("follow-up по метке", "криптон",
        Know.followUpQuery("расскажи", "[поиск: криптон]"))
    check("привет не ищем", null, Know.followUpQuery("привет", "Я не знаю."))
    check("не ищем болтовню", false, Know.worthSearching("спасибо"))
    check("из выдачи без «нашёл»", true, !Know.spokenFromHits(
        listOf(WebSearch.Hit("Марс", "Марс — четвёртая планета от Солнца.", "https://x", "Википедия"))
    ).contains("нашёл"))

    println("== Секретарь: период доклада ==")
    check("сегодня по плану", BriefingParse.Range.TODAY,
        BriefingParse.rangeOf("что сегодня по плану"))
    check("какие у меня дела", BriefingParse.Range.TODAY,
        BriefingParse.rangeOf("какие у меня дела"))
    check("планы на сегодня", BriefingParse.Range.TODAY,
        BriefingParse.rangeOf("расскажи планы на сегодня"))
    check("что у меня завтра", BriefingParse.Range.TOMORROW,
        BriefingParse.rangeOf("что у меня завтра"))
    check("планы на неделю", BriefingParse.Range.WEEK,
        BriefingParse.rangeOf("что запланировано на эту неделю"))
    check("что такое план — не доклад", null, BriefingParse.rangeOf("что такое план"))
    check("напомни про встречу — не доклад", null,
        BriefingParse.rangeOf("напомни про встречу через час"))
    check("погода — не доклад", null, BriefingParse.rangeOf("какая погода"))
    check("утренний доклад", BriefingParse.Kind.MORNING,
        BriefingParse.kindOf("утренний доклад"))
    check("вечерний доклад", BriefingParse.Kind.EVENING,
        BriefingParse.kindOf("вечерний доклад"))
    check("подтверждаю", true, BriefingParse.confirm("подтверждаю"))
    check("да", true, BriefingParse.confirm("да"))
    check("нет", true, BriefingParse.decline("нет"))
    check("привет — не подтверждение", false, BriefingParse.confirm("привет"))

    println("== Секретарь: время, тихие часы, события ==")
    check("07:30", 450, BriefingParse.minuteOfDay("07:30"))
    check("23", 1380, BriefingParse.minuteOfDay("23"))
    check("25:00 — ошибка", null, BriefingParse.minuteOfDay("25:00"))
    check("текст 07:05", "07:05", BriefingParse.clockText(425))
    val quiet = BriefingParse.quietOf("23:00", "07:00")!!
    check("тихие часы: 02:00 внутри", true, quiet.contains(120))
    check("тихие часы: 23:30 внутри", true, quiet.contains(23 * 60 + 30))
    check("тихие часы: 12:00 снаружи", false, quiet.contains(720))
    val briefNow = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 10); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val added = BriefingParse.newEvent("добавь встречу с Иваном завтра в 15:30", briefNow)
    check("событие создано", true, added is BriefingParse.NewEvent)
    if (added is BriefingParse.NewEvent) {
        check("название события", "Встреча с Иваном", added.title)
        val cal = Calendar.getInstance().apply { timeInMillis = added.startMillis }
        check("час события", 15, cal.get(Calendar.HOUR_OF_DAY))
        check("минута события", 30, cal.get(Calendar.MINUTE))
        check("день события — завтра", 1L, (added.startMillis - briefNow) / 86_400_000L)
        check("длительность по умолчанию", 60, added.durationMin)
    }
    check("список покупок — не событие", null,
        BriefingParse.newEvent("добавь в список покупок молоко", briefNow))
    val noTime = BriefingParse.newEvent("добавь встречу с врачом", briefNow)
    check("без времени — черновик", true, noTime is BriefingParse.DraftEvent)
    val moved = BriefingParse.moveEvent("перенеси встречу с врачом на 18:00", briefNow)
    check("перенос разобран", true, moved != null)
    if (moved != null) {
        check("что переносим", "врачом", moved.query)
        val cal = Calendar.getInstance().apply { timeInMillis = moved.startMillis }
        check("новый час", 18, cal.get(Calendar.HOUR_OF_DAY))
    }
    check("удаление разобрано", "встреча с врачом",
        BriefingParse.deleteEvent("удали событие встреча с врачом"))
    check("удали напоминание — не событие", null,
        BriefingParse.deleteEvent("удали напоминание про хлеб"))

    println("== Звонки: контакты и SIM ==")
    val contacts = listOf(
        CallMatch.Candidate("Иван Петров", "+77011112233", "мобильный"),
        CallMatch.Candidate("Иван Сидоров", "+77014445566", "мобильный"),
        CallMatch.Candidate("Мама", "+77017778899", "мобильный"),
        CallMatch.Candidate("Пётр", "+77010001122", "рабочий")
    )
    check("поиск Ивана", 2, CallMatch.rank("Иван", contacts).size)
    check("первый по имени", "Иван Петров", CallMatch.rank("Иван", contacts).first().name)
    check("падеж «маме»", "Мама", CallMatch.rank("маме", contacts).firstOrNull()?.name)
    check("точное имя", 100, CallMatch.score("Мама", "Мама"))
    check("чужое имя", 0, CallMatch.score("Анна", "Иван"))
    check("выбор второго", "Иван Сидоров",
        CallMatch.choose("второй", contacts.take(2))?.name)
    check("выбор по фамилии", "Иван Сидоров",
        CallMatch.choose("Иван Сидоров", contacts)?.name)
    check("вторая сим", 1, CallMatch.simChoice("позвони маме со второй сим"))
    check("первая сим", 0, CallMatch.simChoice("набери с первой симки"))
    check("sim 2", 1, CallMatch.simChoice("звони sim 2"))
    check("без сим", null, CallMatch.simChoice("позвони маме"))
    check("убрать сим", "маме", CallMatch.stripSim("маме со второй сим"))
    check("4 минуты", "4 минуты", CallMatch.durationSpeech(240))
    check("1 минута", "1 минута", CallMatch.durationSpeech(60))
    check("5 минут", "5 минут", CallMatch.durationSpeech(300))
    check("2 минуты 5 секунд", "2 минуты 5 секунд", CallMatch.durationSpeech(125))
    check("0 секунд", "меньше секунды", CallMatch.durationSpeech(0))

    println("== Сеть Джарвисов: протокол ==")
    val msg = NetProtocol.make(
        NetProtocol.Type.TEXT_MESSAGE, "dev-A", "dev-B",
        mapOf(NetProtocol.Field.TEXT to "я скоро буду, сэр | проверка & тест"), now = 1000L, id = "id-1"
    )
    val line = NetProtocol.encode(msg)
    val back = NetProtocol.decode(line)
    check("тип сохранился", NetProtocol.Type.TEXT_MESSAGE, back?.type)
    check("id сохранился", "id-1", back?.id)
    check("текст с разделителями", "я скоро буду, сэр | проверка & тест",
        back?.field(NetProtocol.Field.TEXT))
    check("чужой формат — null", null, NetProtocol.decode("HELLO|1|2"))
    check("битое время — null", null,
        NetProtocol.decode("JNP1|TEXT_MESSAGE|x|не-число|a|b|"))
    check("неизвестный тип — null", null,
        NetProtocol.decode("JNP1|UNKNOWN|x|1|a|b|"))
    check("лишние поля не ломают", "1",
        NetProtocol.decode("JNP1|PING|x|1|a|b|newfield=1")?.field("newfield"))
    val guard = NetProtocol.ReplayGuard()
    val t = System.currentTimeMillis()
    check("первый раз приняли", true, guard.accept("m1", t))
    check("повтор отвергнут", false, guard.accept("m1", t))
    check("старое отвергнуто", false, guard.accept("m2", t - 10 * 60_000L))
    check("новое приняли", true, guard.accept("m3", t))
    check("речь о сообщении", "Телефон Алекса передаёт: привет",
        NetProtocol.incomingSpeech("Телефон Алекса", "привет"))

    println("== Сеть Джарвисов: рукопожатие ==")
    // Ровно та строка, которую узел пишет гостю: 6 полей, а не 7.
    val okLine = "HELLO_OK|dev-host|Nexus%204|PUBKEY-TEXT|bm9uY2U=|proof-1"
    val okHello = NetProtocol.Handshake.parseOk(okLine)
    check("HELLO_OK разобран (6 полей)", "dev-host", okHello?.id)
    check("имя декодировано", "Nexus 4", okHello?.name)
    check("nonce на месте", "bm9uY2U=", okHello?.nonce)
    check("proof на месте", "proof-1", okHello?.proof)
    check("HELLO_OK распознан", true, NetProtocol.Handshake.isOk(okLine))
    check("HELLO_OK без id — null", null, NetProtocol.Handshake.parseOk("HELLO_OK|||||"))
    check("чужой заголовок — null", null, NetProtocol.Handshake.parseOk("PAIR_WAIT|a|b|c|d|e"))
    check("PAIR_WAIT разобран", "dev-host",
        NetProtocol.Handshake.parseWait("PAIR_WAIT|dev-host|N|K|n|p")?.id)
    check("лишние поля не мешают", "dev-host",
        NetProtocol.Handshake.parseOk("$okLine|extra")?.id)
    check("HELLO — не HELLO_OK", null, NetProtocol.Handshake.parseOk("HELLO|PAIR|a|b|c|d|e"))
    // Причина отказа и её человеческое объяснение.
    val errLine = "HELLO_ERR|%D0%BA%D0%BE%D0%B4%20%D0%B8%D1%81%D1%82%D0%B5%D0%BA"
    check("причина декодирована", "код истек", NetProtocol.Handshake.errorReason(errLine))
    check("не отказ — null", null, NetProtocol.Handshake.errorReason(okLine))
    check("истёкший код объяснён",
        true, NetProtocol.Handshake.explain("код приглашения истёк").contains("Новый код"))
    check("неверный код объяснён",
        true, NetProtocol.Handshake.explain("неверный одноразовый код").contains("свежий QR"))
    check("таймаут объяснён",
        true, NetProtocol.Handshake.explain("истекло время ожидания подтверждения")
            .contains("три минуты"))
    check("отказ без причины", "Узел отказал без объяснения причины.",
        NetProtocol.Handshake.explain(""))
    check("неизвестная причина как есть", true,
        NetProtocol.Handshake.explain("сломался").contains("сломался"))
    check("фрагмент обрезан", true,
        NetProtocol.Handshake.snippet("HELLO_OK|" + "x".repeat(100), 20).endsWith("…"))
    check("пустой фрагмент", "пустой ответ", NetProtocol.Handshake.snippet(null))

    println("== Сеть Джарвисов: криптография ==")
    val pairA = NetCrypto.newKeyPair()
    val pairB = NetCrypto.newKeyPair()
    val pubA = NetCrypto.publicText(pairA.public)
    val pubB = NetCrypto.publicText(pairB.public)
    check("ключ A читается", true, NetCrypto.publicFromText(pubA) != null)
    val secretA = NetCrypto.sharedSecret(pairA.private, pairB.public)!!
    val secretB = NetCrypto.sharedSecret(pairB.private, pairA.public)!!
    check("ECDH совпадает", NetCrypto.hex(secretA), NetCrypto.hex(secretB))
    val keyA = NetCrypto.pairKey(secretA, "123456", pubA, pubB)
    val keyB = NetCrypto.pairKey(secretB, "123456", pubB, pubA)
    check("ключ пары совпадает", NetCrypto.hex(keyA), NetCrypto.hex(keyB))
    val wrong = NetCrypto.pairKey(secretA, "654321", pubA, pubB)
    check("другой код — другой ключ", false, NetCrypto.hex(keyA) == NetCrypto.hex(wrong))
    val sealed = NetCrypto.seal(keyA, "секретное сообщение".toByteArray())!!
    check("расшифровка", "секретное сообщение",
        NetCrypto.open(keyB, sealed)?.toString(Charsets.UTF_8))
    check("чужим ключом не открыть", null, NetCrypto.open(wrong, sealed))
    val tampered = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
    check("подмена отвергнута", null, NetCrypto.open(keyB, tampered))
    val nonce = NetCrypto.random(16)
    check("подтверждение совпадает",
        NetCrypto.proof(keyA, nonce, "dev-A"), NetCrypto.proof(keyB, nonce, "dev-A"))
    check("подтверждение с другим id не совпадает", false,
        NetCrypto.proof(keyA, nonce, "dev-A") == NetCrypto.proof(keyA, nonce, "dev-B"))
    check("постоянное сравнение", true, NetCrypto.sameSecret("abc", "abc"))
    check("постоянное сравнение различает", false, NetCrypto.sameSecret("abc", "abd"))
    check("код из 6 цифр", 6, NetCrypto.pairingCode().length)
    check("hkdf длина", 32, NetCrypto.hkdf(NetCrypto.random(16), ByteArray(0), "info".toByteArray()).size)

    println("== Обновления: версии и разбор релиза ==")
    check("v3.1.0 → 3.1.0", "3.1.0", Update.versionOf("v3.1.0"))
    check("версия 3.1.0 новее 3.0.1", true, Update.isNewer("3.1.0", "3.0.1"))
    check("3.0.10 новее 3.0.9", true, Update.isNewer("3.0.10", "3.0.9"))
    check("та же версия — не новее", false, Update.isNewer("v3.0.1", "3.0.1"))
    check("старая не новее", false, Update.isNewer("2.9.4", "3.0.1"))
    check("3.1 новее 3.0.9", true, Update.isNewer("3.1", "3.0.9"))
    check("числа версии", listOf(3, 1, 0), Update.numbers("v3.1.0"))
    check("имя файла", "Jarvis-v3.1.0.apk", Update.fileFor("3.1.0"))
    val releaseJson = """
        {"tag_name":"v3.1.0","name":"Джарвис 3.1.0",
         "body":"## Новое\n- Сеть: больше команд\n- Обновления \"из коробки\"",
         "html_url":"https://github.com/pidid64-alt/Jarvis-for-Android-/releases/tag/v3.1.0",
         "assets":[{"name":"map.png","size":10,"browser_download_url":"https://x/map.png"},
                   {"name":"Jarvis-v3.1.0.apk","size":2505630,
                    "browser_download_url":"https://x/Jarvis-v3.1.0.apk"}]}
    """.trimIndent()
    val rel = Update.parse(releaseJson)
    check("тег разобран", "3.1.0", rel?.version)
    check("имя выпуска", "Джарвис 3.1.0", rel?.name)
    check("ссылка на APK", "https://x/Jarvis-v3.1.0.apk", rel?.apkUrl)
    check("размер APK", 2505630L, rel?.apkSize)
    check("кавычки в описании", true, rel?.notes?.contains("\"из коробки\"") == true)
    check("страница выпуска", true, rel?.pageUrl?.endsWith("v3.1.0") == true)
    check("без тега — null", null, Update.parse("{\"name\":\"x\"}"))
    check("пустой ответ — null", null, Update.parse(""))
    check("без ассетов APK нет", null,
        Update.parse("""{"tag_name":"v9.9.9","assets":[]}""")?.apkUrl)
    check("описание без markdown", true,
        Update.notesPreview("## Заголовок\n- пункт **важный**").startsWith("Заголовок пункт важный"))
    check("пустое описание", "Что изменилось — на странице выпуска.",
        Update.notesPreview("   "))
    check("речь: свежая версия", true,
        Update.speech(null, "3.0.1").contains("Не понял"))
    check("речь: обновление", true,
        Update.speech(rel, "3.0.1").contains("Доступно обновление 3.1.0"))
    check("речь: уже свежая", true,
        Update.speech(rel, "3.1.0").contains("свежая версия 3.1.0"))

    val listJson = """
        [{"tag_name":"v2.9.5","name":"старый","assets":[]},
         {"tag_name":"v3.1.2","name":"Джарвис 3.1.2",
          "assets":[{"name":"Jarvis-v3.1.2.apk","size":42,
                     "browser_download_url":"https://x/Jarvis-v3.1.2.apk"}]}]
    """.trimIndent()
    check("список релизов: первый с APK", "3.1.2", Update.parseAny(listJson)?.version)
    check("список релизов: ссылка", "https://x/Jarvis-v3.1.2.apk",
        Update.parseAny(listJson)?.apkUrl)
    check("список без релизов", null, Update.parseAny("[]"))
    check("список из одного объекта", "3.1.0", Update.parseAny(releaseJson)?.version)
    check("список, где APK нет ни у кого", "2.9.5",
        Update.parseAny("""[{"tag_name":"v2.9.5","assets":[]}]""")?.version)

    println("== Сеть Джарвисов: новые просьбы ==")
    check("заряд по фразе", NetProtocol.Task.BATTERY, NetProtocol.Task.fromSpeech("сколько заряда"))
    check("планы по фразе", NetProtocol.Task.BRIEF, NetProtocol.Task.fromSpeech("что по плану"))
    check("память по фразе", NetProtocol.Task.STORAGE, NetProtocol.Task.fromSpeech("сколько памяти"))
    check("сеть по фразе", NetProtocol.Task.NET, NetProtocol.Task.fromSpeech("какой оператор"))
    check("найди телефон", NetProtocol.Task.FIND, NetProtocol.Task.fromSpeech("найди телефон"))
    check("фонарик включить", NetProtocol.Task.FLASH_ON, NetProtocol.Task.fromSpeech("включи фонарик"))
    check("фонарик выключить", NetProtocol.Task.FLASH_OFF,
        NetProtocol.Task.fromSpeech("выключи фонарик"))
    check("неизвестная просьба", null, NetProtocol.Task.fromSpeech("расскажи анекдот"))
    check("сигнал — действие", true, NetProtocol.Task.isAction(NetProtocol.Task.FIND))
    check("заряд — не действие", false, NetProtocol.Task.isAction(NetProtocol.Task.BATTERY))

    println("== QR-код для подключения ==")
    val qr = QrCode.encode("jarvis://pair?h=192.168.0.5&p=47811&k=123456")
    check("QR построен", true, qr != null)
    if (qr != null) {
        check("размер QR: версия 3", 29, qr.size)
        check("уголок искателя тёмный", true, qr.dark(0, 0))
        check("уголок искателя: центр светлый", false, qr.dark(1, 1))
        check("синхронизация по строке 6", true, qr.dark(6, 8) && !qr.dark(6, 9))
    }
    check("слишком длинный текст", null, QrCode.encode("x".repeat(700)))
    check("ёмкость версии 1", 19, QrCode.dataCapacity(1, QrCode.Ecc.L))
    check("ёмкость версии 10", 274, QrCode.dataCapacity(10, QrCode.Ecc.L))
    check("версия для 100 байт", 5, QrCode.versionFor(100, QrCode.Ecc.L))

    println("== Оплата проезда: команда и пятизначный номер ==")
    check("оплати проезд", true, Fare.isCommand("оплати проезд"))
    check("оплатить проезд", true, Fare.isCommand("оплатить проезд"))
    check("заплати за проезд", true, Fare.isCommand("заплати за проезд"))
    check("я в автобусе", true, Fare.isCommand("я в автобусе"))
    check("оплати проезд с номером", true, Fare.isCommand("оплати проезд 45217"))
    check("не команда: про автобус в общем", false, Fare.isCommand("расскажи про автобусы в Астане"))
    check("не команда: пусто", false, Fare.isCommand(""))
    check("номер в конце фразы", "45217", Fare.parseCode("оплати проезд 45217"))
    check("номер по одной цифре", "45217", Fare.parseCode("4 5 2 1 7"))
    check("номер через дефис", "45217", Fare.parseCode("4-5-2-1-7"))
    check("номер словами", "45217", Fare.parseCode("четыре пять два один семь"))
    check("номер из ответа модели", "45217",
        Fare.parseCode("4 5 2 1 7 маршрут 12"))
    check("год — не номер", null, Fare.parseCode("это было в 2024 году"))
    check("нули — не номер", null, Fare.parseCode("00000"))
    check("с нуля не бывает", null, Fare.parseCode("01234"))
    check("круглая сумма — не номер", null, Fare.parseCode("10000"))
    check("три цифры мало", null, Fare.parseCode("123"))
    check("шесть цифр — не номер", null, Fare.parseCode("452171"))
    check("пусто — нет номера", null, Fare.parseCode(""))
    check("номер не видно", null, Fare.parseCode("номер не видно"))
    check("проверка номера: нормальный", true, Fare.plausible("45217"))
    check("проверка номера: короткий", false, Fare.plausible("4521"))
    check("проверка номера: с буквой", false, Fare.plausible("4521A"))
    check("цифра словом", '4', Fare.digitOf("четыре"))
    check("слово не цифра", null, Fare.digitOf("автобус"))
    check("озвучка по цифрам", "четыре, пять, два, один, семь", Fare.spoken("45217"))
    check("номер на экране группами", "4 5217", Fare.grouped("45217"))
    check("короткий номер не трогаем", "42", Fare.grouped("42"))
    check("приложение Avtobys узнаётся", true, Fare.appMatches("Avtobys"))
    check("приложение с пометкой города", true, Fare.appMatches("Avtobys Astana"))
    check("«Автобус» тоже подходит", true, Fare.appMatches("Городской автобус"))
    check("2ГИС — не оплата", false, Fare.appMatches("2ГИС"))
    check("инструкция просит пять цифр", true,
        Fare.visionQuestion().contains("пять цифр"))

    println("== Камера: что считать командой ==")
    check("посмотри вокруг", true, VisionPrompt.isCamera("посмотри вокруг"))
    check("что ты видишь", true, VisionPrompt.isCamera("что ты видишь"))
    check("что передо мной", true, VisionPrompt.isCamera("что передо мной"))
    check("глянь сюда", true, VisionPrompt.isCamera("глянь сюда"))
    check("что это за цветок", true, VisionPrompt.isCamera("что это за цветок"))
    check("сколько пальцев", true, VisionPrompt.isCamera("сколько пальцев"))
    check("какого цвета машина", true, VisionPrompt.isCamera("какого цвета машина"))
    check("через камеру", true, VisionPrompt.isCamera("посмотри через камеру"))
    check("экран важнее камеры", false, VisionPrompt.isCamera("посмотри на экран"))
    check("что видно на экране — про экран", false,
        VisionPrompt.isCamera("что видно на экране, посмотри вокруг"))
    check("камера + экран — камера", true,
        VisionPrompt.isCamera("посмотри камерой что на экране написано"))
    check("включи музыку — не камера", false, VisionPrompt.isCamera("включи музыку"))
    check("погода — не камера", false, VisionPrompt.isCamera("какая погода"))
    check("пусто — не камера", false, VisionPrompt.isCamera(""))
    check("режим: что это", VisionPrompt.Mode.SHORT, VisionPrompt.cameraMode("что это"))
    check("режим: опиши подробно", VisionPrompt.Mode.DETAILED,
        VisionPrompt.cameraMode("опиши подробно что видно"))
    check("режим: просто посмотреть", VisionPrompt.Mode.FULL,
        VisionPrompt.cameraMode("посмотри вокруг"))
    check("инструкция камеры упоминает кадр", true,
        VisionPrompt.system(VisionPrompt.Mode.FULL, VisionPrompt.Source.CAMERA).contains("камер"))
    check("инструкция экрана не про камеру", false,
        VisionPrompt.system(VisionPrompt.Mode.FULL).contains("камер"))
    check("вопрос камеры", true,
        VisionPrompt.question(VisionPrompt.Mode.FULL, "", VisionPrompt.Source.CAMERA)
            .contains("кадр"))
    check("вопрос экрана", true,
        VisionPrompt.question(VisionPrompt.Mode.FULL).contains("экран"))
    check("заголовок камеры", "JARVIS CAMERA · Краткий ответ",
        VisionPrompt.header(VisionPrompt.Mode.SHORT, VisionPrompt.Source.CAMERA))
    check("заголовок экрана", "JARVIS SCREEN ANALYSIS · Краткий ответ",
        VisionPrompt.header(VisionPrompt.Mode.SHORT))
    check("режим «посмотри на экран» — полный разбор", VisionPrompt.Mode.FULL,
        VisionPrompt.modeOf("посмотри на экран"))
    check("режим «прочитай что написано на экране»", VisionPrompt.Mode.FULL,
        VisionPrompt.modeOf("прочитай что написано на экране"))

    println("== Анализ экрана: режимы и подготовка снимка ==")
    check("скажи ответ", VisionPrompt.Mode.SHORT, VisionPrompt.modeOf("скажи ответ"))
    check("что мне ответить", VisionPrompt.Mode.REPLY, VisionPrompt.modeOf("что мне ответить"))
    check("объясни полностью", VisionPrompt.Mode.DETAILED, VisionPrompt.modeOf("объясни полностью"))
    check("проанализируй экран", VisionPrompt.Mode.FULL,
        VisionPrompt.modeOf("проанализируй экран полностью"))
    check("что на экране", VisionPrompt.Mode.FULL, VisionPrompt.modeOf("что на экране"))
    check("не про экран", null, VisionPrompt.modeOf("какая погода"))
    check("уменьшение снимка", 720 to 1280, VisionPrompt.scaledSize(1440, 2560, 1280))
    check("маленький не растим", 800 to 600, VisionPrompt.scaledSize(800, 600, 1280))
    check("качество JPEG", 70, VisionPrompt.jpegQuality(VisionPrompt.Mode.FULL))
    check("заголовок панели", "JARVIS SCREEN ANALYSIS · Краткий ответ",
        VisionPrompt.header(VisionPrompt.Mode.SHORT))
    val longAnswer = "Первое предложение. " + "Ещё текст. ".repeat(80)
    check("озвучка короче текста", true,
        VisionPrompt.speakable(longAnswer, VisionPrompt.Mode.DETAILED).length < longAnswer.length)
    check("чистка ответа", "ответ", VisionPrompt.cleanAnswer("```ответ```"))


    println("== Журнал падений: что показать после перезапуска ==")
    val trace = """
        |Экран: FareActivity
        |Поток: jarvis-camera
        |Время: 24.12.2026 19:40:02
        |
        |java.lang.IllegalStateException: Only the original thread that created a view hierarchy can touch its views.
        |	at android.view.ViewRootImpl.checkThread(ViewRootImpl.java:9000)
        |	at kz.jarvis.app.FareActivity.setState(FareActivity.kt:238)
        |""".trimMargin()
    check("падение: причина с сообщением",
        "java.lang.IllegalStateException: Only the original thread that created a view hierarchy can touch its views.\n" +
            "Экран: FareActivity\n" +
            "at kz.jarvis.app.FareActivity.setState(FareActivity.kt:238)",
        CrashText.summary(trace))
    check("падение: пустой журнал", null, CrashText.summary(""))
    check("падение: одни переводы строк", null, CrashText.summary("\n\n   \n"))
    check("падение: только служебные строки", null,
        CrashText.summary("Экран: MainActivity\nПоток: main\nВремя: 01.01.2026 10:00:00\n"))
    check("падение: без экрана остаётся причина",
        "java.lang.OutOfMemoryError: bitmap",
        CrashText.summary("java.lang.OutOfMemoryError: bitmap"))
    check("падение: Caused by не выдаём за главное",
        "java.lang.IllegalStateException: real\n" +
            "at kz.jarvis.app.FareActivity.openPay(FareActivity.kt:10)",
        CrashText.summary(
            "Caused by: java.lang.RuntimeException: wrapper\n" +
                "java.lang.IllegalStateException: real\n" +
                "\tat kz.jarvis.app.FareActivity.openPay(FareActivity.kt:10)"
        ))
    check("падение: длинное сообщение обрезаем", true,
        CrashText.summary("java.lang.Error: " + "x".repeat(900))!!.length <= 300)
    check("падение: чужой стек не подставляем", false,
        CrashText.summary("java.lang.Error: boom\n\tat com.other.Thing.run(Thing.java:1)")
            ?.contains("com.other") ?: false)


    println("== Обновления: обход кэша CDN ==")
    check("raw без параметров",
        "https://raw.githubusercontent.com/o/r/main/version.json?t=42",
        Update.cacheBust("https://raw.githubusercontent.com/o/r/main/version.json", 42))
    check("raw с параметрами",
        "https://raw.githubusercontent.com/o/r/main/version.json?x=1&t=42",
        Update.cacheBust("https://raw.githubusercontent.com/o/r/main/version.json?x=1", 42))
    check("ссылка релиза не тронута",
        "https://github.com/o/r/releases/download/3.1.8/Jarvis.apk",
        Update.cacheBust("https://github.com/o/r/releases/download/3.1.8/Jarvis.apk", 42))
    check("чужой адрес не тронут", "https://example.kz/v.json",
        Update.cacheBust("https://example.kz/v.json", 42))
    check("пустая ссылка", "", Update.cacheBust("", 42))


    println("== Оплата проезда: путь по экрану Avtobys ==")
    check("три шага оплаты", 3, Fare.steps().size)
    check("шаг про вкладку «Оплата»", true, Fare.steps()[0].contains("«Оплата»"))
    check("шаг про кнопку «Номер»", true, Fare.steps()[1].contains("«Номер»"))
    check("шаг про подтверждение человеком", true,
        Fare.steps()[2].contains("Подтвердите платёж сами"))
    check("быстрый путь — QR", true, Fare.quickest().contains("«QR»"))
    check("признак успеха — активный билет", true, Fare.successHint().contains("Активный билет"))
    check("что сказать после копирования", true,
        Fare.spokenNextStep().contains("«Номер»") && Fare.spokenNextStep().contains("подтверждение за вами"))


    println("== Оплата проезда: Джарвис доводит до кнопки ==")
    val mainScreen = FarePilot.Screen(listOf("Главная", "Оплата", "Маршруты", "Профиль"), false)
    check("главный экран Avtobys — открыть «Оплату»", FarePilot.Step.OPEN_PAYMENT,
        FarePilot.plan(mainScreen))
    val payScreen = FarePilot.Screen(
        listOf("Отсканируйте QR-код", "QR", "Bluetooth", "NFC", "Номер"), false
    )
    check("экран оплаты — нажать «Номер»", FarePilot.Step.OPEN_NUMBER, FarePilot.plan(payScreen))
    val inputScreen = FarePilot.Screen(listOf("Введите номер", "Номер"), true)
    check("поле ввода — вписать цифры", FarePilot.Step.FILL, FarePilot.plan(inputScreen))
    check("номер уже в поле — готово", FarePilot.Step.DONE,
        FarePilot.plan(inputScreen.copy(fieldHasCode = true)))
    check("непонятный экран — ждать", FarePilot.Step.WAIT,
        FarePilot.plan(FarePilot.Screen(listOf("Профиль"), false)))

    check("«Оплатить» — запрещено", true, FarePilot.isForbidden("Оплатить"))
    check("«Подтвердить платёж» — запрещено", true, FarePilot.isForbidden("Подтвердить платёж"))
    check("«Списать» — запрещено", true, FarePilot.isForbidden("Списать"))
    check("«Купить» — запрещено", true, FarePilot.isForbidden("Купить билет"))
    check("вкладка «Оплата» — можно", false, FarePilot.isForbidden("Оплата"))
    check("«Номер» — можно", false, FarePilot.isForbidden("Номер"))
    check("«QR» — можно", false, FarePilot.isForbidden("QR"))
    check("денежную кнопку не жмём даже по имени", false, FarePilot.canClick("Оплатить", "Оплатить"))
    check("вкладку «Оплата» жмём", true, FarePilot.canClick("Оплата", "Оплата"))
    check("совпадение по другому тексту не годится", false, FarePilot.canClick("Оплатить", "Оплата"))
    check("индекс кнопки «Номер» — только точное совпадение", 3,
        FarePilot.indexOf(listOf("QR", "Bluetooth", "NFC", "Номер", "По номеру"), "Номер") ?: -1)
    check("кнопки нет — null", null, FarePilot.indexOf(listOf("QR", "Bluetooth"), "Номер"))
    check("лимиты соблюдены", true, FarePilot.withinLimits(3, 20_000))
    check("слишком много действий — стоп", false, FarePilot.withinLimits(12, 1_000))
    check("время вышло — стоп", false, FarePilot.withinLimits(2, 91_000))
    check("поле с маской содержит номер", true, FarePilot.fieldHolds("4 5217", "45217"))
    check("другие цифры в поле", false, FarePilot.fieldHolds("4521", "45217"))
    check("пустое поле", false, FarePilot.fieldHolds("", "45217"))
    check("после заполнения остаётся кнопка человеку", true,
        FarePilot.filledSpeech("45217").contains("подтверждение") &&
            FarePilot.filledSpeech("45217").contains("вы"))
    check("если не вышло — номер в буфере", true, FarePilot.failedSpeech().contains("буфере"))
    check(
        "не вышло без окон — говорим про службу",
        true,
        FarePilot.failedSpeech("нет окон").contains("служба")
    )
    check(
        "не вышло из-за кнопки — говорим про «Номер»",
        true,
        FarePilot.failedSpeech("нет кнопки").contains("Номер")
    )
    check(
        "не вышло с причиной — причина в тексте",
        true,
        FarePilot.failedSpeech("вкладка").contains("Причина: вкладка")
    )
    check("«Оплата» — центр нижней панели из пяти вкладок", 540, FarePilot.bottomTabX(1080))
    check("узкий экран — всё равно центр", 360, FarePilot.bottomTabX(720))
    check("нулевая ширина не роняет", 0, FarePilot.bottomTabX(0))
    check(
        "вкладки без текста — жмём центр панели",
        true,
        FarePilot.blindPaymentTab(listOf("Avtobys", "Баланс 120 ₸"), 3_000)
    )
    check("рано жать нельзя", false, FarePilot.blindPaymentTab(listOf("Avtobys"), 1_000))
    check(
        "текст «Оплата» виден — вслепую не жмём",
        false,
        FarePilot.blindPaymentTab(listOf("Оплата", "Маршруты"), 5_000)
    )
    check(
        "«Номер» виден — вслепую не жмём",
        false,
        FarePilot.blindPaymentTab(listOf("Номер билета"), 5_000)
    )
    check(
        "кнопки QR видны — вслепую не жмём",
        false,
        FarePilot.blindPaymentTab(listOf("QR", "Bluetooth"), 5_000)
    )
    run {
        // экран 1080x2400: QR слева сверху, Bluetooth справа сверху,
        // NFC слева снизу, «Номер» справа снизу — его и надо нажать
        val order = FarePilot.gridOrder(
            listOf(
                540 to 1800, 270 to 1200, 810 to 1200, 270 to 1800
            ),
            2400
        )
        check("сетка карточек: четвёртая — «Номер»", 540 to 1800, order[3])
        check("сетка карточек: первая — QR", 270 to 1200, order[0])
        check("сетка карточек: вторая — Bluetooth", 810 to 1200, order[1])
        check("сетка карточек: третья — NFC", 270 to 1800, order[2])
        check(
            "сетка карточек на другом разрешении",
            540 to 1800,
            FarePilot.gridOrder(listOf(540 to 1800, 1080 to 1200, 360 to 1200, 360 to 1800), 2400)[3]
        )
        check("нулевая высота не роняет сортировку", 4,
            FarePilot.gridOrder(listOf(1 to 1, 2 to 2, 3 to 3, 4 to 4), 0).size)
    }


    println("== Оплата проезда: похожие подписи и стадии ==")
    check("«Номер» точь-в-точь", true, FarePilot.matches("Номер", "Номер"))
    check("«123 Номер» — та же кнопка", true, FarePilot.matches("123 Номер", "Номер"))
    check("«Номер ▸» — та же кнопка", true, FarePilot.matches("Номер ▸", "Номер"))
    check("длинная фраза — не кнопка", false,
        FarePilot.matches("Введите номер с наклейки в салоне автобуса", "Номер"))
    check("«Оплата проезда» не годится как вкладка «Оплата»", false,
        FarePilot.matches("Оплата проезда", "Оплата"))
    check("«Оплата» — вкладка", true, FarePilot.matches("Оплата", "Оплата"))
    check("денежную кнопку не жмём по похожести", false, FarePilot.canClick("Оплатить", "Оплата"))
    check("стадия «ищу оплату»: вижу «Номер» — жму его", FarePilot.Step.OPEN_NUMBER,
        FarePilot.plan(FarePilot.Stage.FIND_PAYMENT, payScreen))
    check("стадия «ищу номер»: та же синяя кнопка больше не нужна", FarePilot.Step.WAIT,
        FarePilot.plan(FarePilot.Stage.FIND_NUMBER,
            FarePilot.Screen(listOf("Отсканируйте QR-код", "QR", "Bluetooth"), false)))
    check("после «Оплаты» переходим к поиску номера", FarePilot.Stage.FIND_NUMBER,
        FarePilot.after(FarePilot.Step.OPEN_PAYMENT))
    check("после «Номер» — заполняем", FarePilot.Stage.FILL, FarePilot.after(FarePilot.Step.OPEN_NUMBER))
    check("после заполнения — конец", FarePilot.Stage.DONE, FarePilot.after(FarePilot.Step.FILL))


    println("== Оплата проезда: слепой поиск кнопки «Номер» ==")
    check("«Номер» — похоже", true, FarePilot.looksLikeNumberLabel("Номер"))
    check("«123 Номер» — похоже", true, FarePilot.looksLikeNumberLabel("123 Номер"))
    check("«Номер билета» — похоже", true, FarePilot.looksLikeNumberLabel("Номер билета"))
    check("длинная подсказка — не кнопка", false,
        FarePilot.looksLikeNumberLabel("Введите номер с наклейки в салоне автобуса"))
    check("денежная фраза — не кнопка", false, FarePilot.looksLikeNumberLabel("Оплата по номеру"))
    check("якорь «QR»", "QR", FarePilot.chipAnchor("QR"))
    check("якорь «Bluetooth»", "Bluetooth", FarePilot.chipAnchor("Bluetooth"))
    check("якорь «NFC»", "NFC", FarePilot.chipAnchor("NFC"))
    check("не якорь", null, FarePilot.chipAnchor("Оплата"))


    println("== WhatsApp: звонок голосом ==")
    check("«позвони по ватсапу Айгуль» — команда", true,
        WaCall.isCommand("позвони по ватсапу Айгуль"))
    check("«позвони в вотсап маме» — команда", true, WaCall.isCommand("позвони в вотсап маме"))
    check("«видеозвонок в ватсап маме» — команда", true,
        WaCall.isCommand("видеозвонок в ватсап маме"))
    check("«позвони маме» — НЕ про WhatsApp", false, WaCall.isCommand("позвони маме"))
    check("«открой ватсап» — не звонок", false, WaCall.isCommand("открой ватсап"))
    check("видео распознано", true, WaCall.video("позвони по видео в ватсап Айгуль"))
    check("аудио — не видео", false, WaCall.video("позвони по ватсапу Айгуль"))
    check("контакт: «позвони по ватсапу Айгуль»", "айгуль",
        WaCall.contactOf("позвони по ватсапу Айгуль")?.lowercase())
    check("контакт: «видеозвонок в ватсап маме»", "маме",
        WaCall.contactOf("видеозвонок в ватсап маме")?.lowercase())
    check("контакт: «позвони в ватсап +7 701 123 45 67» содержит цифры", true,
        WaCall.contactOf("позвони в ватсап +7 701 123 45 67")?.contains("701") ?: false)
    check("контакт не разобран", null, WaCall.contactOf("позвони по ватсапу"))
    check("кнопка аудио найдена", true, WaCall.matchesButton("Звонок", false))
    check("кнопка видео найдена", true, WaCall.matchesButton("Видеозвонок", true))
    check("для аудио видео не годится", false, WaCall.matchesButton("Видеозвонок", false))
    check("для видео аудио не годится", false, WaCall.matchesButton("Звонок", true))
    check("подпись не та", false, WaCall.matchesButton("Отправить", false))
    check("ссылка на чат", "whatsapp://send?phone=77011234567",
        WaCall.chatUri("77011234567"))
    check("веб-ссылка", "https://wa.me/77011234567", WaCall.chatLink("77011234567"))
    check("речь про автозвонок", true, WaCall.speech("Маме", "+7701", false, true).contains("нажимаю"))
    check("речь без спец. возможностей", true,
        WaCall.speech("Маме", "+7701", true, false).contains("сами"))


    println("== WhatsApp: «позвони по видео» без слова WhatsApp ==")
    check("«Позвони маме по видео» — видеозвонок", true, WaCall.isCommand("Позвони маме по видео"))
    check("видео распознано в такой фразе", true, WaCall.video("Позвони маме по видео"))
    check("контакт без «по видео»", "маме",
        WaCall.contactOf("Позвони маме по видео")?.lowercase())
    check("«позвони маме» — обычный звонок, не WhatsApp", false, WaCall.isCommand("позвони маме"))
    check("«видеозвонок в Ватсаппе мама»", true, WaCall.isCommand("видеозвонок в Ватсаппе мама"))
    check("контакт из «видеозвонок в Ватсаппе мама»", "мама",
        WaCall.contactOf("видеозвонок в Ватсаппе мама")?.lowercase())
    check("«Позвони в WhatsApp маме»", true, WaCall.isCommand("Позвони в WhatsApp маме"))
    check("«позвони по видеосвязи Айгуль»", true, WaCall.isCommand("позвони по видеосвязи Айгуль"))
    check("контакт «Айгуль» сохраняет регистр", "Айгуль",
        WaCall.contactOf("позвони по видеосвязи Айгуль"))
    check("сообщение — не звонок", false, WaCall.isCommand("напиши маме в ватсап"))

    println("== Выбор из нескольких контактов: ответ не должен уходить в чат ==")
    check("«второй номер» словами = «2» в имени", 100,
        CallMatch.score("мама второй номер", "Мама 2 номер"))
    check("«третья» = 3", true, CallMatch.score("мама третья", "Мама 3") >= 100)
    check("«пятый номер» = 5", 5, CallMatch.ordinalValue("пятый"))
    check("«второго» = 2", 2, CallMatch.ordinalValue("второго"))
    check("«пятница» — не число", null, CallMatch.ordinalValue("пятница"))
    check("«первомайская» — не число", null, CallMatch.ordinalValue("первомайская"))

    val waContacts = listOf(
        CallMatch.Candidate("Виолетта Мама Максима", "77011110001"),
        CallMatch.Candidate("Гульназ Мама Элхан", "77011110002"),
        CallMatch.Candidate("Мама", "77011110003"),
        CallMatch.Candidate("Мама 2 номер", "77011110004")
    )
    check("«Мама» побеждает без переспроса", "Мама",
        CallMatch.clearWinner("мама", waContacts)?.name)
    check("«мама второй номер» побеждает", "Мама 2 номер",
        CallMatch.clearWinner("мама второй номер", waContacts)?.name)
    check("«мама» двусмысленна только без точного имени", null,
        CallMatch.clearWinner("мам", waContacts))

    println("== Уточнение звонка в WhatsApp держит выбор до ответа ==")
    WaCall.clearChoice()
    check("выбора ещё нет", false, WaCall.hasChoice())
    check("ответ без уточнения ничего не выбирает", null, WaCall.resolveChoice("мама"))
    WaCall.watchChoice(true, listOf(
        WaCall.Candidate("Мама", "77011110003"),
        WaCall.Candidate("Мама 2 номер", "77011110004")
    ))
    check("выбор запомнен", true, WaCall.hasChoice())
    check("видео сохранено в уточнении", true, WaCall.choiceWasVideo())
    check("в подсказке оба контакта", 2, WaCall.choiceNames().size)
    check("нумерация в подсказке", true, WaCall.choicePrompt().startsWith("1) Мама"))
    check("ответ «второму» — второй номер", "77011110004",
        WaCall.resolveChoice("второму")?.number)
    check("ответ «Мама 2 номер» — второй номер", "77011110004",
        WaCall.resolveChoice("мама второй номер")?.number)
    check("ответ «2» — второй номер", "77011110004",
        WaCall.resolveChoice("2")?.number)
    check("чужое имя не выбирает", null, WaCall.resolveChoice("погода на завтра"))
    WaCall.clearChoice()
    check("уточнение снято", false, WaCall.hasChoice())
    check("после снятия видео сброшено", false, WaCall.choiceWasVideo())

    println("== Сеть: где команда другому телефону, а где просто записка ==")
    check("«поставь громкость на максимум» — команда", true,
        NetProtocol.looksLikeCommand("поставь громкость на максимум"))
    check("«громкость на максимум» — команда", true,
        NetProtocol.looksLikeCommand("громкость на максимум"))
    check("«включи фонарик» — команда", true, NetProtocol.looksLikeCommand("включи фонарик"))
    check("«поставь будильник на 7:30» — команда", true,
        NetProtocol.looksLikeCommand("поставь будильник на 7:30"))
    check("«что я скоро буду» — сообщение", false,
        NetProtocol.looksLikeCommand("что я скоро буду"))
    check("«чтобы я не забыл» — сообщение", false,
        NetProtocol.looksLikeCommand("чтобы я не забыл"))
    check("«я задержусь» — сообщение", false, NetProtocol.looksLikeCommand("я задержусь"))
    check("пустое — не команда", false, NetProtocol.looksLikeCommand("   "))
    check("«второй» в адресе — второй телефон", 1, CallMatch.ordinal("втором джарвисе"))
    check("«на втором телефоне» — второй", 1, CallMatch.ordinal("на втором телефоне"))

    println("== «Джарвис» внутри фразы — это адресат, его нельзя съедать ==")
    check("слово убрано в начале", "который час", WakeWords.strip("Джарвис, который час"))
    check("слово убрано в конце", "включи фонарик", WakeWords.strip("включи фонарик, джарвис"))
    check("одно слово убрано", "", WakeWords.strip("Джарвис"))
    check("адресат «второму джарвису» на месте",
        "скажи второму джарвису поставь громкость на максимум",
        WakeWords.removeFromText("скажи второму джарвису поставь громкость на максимум"))
    check("запятая не мешает адресату",
        "передай второму джарвису, что я задержусь",
        WakeWords.removeFromText("передай второму джарвису, что я задержусь"))
    check("«джарвису» в середине живёт", true,
        WakeWords.removeFromText("скажи джарвису привет").contains("джарвису"))
    check("два обращения в начале снимаются", "включи свет",
        WakeWords.removeFromText("Джарвис, джарвис, включи свет"))

    println("== Сеть: «чтобы поставил» — приказ, а не записка ==")
    check("«чтобы поставил громкость»", true,
        NetProtocol.looksLikeCommand("чтобы поставил громкость на максимум"))
    check("«чтобы ты поставил громкость»", true,
        NetProtocol.looksLikeCommand("чтобы ты поставил громкость на максимум"))
    check("«поставил громкость»", true, NetProtocol.looksLikeCommand("поставил громкость на максимум"))
    check("«включил фонарик»", true, NetProtocol.looksLikeCommand("включил фонарик"))
    check("«покажи погоду»", true, NetProtocol.looksLikeCommand("покажи погоду"))
    check("«чтобы я не забыл» — записка", false, NetProtocol.looksLikeCommand("чтобы я не забыл"))
    check("«что я задержусь» — записка", false, NetProtocol.looksLikeCommand("что я задержусь"))
    check("«чтобы» без действия", false, NetProtocol.looksLikeCommand("чтобы"))

    println("== Сеть: адресат без слова «на» ==")
    check("«скажи второму поставь громкость»",
        "второму" to "поставь громкость на максимум",
        NetProtocol.peerTarget("скажи второму поставь громкость на максимум"))
    check("«второму джарвису громкость на максимум»",
        "второму" to "громкость на максимум",
        NetProtocol.peerTarget("второму джарвису громкость на максимум"))
    check("«скажи второму джарвису поставь громкость»",
        "второму" to "поставь громкость на максимум",
        NetProtocol.peerTarget("скажи второму джарвису поставь громкость на максимум"))
    check("записка «скажи второму, что я задержусь»",
        "второму" to "что я задержусь",
        NetProtocol.peerTarget("скажи второму, что я задержусь"))
    check("«всем джарвисам» — не адресат", null,
        NetProtocol.peerTarget("скажи всем джарвисам собраться через десять минут"))
    check("«второй раз» — не телефон", null, NetProtocol.peerTarget("второй раз скажи"))
    check("«скажи маме» — не телефон", null, NetProtocol.peerTarget("скажи маме что я еду"))
    check("«поставь громкость» — не телефон", null,
        NetProtocol.peerTarget("поставь громкость на максимум"))
    check("адресат без текста", null, NetProtocol.peerTarget("скажи второму"))

    println("== Погода: «на завтра» — это день, а не город ==")
    check("«погода на завтра» — период", Forecast.Range.TOMORROW,
        Forecast.rangeOf("погода на завтра"))
    check("«погода на завтра» — города нет", null, Forecast.cityOf("погода на завтра"))
    check("«какая погода завтра» — период", Forecast.Range.TOMORROW,
        Forecast.rangeOf("какая погода завтра"))
    check("«погода послезавтра»", Forecast.Range.DAY_AFTER, Forecast.rangeOf("погода послезавтра"))
    check("«погода на неделю»", Forecast.Range.WEEK, Forecast.rangeOf("погода на неделю"))
    check("«погода на 7 дней»", Forecast.Range.WEEK, Forecast.rangeOf("погода на 7 дней"))
    check("«погода на три дня»", Forecast.Range.THREE, Forecast.rangeOf("погода на три дня"))
    check("«погода в субботу»", Forecast.Range.WEEKDAY, Forecast.rangeOf("погода в субботу"))
    check("«погода в среду» — среда", 3, Forecast.weekdayOf("погода в среду"))
    check("«погода в воскресенье» — 7", 7, Forecast.weekdayOf("погода в воскресенье"))
    check("«будет ли дождь завтра»", Forecast.Range.TOMORROW,
        Forecast.rangeOf("будет ли дождь завтра"))
    check("«погода» без периода — текущая", Forecast.Range.NOW, Forecast.rangeOf("какая погода"))
    check("«погода в Алматы» — город", "Алматы", Forecast.cityOf("погода в Алматы"))
    check("«погода в Алматы на завтра» — город", "Алматы",
        Forecast.cityOf("погода в Алматы на завтра"))
    check("«погода на неделю в Астане» — город", "Астане",
        Forecast.cityOf("погода на неделю в Астане"))
    check("«какая температура на улице» — города нет", null,
        Forecast.cityOf("какая температура на улице"))

    val json = """
        {"daily":{"time":["2026-12-24","2026-12-25","2026-12-26"],
        "weather_code":[3,61,0],"temperature_2m_max":[5.4,-2.6,7.0],
        "temperature_2m_min":[-3.2,-9.8,1.1],"precipitation_probability_max":[10,80,0]}}
    """.trimIndent()
    val days = Forecast.daysFromJson(json)
    check("дней в прогнозе", 3, days.size)
    check("завтра — дождь", 61, days[1].code)
    check("днём завтра −2.6 → -2", -2, days[1].tMax)
    check("ночью завтра −9.8 → -9", -9, days[1].tMin)
    check("осадки завтра", 80, days[1].rain)
    check("описание дождя", "небольшой дождь", Forecast.describe(61))
    check("описание ясно", "ясно", Forecast.describe(0))
    check("описание грозы", "гроза", Forecast.describe(95))
    check("метка дня 0 — сегодня", "сегодня", Forecast.dayLabel(days[0], 0))
    check("метка дня 1 — завтра", "завтра", Forecast.dayLabel(days[1], 1))
    check("26 декабря", "26 декабря", Forecast.monthDay("2026-12-26"))
    val withNulls = """
        {"daily":{"time":["2026-12-24","2026-12-25","2026-12-26"],
        "weather_code":[3,61,0],"temperature_2m_max":[5.4,null,7.0],
        "temperature_2m_min":[-3.2,-9.8,1.1],"precipitation_probability_max":[null,80,0]}}
    """.trimIndent()
    val nullable = Forecast.daysFromJson(withNulls)
    check("null не сдвигает дни", 3, nullable.size)
    check("null в максимуме не ломает соседей", 7, nullable[2].tMax)
    check("null в осадках — «нет данных»", -1, nullable[0].rain)

    val tomorrow = Forecast.speech(days, Forecast.Range.TOMORROW, null, "Алматы")
    check("ответ на завтра содержит день", true, tomorrow.contains("Завтра"))
    check("ответ на завтра содержит дождь", true, tomorrow.contains("небольшой дождь"))
    check("ответ на завтра содержит осадки", true, tomorrow.contains("80%"))
    check("ответ на завтра содержит город", true, tomorrow.contains("в Алматы"))
    check("неделя перечисляет дни", true,
        Forecast.speech(days, Forecast.Range.WEEK, null, null).contains("послезавтра"))
    check("пустой прогноз — честный текст", true,
        Forecast.speech(emptyList(), Forecast.Range.TOMORROW, null, null).contains("Не разобрал"))
    check("координаты из геокодера", 43.25 to 76.95,
        Forecast.coordsFromJson("""{"results":[{"name":"Алматы","latitude":43.25,"longitude":76.95}]}"""))
    check("город из геокодера", "Алматы",
        Forecast.placeFromJson("""{"results":[{"name":"Алматы","latitude":43.25,"longitude":76.95}]}"""))

    println("== Входящие звонки WhatsApp: ответить, отклонить, положить ==")
    run {
        val screen = listOf("Мама", "Входящий звонок WhatsApp", "Ответить", "Отклонить")
        check("экран входящего узнан", WaCallIncoming.Call.RINGING,
            WaCallIncoming.screen(screen))
        check("имя звонящего — Мама", "Мама", WaCallIncoming.caller(screen))
        check("экран разговора узнан", WaCallIncoming.Call.ACTIVE,
            WaCallIncoming.screen(listOf("Мама", "Завершить звонок", "Микрофон выключен")))
        check("чат — не звонок", WaCallIncoming.Call.NONE,
            WaCallIncoming.screen(listOf("Мама", "Ответить", "Сообщение")))
        check("обычный экран — не звонок", WaCallIncoming.Call.NONE,
            WaCallIncoming.screen(listOf("Чаты", "Статусы", "Звонки")))
        check("имя не из кнопки", "", WaCallIncoming.caller(listOf("Ответить", "Отклонить")))
        check("английские кнопки", WaCallIncoming.Call.RINGING,
            WaCallIncoming.screen(listOf("Answer", "Decline", "Incoming call")))
    }
    check("«ответить» на входящем", WaCallIncoming.Action.ANSWER,
        WaCallIncoming.said("ответить", ringing = true, inCall = false))
    check("«приступай» — тоже ответ", WaCallIncoming.Action.ANSWER,
        WaCallIncoming.said("приступай", ringing = true, inCall = false))
    check("«да» на «Ответить?»", WaCallIncoming.Action.ANSWER,
        WaCallIncoming.said("да", ringing = true, inCall = false))
    check("«отклони» — сброс", WaCallIncoming.Action.DECLINE,
        WaCallIncoming.said("отклони", ringing = true, inCall = false))
    check("«не отвечай» — сброс", WaCallIncoming.Action.DECLINE,
        WaCallIncoming.said("не отвечай", ringing = true, inCall = false))
    check("«нет» на «Ответить?» — сброс", WaCallIncoming.Action.DECLINE,
        WaCallIncoming.said("нет", ringing = true, inCall = false))
    check("«положи звонок» — завершить", WaCallIncoming.Action.HANGUP,
        WaCallIncoming.said("положи звонок", ringing = false, inCall = true))
    check("«положи трубку» — завершить", WaCallIncoming.Action.HANGUP,
        WaCallIncoming.said("положи трубку", ringing = false, inCall = true))
    check("«сбрось» в разговоре — завершить", WaCallIncoming.Action.HANGUP,
        WaCallIncoming.said("сбрось", ringing = false, inCall = true))
    check("«сбрось» на входящем — отклонить", WaCallIncoming.Action.DECLINE,
        WaCallIncoming.said("сбрось", ringing = true, inCall = false))
    check("посторонняя фраза — не команда", WaCallIncoming.Action.NONE,
        WaCallIncoming.said("какая погода", ringing = true, inCall = false))
    check("«положи книгу» — не трубка", WaCallIncoming.Action.NONE,
        WaCallIncoming.said("положи книгу на стол", ringing = false, inCall = true))
    check("без звонка «да» — не команда", WaCallIncoming.Action.NONE,
        WaCallIncoming.said("да", ringing = false, inCall = false))
    check("объявление называет имя", true,
        WaCallIncoming.announce("Мама").contains("Мама") &&
            WaCallIncoming.announce("Мама").contains("Ответить"))
    check("объявление без имени не врёт", true,
        WaCallIncoming.announce("").contains("неизвестный"))
    check("просьба без службы честная", true,
        WaCallIncoming.needServiceSpeech().contains("спец"))

    println("== Сеть: журнал не читаем вслух ==")
    run {
        val now = 1_000_000L
        check("первое сообщение объявляем", true,
            NetSpeech.decide(now, emptyList(), false).speak)
        check("повтор не объявляем", false,
            NetSpeech.decide(now, emptyList(), true).speak)
        check("пачка — молчим", false,
            NetSpeech.decide(now, listOf(now - 1_000), false).speak)
        check("пачка отмечена как «слишком часто»", "слишком часто",
            NetSpeech.decide(now, listOf(now - 1_000), false).reason)
        check("через пять секунд — можно", true,
            NetSpeech.decide(now, listOf(now - 5_000), false).speak)
        check("четвёртое за минуту — молчим", false,
            NetSpeech.decide(
                now, listOf(now - 50_000, now - 40_000, now - 30_000), false
            ).speak)
        check("старые объявления окно не держат", true,
            NetSpeech.decide(
                now, listOf(now - 300_000, now - 290_000, now - 280_000), false
            ).speak)
        check("будущее в списке не мешает", true,
            NetSpeech.decide(now, listOf(now + 5_000), false).speak)
        check("пачка в журнале подписана", true,
            NetSpeech.heldSpeech(3).contains("3"))
        check("пустая пачка — пустая строка", "", NetSpeech.heldSpeech(0))
        check("окно повтора — десять минут", 600_000L, NetSpeech.DUPLICATE_MS)
    }

    println("== Глобальная сеть: проброс порта на роутере (UPnP) ==")
    run {
        val ssdp = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=120\r\n" +
            "LOCATION: http://192.168.1.1:5000/rootDesc.xml\r\nST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\n"
        check("адрес описания из SSDP", "http://192.168.1.1:5000/rootDesc.xml",
            NetUpnp.parseLocation(ssdp))
        check("в мусоре адреса нет", null, NetUpnp.parseLocation("HTTP/1.1 404 Not Found"))

        val desc = """<?xml version="1.0"?>
<root><device><deviceList><device><serviceList><service>
<serviceType>urn:schemas-upnp-org:service:WANIPConnection:1</serviceType>
<controlURL>/ctl/IPConn</controlURL>
</service></serviceList></device></deviceList></device></root>"""
        check("служба проброса найдена",
            "urn:schemas-upnp-org:service:WANIPConnection:1", NetUpnp.serviceTypeOf(desc))
        check("без UPnP службы — null", null,
            NetUpnp.serviceTypeOf("<root><device>IAD</device></root>"))
        check("адрес управления", "http://192.168.1.1:5000/ctl/IPConn",
            NetUpnp.controlUrlOf(desc, "http://192.168.1.1:5000/rootDesc.xml"))
        check("относительный адрес от каталога", "http://192.168.1.1:5000/a/x",
            NetUpnp.resolve("http://192.168.1.1:5000/a/rootDesc.xml", "x"))
        check("абсолютный адрес не трогаем", "http://10.0.0.1:80/c",
            NetUpnp.resolve("http://192.168.1.1:5000/rootDesc.xml", "http://10.0.0.1:80/c"))

        val body = NetUpnp.soapAddMapping(
            "urn:schemas-upnp-org:service:WANIPConnection:1", 47811, "192.168.1.42", 7200
        )
        check("в запросе порт", true, body.contains("<NewExternalPort>47811</NewExternalPort>"))
        check("в запросе адрес телефона", true,
            body.contains("<NewInternalClient>192.168.1.42</NewInternalClient>"))
        check("в запросе TCP", true, body.contains("<NewProtocol>TCP</NewProtocol>"))
        check("в запросе срок", true, body.contains("<NewLeaseDuration>7200</NewLeaseDuration>"))
        check("в запросе служба", true,
            body.contains("xmlns:u=\"urn:schemas-upnp-org:service:WANIPConnection:1\""))

        check("внешний адрес из ответа роутера", "203.0.113.7",
            NetUpnp.parseExternalIp(
                "<NewExternalIPAddress>203.0.113.7</NewExternalIPAddress>"
            ))
        check("пустой внешний адрес не выдумываем", "",
            NetUpnp.parseExternalIp("<NewExternalIPAddress></NewExternalIPAddress>"))
        check("код ошибки роутера", "718",
            NetUpnp.errorCode("<errorCode>718</errorCode><errorDescription>ConflictInMappingEntry</errorDescription>"))
        check("ошибки нет — пусто", "", NetUpnp.errorCode("<ok/>"))

        check("домашний адрес", true, NetUpnp.isPrivateIp("192.168.1.42"))
        check("десяточная сеть", true, NetUpnp.isPrivateIp("10.8.0.2"))
        check("172.16–31", true, NetUpnp.isPrivateIp("172.20.10.1"))
        check("внешний адрес — не домашний", false, NetUpnp.isPrivateIp("203.0.113.7"))
        check("172.32 — уже внешний", false, NetUpnp.isPrivateIp("172.32.0.1"))
        check("мусор — не адрес", false, NetUpnp.isPrivateIp("не адрес"))
        check("IPv4 проверка", true, NetUpnp.looksLikeIp("8.8.8.8"))
        check("IPv6 проверка", true, NetUpnp.looksLikeIp("2a00:1450:4001:80f::200e"))
        check("страница вместо адреса", false, NetUpnp.looksLikeIp("<html>error</html>"))
    }

    println("== Сеть через туннель: роутер не трогаем ==")
    run {
        check("Tailscale-адрес", true, NetTunnel.isTailscale("100.101.102.103"))
        check("100.128 — уже не Tailscale", false, NetTunnel.isTailscale("100.128.0.1"))
        check("домашний адрес", true, NetTunnel.isLan("192.168.1.42"))
        check("интерфейс tailscale0 — туннель", NetTunnel.Kind.TUNNEL,
            NetTunnel.kindOf("tailscale0", "100.101.1.5"))
        check("WireGuard по имени — туннель", NetTunnel.Kind.TUNNEL,
            NetTunnel.kindOf("wg0", "10.7.0.2"))
        check("ZeroTier по имени — туннель", NetTunnel.Kind.TUNNEL,
            NetTunnel.kindOf("ztabcdef", "10.144.0.9"))
        check("100.x без имени — туннель", NetTunnel.Kind.TUNNEL,
            NetTunnel.kindOf("eth0", "100.70.0.1"))
        check("wlan0 — домашняя сеть", NetTunnel.Kind.LAN,
            NetTunnel.kindOf("wlan0", "192.168.0.15"))
        check("публичный адрес — прочее", NetTunnel.Kind.OTHER,
            NetTunnel.kindOf("wlan0", "203.0.113.9"))
        check("имя туннеля: Tailscale", "Tailscale", NetTunnel.label("tailscale0"))
        check("имя туннеля: WireGuard", "WireGuard", NetTunnel.label("wg0"))
        check("имя туннеля: общий VPN", "VPN", NetTunnel.label("tun0"))

        val items = listOf(
            NetTunnel.Item("wlan0", "192.168.0.15", NetTunnel.Kind.LAN),
            NetTunnel.Item("tailscale0", "100.101.1.5", NetTunnel.Kind.TUNNEL),
            NetTunnel.Item("rmnet0", "10.1.2.3", NetTunnel.Kind.LAN)
        )
        check("для приглашения берём туннель", "100.101.1.5", NetTunnel.best(items)?.ip)
        check("без туннеля — домашняя сеть", "192.168.0.15",
            NetTunnel.best(items.filter { it.kind != NetTunnel.Kind.TUNNEL })?.ip)
        check("пустой список — ничего", null, NetTunnel.best(emptyList()))
        check("объяснение про роутер", true, NetTunnel.explain().contains("Роутер трогать"))
        check("объяснение называет Tailscale", true, NetTunnel.explain().contains("Tailscale"))
        check("объяснение про cloudflared", true,
            NetTunnel.explain().contains("cloudflared"))
    }

    println("== Голосовые в сети: AAC вместо WAV ==")
    run {
        val f5 = 1_000
        val head = VoiceNote.adtsHeader(f5)
        check("ADTS: семь байт заголовка", 7, head.size)
        check("ADTS: синхрослово", 0xFF, head[0].toInt() and 0xFF)
        check("ADTS: MPEG-4 без CRC", 0xF1, head[1].toInt() and 0xFF)
        // профиль AAC-LC (1) в старших двух битах третьего байта
        check("ADTS: профиль LC", 1, (head[2].toInt() shr 6) and 0x3)
        check("ADTS: частота 16 кГц (индекс 8)", 8, (head[2].toInt() shr 2) and 0xF)
        check("ADTS: моно", 1, ((head[2].toInt() and 0x1) shl 2) or ((head[3].toInt() shr 6) and 0x3))
        val lenFromHeader = ((head[3].toInt() and 0x3) shl 11) or
            ((head[4].toInt() and 0xFF) shl 3) or ((head[5].toInt() shr 5) and 0x7)
        check("ADTS: длина кадра с заголовком", f5 + 7, lenFromHeader)

        // пять секунд речи: WAV 32 КБ/с против AAC 24 кбит/с
        val wav5 = 5 * 32_000
        val wavWire = wav5 + wav5 / 3 + 4
        val aacWire = VoiceNote.wireEstimate(5)
        check("AAC: пять секунд — около 20 КБ", true, aacWire in 19_000..21_000)
        check("было 213 КБ — стало в десять раз меньше", true, wavWire / aacWire >= 9)
        check("пустая запись не врёт", 4, VoiceNote.wireEstimate(0))
        check("отрицательная длительность безопасна", 4, VoiceNote.wireEstimate(-3))
        check("WAV-записи 15 секунд больше лимита 400 КБ в сети", true,
            15 * 32_000 > 400_000)
        check("AAC 15 секунд — далеко под лимитом", true,
            VoiceNote.wireEstimate(15) < 100_000)
    }

    println("== Созвон в сети: экран второго телефона и голос ==")
    run {
        val m = NetStream.pick(1080, 2400)
        check("картинка ужимается до 540", 540, m.width)
        check("пропорции экрана сохранены", true, m.height in 1100..1250)
        check("качество кадра 45", 45, m.quality)
        check("не чаще двух кадров в секунду", 2, m.fps)
        check("странный размер экрана не роняет", 540, NetStream.pick(0, 0).width)
        check("интервал кадров при 2 к/с", 500L, NetStream.frameInterval(2))
        check("интервал кадров при 10 к/с не меньше 500", 500L, NetStream.frameInterval(10))
        check("интервал при нуле — 1 кадр/с", 1000L, NetStream.frameInterval(0))
        check("кадр 300 КБ — слишком большой", true, NetStream.frameTooBig(300_000))
        check("кадр 40 КБ — в норме", false, NetStream.frameTooBig(40_000))
        // Настоящая причина «чёрного экрана» в созвоне: служба снимала кадр в
        // 1280 точек и 65 %, это 250-400 КБ — больше предела сети, и каждый
        // кадр отбрасывался. Для созвона просим 540 и 45 %.
        check("для созвона просим 540 точек", 540, NetStream.pick(1080, 2400).width)
        check("и качество 45", 45, NetStream.pick(1080, 2400).quality)
        check("сторона кадра ограничена сверху", 1920, NetStream.shotSide(5000))
        check("сторона кадра ограничена снизу", 320, NetStream.shotSide(10))
        check("качество ограничено сверху", 95, NetStream.shotQuality(100))
        check("качество ограничено снизу", 20, NetStream.shotQuality(1))
        check("разумные значения не меняются", 540, NetStream.shotSide(540))
        check("качество 45 не меняется", 45, NetStream.shotQuality(45))
        check("пустой кадр не отправляем", true, NetStream.frameTooBig(0))
        check("кусок голоса 100 мс", 3_200, NetStream.audioChunkBytes())
        check("100 мс из 3200 байт", 100, NetStream.audioChunkMs(3_200))
        check("пустой кусок — 0 мс", 0, NetStream.audioChunkMs(0))
        check("кадр пора через 500 мс", true, NetStream.frameDue(1_000, 500, 2))
        check("кадра ещё не пора", false, NetStream.frameDue(1_000, 600, 2))
        check("зов ждёт ответа", true, NetStream.ringing(10_000, 0))
        check("зов истёк через 45 секунд", false, NetStream.ringing(46_000, 0))
        check("принять можно со входящего", true,
            NetStream.canAccept(NetStream.State.RINGING))
        check("принять нельзя во время разговора", false,
            NetStream.canAccept(NetStream.State.ACTIVE))
        check("входящий переводит в RINGING", NetStream.State.RINGING,
            NetStream.onInvite(NetStream.State.IDLE))
        check("второй входящий не сбивает разговор", NetStream.State.ACTIVE,
            NetStream.onInvite(NetStream.State.ACTIVE))
        check("после согласия — ACTIVE", NetStream.State.ACTIVE, NetStream.onAccept())
        check("объявление созвона называет имя", true,
            NetStream.incomingSpeech("v2424").contains("v2424"))
        check("объявление спрашивает «Ответить?»", true,
            NetStream.incomingSpeech("v2424").contains("Ответить"))
        check("нет разрешения на экран — честно", true,
            NetStream.noScreenSpeech().contains("разрешения"))
        check("узел не в сети — честно", true,
            NetStream.offlineSpeech("v2424").contains("не в сети"))
        check("строка состояния: зов", true,
            NetStream.statusLine(NetStream.State.CALLING, "v2424", false).contains("Созываю"))
        check("строка состояния: на связи", true,
            NetStream.statusLine(NetStream.State.ACTIVE, "v2424", false).contains("На связи"))
        check("строка состояния: микрофон выключен", true,
            NetStream.statusLine(NetStream.State.ACTIVE, "v2424", true).contains("микрофон"))
        check("строка состояния: входящий", true,
            NetStream.statusLine(NetStream.State.RINGING, "v2424", false).contains("Ответить"))
    }

    println("== Голосовые: приём без ложных дублей и подтверждение доставки ==")
    run {
        val now = 1_700_000_000_000L
        // Главная причина «голосовые не доходят»: раньше дубль определяли по
        // тексту «голосовое сообщение, 5 сек.», и все записи одинаковой длины
        // от одного устройства молча отбрасывались.
        val first = NetProtocol.voiceMark("dev-a-1000", now)
        check("первое голосовое — новое", true,
            NetProtocol.voiceIsNew(emptyList(), "dev-a-1000"))
        check("то же голосовое — повтор", false,
            NetProtocol.voiceIsNew(listOf(first), "dev-a-1000"))
        check("второе голосовое той же длины — НОВОЕ", true,
            NetProtocol.voiceIsNew(listOf(first), "dev-a-2000"))
        check("метка несёт время", true, first.endsWith("|$now"))
        check("старая метка выбрасывается", 0,
            NetProtocol.freshVoiceMarks(listOf(NetProtocol.voiceMark("x", now - 3_600_000)), now).size)
        check("свежая метка остаётся", 1,
            NetProtocol.freshVoiceMarks(listOf(first), now + 60_000).size)
        check("битая метка не ломает разбор", 0,
            NetProtocol.freshVoiceMarks(listOf("мусор"), now).size)
        check("пустой опознаватель — не повод отбрасывать", true,
            NetProtocol.voiceIsNew(listOf(first), ""))

        // повтор из очереди помечен — только его можно считать дублем
        val replay = NetProtocol.make(
            NetProtocol.Type.TEXT_MESSAGE, "a", "b",
            mapOf(NetProtocol.Field.TEXT to "привет", NetProtocol.Field.AUTO to "1")
        )
        check("повтор из очереди распознан", true, NetProtocol.isReplay(replay))
        val live = NetProtocol.make(
            NetProtocol.Type.TEXT_MESSAGE, "a", "b",
            mapOf(NetProtocol.Field.TEXT to "привет")
        )
        check("живое сообщение не считается повтором", false, NetProtocol.isReplay(live))

        // подтверждение доставки и опознаватель переживают кодирование
        val voice = NetProtocol.make(
            NetProtocol.Type.VOICE_MESSAGE, "a", "b",
            mapOf(
                NetProtocol.Field.AUDIO to "AAAA", NetProtocol.Field.FORMAT to "aac",
                NetProtocol.Field.SECONDS to "5", NetProtocol.Field.VID to "a-42"
            )
        )
        val back = NetProtocol.decode(NetProtocol.encode(voice))
        check("тип голосового сохранился", NetProtocol.Type.VOICE_MESSAGE, back?.type)
        check("опознаватель сохранился", "a-42", back?.field(NetProtocol.Field.VID))
        check("формат сохранился", "aac", back?.field(NetProtocol.Field.FORMAT))
        val ack = NetProtocol.make(
            NetProtocol.Type.VOICE_ACK, "b", "a",
            mapOf(
                NetProtocol.Field.OK to "1", NetProtocol.Field.SIZE to "15360",
                NetProtocol.Field.VID to "a-42"
            )
        )
        val ackBack = NetProtocol.decode(NetProtocol.encode(ack))
        check("подтверждение разбирается", NetProtocol.Type.VOICE_ACK, ackBack?.type)
        check("размер в подтверждении", "15360", ackBack?.field(NetProtocol.Field.SIZE))
        check("подтверждение ссылается на голосовое", "a-42",
            ackBack?.field(NetProtocol.Field.VID))
    }

    println("== Касание по координатам: «нажми 300 800» ==")
    run {
        val a = TapParse.parse("нажми 300 800")
        check("координаты разобраны", 300, a?.x)
        check("вторая координата", 800, a?.y)
        check("это пиксели, а не доли", false, a?.relative)
        check("описание точки", true, a?.describe()?.contains("300") ?: false)

        check("с запятой", 300, TapParse.parse("нажми по координатам 300, 800")?.x)
        check("через «на»", 800, TapParse.parse("тапни 300 на 800")?.y)
        check("через x", 800, TapParse.parse("нажми 300x800")?.y)
        check("лишние слова не мешают", 54, TapParse.parse("Джарвис, нажми пожалуйста 54 67")?.x)
        check("верхний регистр", 120, TapParse.parse("НАЖМИ 120 340")?.x)

        val pct = TapParse.parse("нажми 40% 70%")
        check("доли экрана", true, pct?.relative)
        check("доля по ширине", true, kotlin.math.abs((pct?.fx ?: 0.0) - 0.4) < 0.001)
        check("доля по высоте", true, kotlin.math.abs((pct?.fy ?: 0.0) - 0.7) < 0.001)
        check("процентами словами", true, TapParse.parse("нажми 50 процентов 80 процентов")?.relative)

        val center = TapParse.parse("нажми в центре")
        check("центр экрана", 0.5, center?.fx)
        check("центр по высоте", 0.5, center?.fy)
        val br = TapParse.parse("нажми справа внизу")
        check("справа внизу по ширине", 0.85, br?.fx)
        check("справа внизу по высоте", 0.85, br?.fy)

        check("без глагола — не команда", null, TapParse.parse("300 800"))
        check("просто болтовня", null, TapParse.parse("что такое нажатие"))
        check("одно число — не точка", null, TapParse.parse("нажми 300"))
        check("слишком далеко — отказ", null, TapParse.parse("нажми 99999 800"))
        check("пустая строка", null, TapParse.parse(""))
        check("подсказка про координаты", true, TapParse.hint().contains("300 800"))
    }

    println("== Кнопка «Номер»: касание по точкам внутри кнопки ==")
    run {
        // Кнопка 400x200 в точке (400, 1000). Попытки идут по её точкам,
        // чтобы промах по центру не значил «не нажимается».
        val pts = FarePilot.touchPoints(400, 1000, 800, 1200)
        check("точек пять", 5, pts.size)
        check("первая — центр", 600 to 1100, pts[0])
        check("вторая — левее центра", 500 to 1100, pts[1])
        check("третья — правее центра", 700 to 1100, pts[2])
        check("четвёртая — выше центра", 600 to 1050, pts[3])
        check("пятая — ниже центра", 600 to 1150, pts[4])
        check("все точки внутри кнопки", true, pts.all { it.first in 400..800 && it.second in 1000..1200 })
        check("пустой прямоугольник — нет точек", 0, FarePilot.touchPoints(10, 10, 10, 200).size)
        check("перевёрнутый прямоугольник — нет точек", 0, FarePilot.touchPoints(500, 500, 100, 100).size)
        check("попыток не больше трёх", 3, FarePilot.MAX_TOUCH_TRIES)
        // «Номер» виден в дереве — план говорит нажимать именно его
        val scanner = FarePilot.Screen(listOf("QR", "Bluetooth", "NFC", "Номер"), false, false)
        check("план: жать «Номер»", FarePilot.Step.OPEN_NUMBER,
            FarePilot.plan(FarePilot.Stage.FIND_NUMBER, scanner))
        // кнопка «Номер» появилась, но поле ещё не открылось — стадию не двигаем
        check("номер в дереве без поля — снова OPEN_NUMBER", FarePilot.Step.OPEN_NUMBER,
            FarePilot.plan(FarePilot.Stage.FILL, FarePilot.Screen(listOf("Номер"), false, false)))
        check("денежную кнопку не жмём", false, FarePilot.canClick("Оплатить", "Оплата"))
    }

    println("")
    println("пройдено: $passed, провалено: $failed")
    if (failed > 0) kotlin.system.exitProcess(1)
}
