package com.haooz.chedule.data.campus

import com.haooz.chedule.data.storage.AppStorage
import com.haooz.chedule.data.storage.InMemoryKeyValueStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 电费级联选择（楼区/楼栋/楼层/房间-电表）的持久化：第一次选完保存，重启后仍能取回，卸载功能包时清空。 */
class CampusInputStoreTest {
    @BeforeTest
    fun setUp() {
        AppStorage.init { InMemoryKeyValueStore() }
    }

    @Test
    fun selectionsSurviveNewStoreLookupsAndCanBeUpdatedOrCleared() {
        val first = linkedMapOf("areaId" to "3", "architectureKey" to "101-2-5-层", "floor" to "3", "meterId" to "M-1719")
        CampusInputStore.save("hue_electricity", "electricity", first)
        // 模拟重启：直接从共享偏好重新读取
        assertEquals(first, CampusInputStore.get("hue_electricity", "electricity"))
        // 用户改选：覆盖为新的一组
        val changed = first + ("meterId" to "M-1720") + ("floor" to "4")
        CampusInputStore.save("hue_electricity", "electricity", changed)
        assertEquals(changed, CampusInputStore.get("hue_electricity", "electricity"))
        // 其它能力/功能包互不影响
        assertEquals(emptyMap(), CampusInputStore.get("hue_electricity", "grades"))
        assertEquals(emptyMap(), CampusInputStore.get("other_pack", "electricity"))

        CampusInputStore.clear("hue_electricity", "electricity")
        assertTrue(CampusInputStore.get("hue_electricity", "electricity").isEmpty())

        CampusInputStore.save("hue_electricity", "electricity", first)
        CampusInputStore.save("hue_electricity", "water", mapOf("room" to "1"))
        CampusInputStore.clearAll("hue_electricity")
        assertTrue(CampusInputStore.get("hue_electricity", "electricity").isEmpty())
        assertTrue(CampusInputStore.get("hue_electricity", "water").isEmpty())
    }
}
