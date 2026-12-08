package app.tuyacontrol.nartis

import com.pivotaccess.dlmscosem.apdu.DataObject
import com.pivotaccess.dlmscosem.apdu.DlmsDataType

/** Один интервал дневного профиля: с какого времени действует какая зона. */
data class TariffEntry(val from: String, val zone: String)

/** Дневной профиль: набор интервалов для одного day_id. */
data class TariffDay(val dayId: Int, val entries: List<TariffEntry>) {
    fun zones(): List<String> = entries.map { it.zone }.distinct()
    fun describe(): String = entries.joinToString(", ") { "${it.from} → ${it.zone}" }
}

/**
 * Тарифное расписание из activity calendar (класс 20, OBIS 0.0.13.0.0.255).
 *
 * Разбор намеренно терпимый: у разных прошивок НАРТИС структура немного
 * отличается, поэтому всё, что не распозналось, просто пропускается,
 * а сырой ответ пишется в журнал.
 */
data class TariffCalendar(
    val seasonCount: Int,
    val weekProfileCount: Int,
    val seasonStarts: List<String> = emptyList(),
    /** День недели (Пн..Вс) → day_id. */
    val weekDays: List<Pair<String, Int>> = emptyList(),
    val days: List<TariffDay> = emptyList(),
    val passiveDays: List<TariffDay> = emptyList(),
) {

    /** Зоны, которые реально встречаются в активном расписании, по порядку. */
    val zones: List<String>
        get() = days.flatMap { it.zones() }.distinct().sorted()

    /** Зоны, которые есть в пассивном (неактивированном) расписании. */
    val passiveZones: List<String>
        get() = passiveDays.flatMap { it.zones() }.distinct().sorted()

    val zoneCount: Int get() = zones.size

    /** Короткая строка для уведомления. */
    fun summary(): String {
        if (days.isEmpty() && zoneCount == 0) return "Тарифное расписание: не прочитано"
        val text = buildString {
            append("Тарифная сетка: ")
            append(pluralZones(zoneCount))
            if (zoneCount > 0) append(" (${zones.joinToString(", ")})")
        }
        val extra = passiveZones.filter { it !in zones }
        return if (extra.isNotEmpty()) {
            "$text; в пассивном: ${pluralZones(passiveZones.size)}"
        } else {
            text
        }
    }

    /** Подробности для журнала: неделя, дни, интервалы. */
    fun details(): String {
        val lines = mutableListOf<String>()
        lines += "Календарь: сезонов $seasonCount, недельных профилей $weekProfileCount, дневных профилей ${days.size}"
        if (seasonStarts.isNotEmpty()) lines += "Сезоны начинаются: ${seasonStarts.joinToString(", ")}"
        if (weekDays.isNotEmpty()) {
            lines += "Неделя: " + weekDays.joinToString(", ") { "${it.first}=д${it.second}" }
        }
        for (day in days) {
            lines += "День ${day.dayId}: ${day.describe()}"
        }
        if (passiveDays.isNotEmpty()) {
            for (day in passiveDays) {
                lines += "Пассивно, день ${day.dayId}: ${day.describe()}"
            }
        }
        return lines.joinToString("\n")
    }

    companion object {

        private val WEEKDAY_NAMES = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")

        fun pluralZones(count: Int): String = when {
            count % 10 == 1 && count % 100 != 11 -> "$count зона"
            count % 10 in 2..4 && count % 100 !in 12..14 -> "$count зоны"
            else -> "$count зон"
        }

        /**
         * Собирает расписание из атрибутов activity calendar.
         *
         * @param seasons атрибут 3 — season_profile_active
         * @param week    атрибут 4 — week_profile_active
         * @param day     атрибут 5 — day_profile_active
         * @param passiveDay атрибут 9 — day_profile_passive (может быть null или ошибкой)
         */
        fun parse(
            seasons: DataObject?,
            week: DataObject?,
            day: DataObject?,
            passiveDay: DataObject? = null,
        ): TariffCalendar {
            val seasonList = asList(seasons)
            val weekList = asList(week)
            val dayList = asList(day)
            return TariffCalendar(
                seasonCount = seasonList.size,
                weekProfileCount = weekList.size,
                seasonStarts = parseSeasonStarts(seasonList),
                weekDays = parseWeekDays(weekList),
                days = parseDays(dayList),
                passiveDays = parseDays(asList(passiveDay)),
            )
        }

        private fun parseSeasonStarts(seasons: List<DataObject>): List<String> {
            val out = mutableListOf<String>()
            for (season in seasons) {
                val parts = asList(season)
                val start = parts.getOrNull(1)
                val text = dateTimeText(start)
                if (text != null) out += text
            }
            return out
        }

        private fun parseWeekDays(weeks: List<DataObject>): List<Pair<String, Int>> {
            val first = weeks.firstOrNull() ?: return emptyList()
            val parts = asList(first)
            // [0] — имя профиля, далее Пн..Вс
            val out = mutableListOf<Pair<String, Int>>()
            for ((index, name) in WEEKDAY_NAMES.withIndex()) {
                val id = numberOrNull(parts.getOrNull(index + 1)) ?: continue
                out += name to id.toInt()
            }
            return out
        }

        private fun parseDays(days: List<DataObject>): List<TariffDay> {
            val out = mutableListOf<TariffDay>()
            for (entry in days) {
                val parts = asList(entry)
                if (parts.size < 2) continue
                val dayId = numberOrNull(parts[0])?.toInt() ?: continue
                val schedule = asList(parts[1])
                val intervals = mutableListOf<TariffEntry>()
                for (item in schedule) {
                    val pair = asList(item)
                    if (pair.size < 2) continue
                    val from = timeText(pair[0]) ?: continue
                    val zone = zoneText(pair[1]) ?: continue
                    intervals += TariffEntry(from, zone)
                }
                out += TariffDay(dayId, intervals)
            }
            return out
        }

        private fun asList(value: DataObject?): List<DataObject> {
            if (value == null) return emptyList()
            return try {
                if (value.isComposite) value.list else listOf(value)
            } catch (e: Exception) {
                emptyList()
            }
        }

        private fun numberOrNull(value: DataObject?): Long? {
            if (value == null) return null
            return try {
                value.longOrNull
            } catch (e: Exception) {
                null
            }
        }

        /**
         * Время начала интервала. Бывает тег TIME (4 байта), octet-string тех же
         * 4 байт или строка вида "07:00".
         */
        private fun timeText(value: DataObject?): String? {
            if (value == null) return null
            return try {
                when {
                    value.type == DlmsDataType.TIME -> hhmm(value.timeBytes)
                    value.isBytes -> {
                        val bytes = value.octetString
                        if (bytes.size == 4) hhmm(bytes) else null
                    }
                    value.isString -> value.string.take(5)
                    else -> null
                }
            } catch (e: Exception) {
                null
            }
        }

        private fun hhmm(bytes: ByteArray): String {
            if (bytes.size < 2) return "??:??"
            val hour = bytes[0].toInt() and 0xFF
            val minute = bytes[1].toInt() and 0xFF
            return "%02d:%02d".format(hour, minute)
        }

        /**
         * Номер тарифной зоны. Обычно это число, но в части прошивок здесь
         * ссылка на скрипт (logical name + selector) — тогда показываем её.
         */
        private fun zoneText(value: DataObject?): String? {
            if (value == null) return null
            numberOrNull(value)?.let { return it.toString() }
            return try {
                if (value.isComposite) {
                    val parts = asList(value)
                    val script = parts.getOrNull(0)
                    val selector = numberOrNull(parts.getOrNull(1))
                    val name = script?.let { hexOrText(it) }
                    when {
                        name != null && selector != null -> "s:$name/$selector"
                        name != null -> "s:$name"
                        else -> null
                    }
                } else if (value.isBytes) {
                    "s:" + hex(value.octetString)
                } else if (value.isString) {
                    "s:" + value.string
                } else {
                    null
                }
            } catch (e: Exception) {
                null
            }
        }

        private fun hexOrText(value: DataObject): String? = try {
            if (value.isBytes) hex(value.octetString) else if (value.isString) value.string else null
        } catch (e: Exception) {
            null
        }

        private fun hex(bytes: ByteArray): String {
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) sb.append(String.format("%02X", b.toInt() and 0xFF))
            return sb.toString()
        }

        private fun dateTimeText(value: DataObject?): String? {
            if (value == null) return null
            return try {
                when (value.type) {
                    DlmsDataType.DATE_TIME -> dateText(value.dateTimeBytes)
                    DlmsDataType.DATE -> dateText(value.dateBytes)
                    else -> null
                }
            } catch (e: Exception) {
                null
            }
        }

        /** Первые 4 байта DATE/DATE_TIME: год (2 байта), месяц, день. */
        private fun dateText(bytes: ByteArray): String? {
            if (bytes.size < 4) return null
            val year = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
            val month = bytes[2].toInt() and 0xFF
            val day = bytes[3].toInt() and 0xFF
            return "%02d.%02d.%04d".format(day, month, year)
        }
    }
}
