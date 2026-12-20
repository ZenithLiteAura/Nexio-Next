package com.haooz.chedule.data.campus

import com.haooz.chedule.data.storage.AppStorage
import com.haooz.chedule.data.util.optString
import com.haooz.chedule.data.util.parseJsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * records 能力「上次查询结果」的本地缓存（如电费：剩余电量 / 总示数 / 最后抄表时间）。
 *
 * - 打开页面先读缓存立即显示，同时在后台重新查询；查询回来后界面更新为最新值并提示「已更新 / 已是最新」。
 * - 缓存按「功能包 id + 功能包 version + 能力 id」存一份；并记录当时级联下拉的选择，
 *   当前选择与缓存不一致（换了房间）时不使用旧缓存，避免把上一个房间的数据当成本房间显示。
 * - 保存在应用私有偏好 campus_packs（key 前缀 cache:），不上传；卸载功能包时一并清除。
 */
object CampusRecordsCache {
    private const val PREFS_NAME = "campus_packs"
    private const val PREFIX = "cache:"

    data class Snapshot(
        val savedAtMillis: Long,
        val inputs: Map<String, String>,
        val records: List<CampusRecord>,
    )

    private fun prefKey(packId: String, version: String, capabilityId: String): String =
        "$PREFIX$packId:$version:$capabilityId"

    /** 取缓存；仅当缓存里记录的下拉选择与 [inputs] 完全一致时返回（否则视为没有缓存）。 */
    fun get(
        packId: String,
        version: String,
        capabilityId: String,
        inputs: Map<String, String>,
    ): Snapshot? {
        val raw = AppStorage.store(PREFS_NAME).getString(prefKey(packId, version, capabilityId), "")
        if (raw.isBlank()) return null
        return runCatching {
            val root = parseJsonObject(raw)
            val savedInputs = root["inputs"]?.jsonObject?.entries
                ?.associate { (key, value) -> key to value.jsonPrimitive.content }
                ?.filterValues { it.isNotBlank() }
                .orEmpty()
            val wanted = inputs.filterValues { it.isNotBlank() }
            if (savedInputs != wanted) return null
            val records = root["records"]?.jsonArray.orEmpty().map { element ->
                val obj = element.jsonObject
                val details = obj["details"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
                val fields = obj["fields"]?.jsonObject?.entries
                    ?.associate { (key, value) -> key to value.jsonPrimitive.content }
                    .orEmpty()
                CampusRecord(
                    title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    details = details,
                    fields = fields,
                )
            }
            Snapshot(
                savedAtMillis = root.optString("savedAt").toLongOrNull() ?: 0L,
                inputs = savedInputs,
                records = records,
            )
        }.getOrNull()
    }

    /** 查询成功后落盘：记录本次选择与返回的全部字段。 */
    fun save(
        packId: String,
        version: String,
        capabilityId: String,
        inputs: Map<String, String>,
        records: List<CampusRecord>,
        savedAtMillis: Long,
    ) {
        val json = buildJsonObject {
            put("savedAt", savedAtMillis.toString())
            putJsonObject("inputs") {
                for ((key, value) in inputs) if (value.isNotBlank()) put(key, value)
            }
            putJsonArray("records") {
                for (record in records) {
                    addJsonObject {
                        put("title", record.title)
                        putJsonArray("details") {
                            for (line in record.details) add(JsonPrimitive(line))
                        }
                        putJsonObject("fields") {
                            for ((key, value) in record.fields) put(key, value)
                        }
                    }
                }
            }
        }
        AppStorage.store(PREFS_NAME).edit {
            putString(prefKey(packId, version, capabilityId), json.toString())
        }
    }

    fun clear(packId: String, version: String, capabilityId: String) {
        AppStorage.store(PREFS_NAME).edit { remove(prefKey(packId, version, capabilityId)) }
    }

    /** 删除某个功能包所有版本/能力的查询缓存（卸载功能包时调用）。 */
    fun clearAll(packId: String) {
        val prefix = "$PREFIX$packId:"
        val prefs = AppStorage.store(PREFS_NAME)
        val keys = prefs.all().keys.filter { it.startsWith(prefix) }
        if (keys.isEmpty()) return
        prefs.edit { keys.forEach { remove(it) } }
    }
}
