package app.tuyacontrol.nartis

import com.pivotaccess.dlmscosem.apdu.DataObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TariffCalendarTest {

    private fun time(hour: Int, minute: Int): DataObject =
        DataObject.ofTime(byteArrayOf(hour.toByte(), minute.toByte(), 0, 0))

    private fun interval(hour: Int, minute: Int, zone: Int): DataObject =
        DataObject.ofStructure(listOf(time(hour, minute), DataObject.ofLongUnsigned(zone.toLong())))

    private fun day(id: Int, vararg entries: DataObject): DataObject =
        DataObject.ofStructure(listOf(DataObject.ofLongUnsigned(id.toLong()), DataObject.ofArray(entries.toList())))

    private fun weekDay(id: Int): DataObject = DataObject.ofLongUnsigned(id.toLong())

    private fun weekProfile(): DataObject = DataObject.ofArray(
        listOf(
            DataObject.ofStructure(
                listOf(DataObject.ofVisibleString("W1"))
                        + (1..7).map { weekDay(it) },
            ),
        ),
    )

    private fun seasonProfile(): DataObject = DataObject.ofArray(
        listOf(
            DataObject.ofStructure(
                listOf(
                    DataObject.ofVisibleString("S1"),
                    DataObject.ofDateTime(
                        byteArrayOf(0x07, (0xE8).toByte(), 1, 1, 1, 0, 0, 0, 0, 0, 0, 0),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun threeZonesAreCounted() {
        val day = day(
            1,
            interval(0, 0, 2),
            interval(7, 0, 1),
            interval(10, 0, 2),
            interval(17, 0, 1),
            interval(21, 0, 2),
            interval(23, 0, 3),
        )
        val calendar = TariffCalendar.parse(seasonProfile(), weekProfile(), DataObject.ofArray(listOf(day)))
        assertEquals(listOf("1", "2", "3"), calendar.zones)
        assertEquals(3, calendar.zoneCount)
        assertTrue(calendar.summary().contains("3 зоны"))
        assertTrue(calendar.details().contains("07:00 → 1"))
        assertEquals(listOf("Пн" to 1, "Вс" to 7), calendar.weekDays.filter { it.first == "Пн" || it.first == "Вс" })
        assertEquals(1, calendar.seasonCount)
        assertTrue(calendar.seasonStarts.single().endsWith("2024"))
    }

    @Test
    fun twoZonesDoNotHidePassiveThird() {
        val active = day(1, interval(0, 0, 2), interval(7, 0, 1), interval(23, 0, 2))
        val passive = day(1, interval(0, 0, 3), interval(7, 0, 1))
        val calendar = TariffCalendar.parse(
            seasonProfile(),
            weekProfile(),
            DataObject.ofArray(listOf(active)),
            DataObject.ofArray(listOf(passive)),
        )
        assertEquals(listOf("1", "2"), calendar.zones)
        assertEquals(listOf("1", "3"), calendar.passiveZones)
        assertTrue(calendar.summary().contains("пассивном"))
    }

    @Test
    fun scriptReferenceInsteadOfZoneDoesNotCrash() {
        val script = DataObject.ofStructure(
            listOf(
                DataObject.ofOctetString(byteArrayOf(0, 0, 10, 100, 0, 255)),
                DataObject.ofLongUnsigned(2),
            ),
        )
        val day = DataObject.ofStructure(
            listOf(
                DataObject.ofLongUnsigned(1),
                DataObject.ofArray(
                    listOf(
                        DataObject.ofStructure(listOf(time(0, 0), script)),
                    ),
                ),
            ),
        )
        val calendar = TariffCalendar.parse(null, null, DataObject.ofArray(listOf(day)))
        assertEquals(listOf("s:00000A6400FF/2"), calendar.zones)
        assertTrue(calendar.summary().contains("1 зона"))
    }

    @Test
    fun emptyCalendarIsReportedAsNotRead() {
        val calendar = TariffCalendar.parse(null, null, null)
        assertTrue(calendar.summary().contains("не прочитано"))
        assertEquals(0, calendar.zoneCount)
    }
}
