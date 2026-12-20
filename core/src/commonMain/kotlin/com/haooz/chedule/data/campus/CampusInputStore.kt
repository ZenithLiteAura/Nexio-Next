package com.haooz.chedule.data.campus

import com.haooz.chedule.data.storage.AppStorage
import com.haooz.chedule.data.util.optString
import com.haooz.chedule.data.util.parseJsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * records 能力「级联下拉输入」的持久选择（如电费：楼区 / 楼栋 / 楼层 / 房间-电表）。
 * 存在 campus_packs 偏好里，按「功能包 id + 能力 id」一组 JSON 保存；第一次选完自动记住，
 * 以后打开直接复用并自动查询；用户改选后覆盖。卸载功能包时一并清除。
 */
object CampusInputStore {
    private const val PREFS_NAME = "campus_packs"
    private const val PREFIX = "inputs:"

    private fun prefKey(packId: String, capabilityId: String): String = "$PREFIX$packId:$capabilityId"

    fun get(packId: String, capabilityId: String): Map<String, String> {
        val raw = AppStorage.store(PREFS_NAME).getString(prefKey(packId, capabilityId), "")
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val obj = parseJsonObject(raw)
            obj.keys.associateWith { key -> obj.optString(key).trim() }.filterValues { it.isNotEmpty() }
        }.getOrDefault(emptyMap())
    }

    fun save(packId: String, capabilityId: String, values: Map<String, String>) {
        val obj = buildJsonObject {
            for ((key, value) in values) {
                if (value.isNotBlank()) put(key, JsonPrimitive(value))
            }
        }
        AppStorage.store(PREFS_NAME).edit { putString(prefKey(packId, capabilityId), obj.toString()) }
    }

    fun clear(packId: String, capabilityId: String) {
        AppStorage.store(PREFS_NAME).edit { remove(prefKey(packId, capabilityId)) }
    }

    /** 删除某个功能包所有能力的已存选择（卸载功能包时调用）。 */
    fun clearAll(packId: String) {
        val prefix = "$PREFIX$packId:"
        val prefs = AppStorage.store(PREFS_NAME)
        val keys = prefs.all().keys.filter { it.startsWith(prefix) }
        if (keys.isEmpty()) return
        prefs.edit { keys.forEach { remove(it) } }
    }
}
