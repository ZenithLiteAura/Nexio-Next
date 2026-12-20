package com.haooz.chedule.data.campus

import com.haooz.chedule.data.storage.AppStorage
import com.haooz.chedule.data.storage.InMemoryKeyValueStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 电费查询结果本地缓存：先显示上次结果、选择一致才命中、换房间不串数据、卸载清空。 */
class CampusRecordsCacheTest {
    private val selection = linkedMapOf("areaId" to "2", "architectureKey" to "11-1-6-层", "floor" to "5", "meterId" to "1719")
    private val electricity = listOf(
        CampusRecord(
            title = "剩余电量 33.85 度",
            details = listOf("总示数 10418.15 KW/H", "最后抄表时间 2026/12/19 20:47:18"),
            fields = linkedMapOf("totalReading" to "10418.15 KW/H", "time" to "2026/12/19 20:47:18"),
        )
    )

    @BeforeTest
    fun setUp() {
        AppStorage.init { InMemoryKeyValueStore() }
    }

    @Test
    fun savedResultRoundTripsAndIsShownImmediatelyOnNextOpen() {
        CampusRecordsCache.save("hue_electricity", "1.0.6", "electricity", selection, electricity, 1_800_000_000_000L)
        val snap = CampusRecordsCache.get("hue_electricity", "1.0.6", "electricity", selection)
        assertEquals(1_800_000_000_000L, snap?.savedAtMillis)
        assertEquals(selection, snap?.inputs)
        assertEquals(electricity, snap?.records)
        // 新值覆盖旧缓存（下次打开先显示最新的缓存）
        val updated = listOf(electricity[0].copy(title = "剩余电量 30.00 度"))
        CampusRecordsCache.save("hue_electricity", "1.0.6", "electricity", selection, updated, 1_800_000_060_000L)
        val after = CampusRecordsCache.get("hue_electricity", "1.0.6", "electricity", selection)
        assertEquals("剩余电量 30.00 度", after?.records?.single()?.title)
        assertEquals(1_800_000_060_000L, after?.savedAtMillis)
    }

    @Test
    fun cacheIsIgnoredForDifferentRoomSelectionOrDifferentPackVersion() {
        CampusRecordsCache.save("hue_electricity", "1.0.6", "electricity", selection, electricity, 1L)
        val otherRoom = selection + ("meterId" to "1720")
        assertNull(CampusRecordsCache.get("hue_electricity", "1.0.6", "electricity", otherRoom))
        assertNull(CampusRecordsCache.get("hue_electricity", "1.0.7", "electricity", selection))
        assertEquals(electricity, CampusRecordsCache.get("hue_electricity", "1.0.6", "electricity", selection)?.records)
    }

    @Test
    fun clearRemovesOneCapabilityAndClearAllRemovesWholePackOnly() {
        CampusRecordsCache.save("hue_electricity", "1.0.6", "electricity", selection, electricity, 1L)
        CampusRecordsCache.save("hue_electricity", "1.0.5", "electricity", selection, electricity, 1L)
        CampusRecordsCache.save("hue_electricity", "1.0.6", "water", emptyMap(), electricity, 1L)
        CampusRecordsCache.save("other_pack", "1.0.0", "electricity", emptyMap(), electricity, 1L)
        CampusRecordsCache.clear("hue_electricity", "1.0.6", "electricity")
        assertNull(CampusRecordsCache.get("hue_electricity", "1.0.6", "electricity", selection))
        assertEquals(1L, CampusRecordsCache.get("hue_electricity", "1.0.5", "electricity", selection)?.savedAtMillis)
        CampusRecordsCache.clearAll("hue_electricity")
        assertNull(CampusRecordsCache.get("hue_electricity", "1.0.5", "electricity", selection))
        assertNull(CampusRecordsCache.get("hue_electricity", "1.0.6", "water", emptyMap()))
        assertEquals(1L, CampusRecordsCache.get("other_pack", "1.0.0", "electricity", emptyMap())?.savedAtMillis)
    }
}
