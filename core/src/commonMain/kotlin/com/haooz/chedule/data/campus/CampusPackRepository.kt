package com.haooz.chedule.data.campus

import com.haooz.chedule.data.platform.AppFile
import com.haooz.chedule.data.platform.AppFiles
import com.haooz.chedule.data.platform.HttpService
import com.haooz.chedule.data.platform.HttpTimeouts
import com.haooz.chedule.data.platform.NexioLog
import com.haooz.chedule.data.platform.createHttpService
import com.haooz.chedule.data.platform.ioDispatcher
import com.haooz.chedule.data.school.ScriptRepository
import com.haooz.chedule.data.storage.AppStorage
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.withContext
import com.haooz.chedule.data.platform.displayText

/**
 * 校园功能包仓库：负责目录索引拉取、功能包按需下载、本地读取与卸载。
 *
 * 目录索引 `campus/index.json` 与每个包清单 `campus/packs/<id>.json` 落在应用私有目录，
 * 应用只读取已下载到本地的包；远端只用来「补充下载」，不直接驱动界面。
 * 远端顺序跟随「教务数据仓库源」设置（GitHub / Gitee），另一个平台作兜底。
 */
class CampusPackRepository(
    /** null = 跟随教务数据仓库源设置；测试可显式传一组远端 */
    private val remotes: List<String>? = null,
    private val http: HttpService = createHttpService(
        HttpTimeouts(connectSeconds = TIMEOUT_SECONDS, readSeconds = TIMEOUT_SECONDS)
    ),
    /**
     * 非 null 时启用「本地指定包」锁定模式：只认这个随 APK 内置的个人本地包，
     * 不读取/刷新云端目录、不下载其他包、不接受调试包/导入其他包，也不允许改选或卸载。
     * 默认 null 保留通用仓库语义（单元测试与其它 fork 使用）；本机正式版 shared 固定锁定湖北二师。
     */
    private val pinnedPackId: String? = null,
) {
    /** 当前仓库是否锁定为单一个内置本地包（本机正式版为 true）。 */
    val localOnly: Boolean get() = pinnedPackId != null

    private fun isPinned(id: String?): Boolean = pinnedPackId != null && id == pinnedPackId

    companion object {
        private const val TAG = "CampusPackRepository"

        const val GITHUB_BASE = "https://raw.githubusercontent.com/HaoZai000/edu-ai-dock/main/campus-packs"
        const val GITEE_BASE = "https://gitee.com/com_haooz_account/edu-ai-dock/raw/main/campus-packs"

        private const val CATALOGUE_NAME = "index.json"
        private const val MAX_DOWNLOAD_BYTES = 1L * 1024 * 1024
        private const val TIMEOUT_SECONDS = 20L

        private const val PREFS_NAME = "campus_packs"
        private const val KEY_INSTALLED = "installed"
        /** 用户导入的个人本地包 id 集合（持久保存于应用私有目录 campus/local/<id>.json）。 */
        private const val KEY_LOCAL = "local_packs"
        /** 已经随包内置安装过的 id：用户主动卸载后不再自动装回。 */
        private const val KEY_BUNDLED_SEEDED = "bundled_seeded"
        private const val KEY_SELECTED = "selected_pack"
        private const val KEY_CATALOGUE_UPDATED_AT = "catalogue_updated_at"
        private const val KEY_PACK_CHECKED_AT = "pack_checked_at"
        /** 旧版沿用脚本库时代的键名，只读一次做迁移。 */
        private const val KEY_LEGACY_PACK_CHECKED_AT = "script_checked_at"
        const val AUTO_UPDATE_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000

        fun catalogueFile(): AppFile = AppFiles.root.resolve("campus/$CATALOGUE_NAME")

        fun packFile(id: String): AppFile = AppFiles.root.resolve("campus/${CampusPackParser.expectedPath(id)}")

        /** 个人本地包文件：`campus/local/<id>.json`，与官方目录的 packs 目录分开，升级/刷新目录都不会碰它。 */
        fun localPackFile(id: String): AppFile = AppFiles.root.resolve("campus/local/$id.json")

        /** 本机正式版固定使用随 APK 内置的湖北二师个人本地包，不连接云端功能包目录。 */
        const val LOCAL_ONLY_PACK_ID = "hue_electricity"

        /** 进程内共享实例：本机正式版锁定为只使用 [LOCAL_ONLY_PACK_ID] 的本地包。 */
        val shared: CampusPackRepository by lazy { CampusPackRepository(pinnedPackId = LOCAL_ONLY_PACK_ID) }
    }

    private var lastGoodBase: String? = null

    /** 通过「调试功能包」从本地 JSON 临时加载的包；不落盘、不进已安装集合，进程退出即失效。 */
    private var debugPack: CampusPack? = null

    fun isDebugPack(id: String): Boolean = if (localOnly) false else debugPack?.id == id

    /** 解析并临时加载本地功能包 JSON；解析失败抛异常，旧调试包保留。锁定模式不提供调试包功能。 */
    fun loadDebugPack(json: String): CampusPack {
        check(!localOnly) { "本地指定版仅使用内置的湖北第二师范学院功能包，不加载其它功能包" }
        val pack = CampusPackParser.parsePack(json)
        require(pack.id.isNotBlank()) { "功能包 id 不合法" }
        debugPack = pack
        return pack
    }

    /** 持久保存的个人本地包 id（文件确实存在才算）。 */
    private fun localIds(): Set<String> {
        val stored = AppStorage.store(PREFS_NAME).getStringSet(KEY_LOCAL, emptySet())
        return stored.filter { CampusPackParser.isValidId(it) && localPackFile(it).exists() }.toSet()
    }

    /** 是否是通过「导入本地功能包」持久保存的个人包。锁定模式下只有指定的内置包算本地包。 */
    fun isLocalPack(id: String): Boolean =
        if (localOnly) isPinned(id) && CampusPackParser.isValidId(id) && localPackFile(id).exists()
        else CampusPackParser.isValidId(id) && id in localIds()

    /**
     * 导入个人本地功能包（永久）：解析校验 → 写入应用私有目录 campus/local/<id>.json → 加入已安装并选中。
     * 与 [loadDebugPack] 的临时调试包不同，重启与官方目录刷新都不会丢；官方目录更新也不会覆盖它。
     */
    fun installLocalPack(json: String): CampusPack {
        val pack = CampusPackParser.parsePack(json)
        require(pack.id.isNotBlank()) { "功能包 id 不合法" }
        check(!localOnly || isPinned(pack.id)) { "本地指定版仅使用内置的湖北第二师范学院功能包，不接受导入其它功能包" }
        if (localOnly) {
            // 锁定模式：只接受同 id（湖北二师）的包文件，并始终归为本地已安装、唯一选中
            localPackFile(pack.id).writeBytes(json.encodeToByteArray())
            val prefs = AppStorage.store(PREFS_NAME)
            prefs.edit {
                putStringSet(KEY_LOCAL, setOf(pack.id))
                putStringSet(KEY_INSTALLED, setOf(pack.id))
                putString(KEY_SELECTED, pack.id)
            }
            return pack
        }
        localPackFile(pack.id).writeBytes(json.encodeToByteArray())
        if (debugPack?.id == pack.id) debugPack = null
        val prefs = AppStorage.store(PREFS_NAME)
        val local = localIds() + pack.id
        val installed = prefs.getStringSet(KEY_INSTALLED, emptySet())
            .filter { CampusPackParser.isValidId(it) }.toSet() + pack.id
        prefs.edit {
            putStringSet(KEY_LOCAL, local)
            putStringSet(KEY_INSTALLED, installed)
        }
        return pack
    }

    private fun orderedRemotes(): List<String> {
        val preferred = remotes ?: if (ScriptRepository.isGithubSource()) {
            listOf(GITHUB_BASE, GITEE_BASE)
        } else {
            listOf(GITEE_BASE, GITHUB_BASE)
        }
        val good = lastGoodBase ?: return preferred
        return listOf(good) + preferred.filter { it != good }
    }

    /** 读本地缓存的目录索引（不联网）；不存在或损坏返回 null。 */
    fun cachedCatalogue(): CampusPackCatalogue? {
        if (localOnly) return null
        val file = catalogueFile()
        if (!file.exists()) return null
        return try {
            CampusPackParser.parseCatalogue(file.readText())
        } catch (e: Exception) {
            NexioLog.e(TAG, "功能包目录解析失败: ${e.message}")
            null
        }
    }

    /**
     * 随应用内置的个人本地包（assets 里的 JSON，如湖北二师校园服务 hue.json）：
     * 首次启动安装到 campus/local 并默认选中；之后应用升级若包 version 变了则刷新文件内容（账号配置保留）；
     * 用户主动卸载过（id 已记入 bundled_seeded 但不在本地集合里）则不再自动装回。
     */
    fun ensureBundledPack(assetPath: String) {
        val raw = runCatching { AppFiles.readAsset(assetPath).decodeToString() }.getOrNull() ?: return
        val pack = runCatching { CampusPackParser.parsePack(raw) }.getOrNull() ?: return
        val prefs = AppStorage.store(PREFS_NAME)
        if (localOnly) {
            // 本地指定版：要么就是这一个内置包，要么什么都不装；每次启动以 APK 内的清单为准刷新本地文件。
            if (!isPinned(pack.id)) return
            val staleIds = (prefs.getStringSet(KEY_INSTALLED, emptySet()).orEmpty() +
                prefs.getStringSet(KEY_LOCAL, emptySet()).orEmpty())
                .filter { it != pack.id && CampusPackParser.isValidId(it) }
            for (id in staleIds) {
                runCatching { packFile(id).delete() }
                runCatching { localPackFile(id).delete() }
            }
            runCatching { catalogueFile().delete() }
            localPackFile(pack.id).writeBytes(raw.encodeToByteArray())
            prefs.edit {
                putStringSet(KEY_LOCAL, setOf(pack.id))
                putStringSet(KEY_INSTALLED, setOf(pack.id))
                putStringSet(KEY_BUNDLED_SEEDED, setOf(pack.id))
                putString(KEY_SELECTED, pack.id)
            }
            return
        }
        val seeded = prefs.getStringSet(KEY_BUNDLED_SEEDED, emptySet()).toMutableSet()
        val local = localIds()
        if (pack.id in local) {
            val current = installedPack(pack.id)
            if (current != null && current.version != pack.version) {
                localPackFile(pack.id).writeBytes(raw.encodeToByteArray())
            }
            if (pack.id !in seeded) {
                seeded += pack.id
                prefs.edit { putStringSet(KEY_BUNDLED_SEEDED, seeded) }
            }
            return
        }
        if (pack.id in seeded) return
        localPackFile(pack.id).writeBytes(raw.encodeToByteArray())
        val installed = prefs.getStringSet(KEY_INSTALLED, emptySet())
            .filter { CampusPackParser.isValidId(it) }.toSet() + pack.id
        prefs.edit {
            putStringSet(KEY_LOCAL, local + pack.id)
            putStringSet(KEY_INSTALLED, installed)
            putStringSet(KEY_BUNDLED_SEEDED, seeded + pack.id)
            if (prefs.getString(KEY_SELECTED, "").isNullOrBlank()) putString(KEY_SELECTED, pack.id)
        }
    }

    /**
     * 从远端拉取目录索引并写入本地缓存。
     * 远端响应非法、为空或全部失败时抛 [IllegalStateException]，由调用方决定是否回退缓存。
     */
    suspend fun refreshCatalogue(): CampusPackCatalogue = withContext(ioDispatcher) {
        check(!localOnly) { "本地指定版仅使用内置的湖北第二师范学院功能包，不连接云端功能包目录" }
        for (base in orderedRemotes()) {
            val bytes = download("$base/$CATALOGUE_NAME") ?: continue
            val catalogue = try {
                CampusPackParser.parseCatalogue(bytes.decodeToString())
            } catch (e: Exception) {
                NexioLog.e(TAG, "功能包目录解析失败: ${e.message}")
                continue
            }
            // 协议版本高于客户端：不覆盖本地缓存，避免把可用旧目录写成空表
            if (catalogue.protocolVersion > CampusPackParser.PROTOCOL_VERSION) continue
            if (catalogue.packs.isEmpty()) continue
            lastGoodBase = base
            catalogueFile().writeBytes(bytes)
            AppStorage.store(PREFS_NAME).edit { putLong(KEY_CATALOGUE_UPDATED_AT, Clock.System.now().toEpochMilliseconds()) }
            return@withContext catalogue
        }
        error("功能包列表下载失败")
    }

    /**
     * 下载并落盘一个功能包，返回解析后的清单。
     * 校验包 id 与目录索引一致，避免远端把 A 包的内容当成 B 包写入本地。
     */
    suspend fun downloadPack(summary: CampusPackSummary): CampusPack = withContext(ioDispatcher) {
        check(!localOnly) { "本地指定版仅使用内置的湖北第二师范学院功能包，不下载云端功能包" }
        require(CampusPackParser.isValidId(summary.id)) { "功能包 id 不合法" }
        require(summary.path == CampusPackParser.expectedPath(summary.id)) { "功能包路径不合法" }
        for (base in orderedRemotes()) {
            val bytes = download("$base/${summary.path}") ?: continue
            val pack = try {
                CampusPackParser.parsePack(bytes.decodeToString())
            } catch (e: Exception) {
                NexioLog.e(TAG, "功能包解析失败: ${e.message}")
                continue
            }
            if (pack.id != summary.id) continue
            lastGoodBase = base
            if (debugPack?.id == summary.id) debugPack = null
            packFile(summary.id).writeBytes(bytes)
            val installed = installedIds() + summary.id
            AppStorage.store(PREFS_NAME).edit { putStringSet(KEY_INSTALLED, installed) }
            return@withContext pack
        }
        error("功能包下载失败")
    }

    /** 检查并更新已安装功能包：目录有新版本时覆盖安装。 */
    suspend fun updateInstalledPack(pack: CampusPack): CampusPack = withContext(ioDispatcher) {
        // 本地指定版：不联网检查更新，内置包随 APK 升级，其它包不存在
        if (localOnly) return@withContext pack
        // 调试包与个人本地包都不跟官方目录：目录里即使有同 id 的包，也不能覆盖用户自己的适配。
        if (isDebugPack(pack.id) || isLocalPack(pack.id)) return@withContext pack
        val current = installedPack(pack.id) ?: pack
        val catalogue = runCatching { refreshCatalogue() }.getOrNull() ?: cachedCatalogue()
        val summary = catalogue?.packs?.firstOrNull { it.id == current.id }
        val latest = if (summary != null && summary.version != current.version) {
            runCatching { downloadPack(summary) }.getOrNull() ?: current
        } else current
        AppStorage.store(PREFS_NAME).edit {
            putLong(KEY_PACK_CHECKED_AT, Clock.System.now().toEpochMilliseconds())
            remove(KEY_LEGACY_PACK_CHECKED_AT)
        }
        latest
    }

    /** 距上次检查功能包更新超过 7 天或从未检查过时需要自动检查。 */
    fun packCheckNeedsRefresh(now: Long = Clock.System.now().toEpochMilliseconds()): Boolean {
        if (localOnly) return false
        val prefs = AppStorage.store(PREFS_NAME)
        val last = maxOf(
            prefs.getLong(KEY_PACK_CHECKED_AT, 0L),
            prefs.getLong(KEY_LEGACY_PACK_CHECKED_AT, 0L),
        )
        return last <= 0L || now - last > AUTO_UPDATE_INTERVAL_MS
    }

    /** 距上次成功更新索引已超过 7 天、从未更新过或没有本地目录时需要自动更新。 */
    fun catalogueNeedsRefresh(now: Long = Clock.System.now().toEpochMilliseconds()): Boolean {
        if (localOnly) return false
        if (cachedCatalogue() == null) return true
        val last = AppStorage.store(PREFS_NAME).getLong(KEY_CATALOGUE_UPDATED_AT, 0L)
        return last <= 0L || now - last > AUTO_UPDATE_INTERVAL_MS
    }

    /** 上次选中的适配器 id；未安装或未选择返回 null。 */
    fun selectedPackId(): String? {
        if (localOnly) {
            // 固定唯一：湖北二师个人本地包，无视/纠正旧的选中值
            return pinnedPackId?.takeIf { CampusPackParser.isValidId(it) && localPackFile(it).exists() }
        }
        val id = AppStorage.store(PREFS_NAME).getString(KEY_SELECTED, "").trim()
        if (!CampusPackParser.isValidId(id) || id !in installedIds()) return null
        return id
    }

    fun selectPack(id: String) {
        if (localOnly) {
            if (isPinned(id)) AppStorage.store(PREFS_NAME).edit { putString(KEY_SELECTED, id) }
            return
        }
        if (!CampusPackParser.isValidId(id) || id !in installedIds()) return
        AppStorage.store(PREFS_NAME).edit { putString(KEY_SELECTED, id) }
    }

    fun installedIds(): Set<String> {
        if (localOnly) {
            // 只暴露内置的湖北二师个人本地包；旧版可能存过的其它学校云端包一律不可见
            val pinned = pinnedPackId?.takeIf { CampusPackParser.isValidId(it) && localPackFile(it).exists() }
            return if (pinned != null) setOf(pinned) else emptySet()
        }
        val persisted = AppStorage.store(PREFS_NAME).getStringSet(KEY_INSTALLED, emptySet())
            .filter { CampusPackParser.isValidId(it) }
            .toSet()
        val merged = persisted + localIds()
        val debugId = debugPack?.id ?: return merged
        return merged + debugId
    }

    /** 读取已下载到本地的功能包；未安装或文件损坏返回 null。调试包优先于同 id 的已安装包。 */
    fun installedPack(id: String): CampusPack? {
        if (localOnly) {
            // 锁定模式只读随包内置的个人本地文件；调试包/官方云端下载目录都不参与
            if (!isPinned(id) || !CampusPackParser.isValidId(id)) return null
            val file = localPackFile(id)
            if (!file.exists()) return null
            return try {
                CampusPackParser.parsePack(file.readText())
            } catch (e: Exception) {
                NexioLog.e(TAG, "内置本地功能包解析失败: ${e.message}")
                null
            }
        }
        debugPack?.takeIf { it.id == id }?.let { return it }
        if (!CampusPackParser.isValidId(id)) return null
        val local = isLocalPack(id)
        if (!local && id !in installedIds()) return null
        val file = if (local) localPackFile(id) else packFile(id)
        if (!file.exists()) return null
        return try {
            CampusPackParser.parsePack(file.readText())
        } catch (e: Exception) {
            NexioLog.e(TAG, "本地功能包解析失败: ${e.message}")
            null
        }
    }

    fun installedPacks(): List<CampusPack> = installedIds().mapNotNull(::installedPack)

    /** 卸载功能包：删本地清单并清掉该包保存的账号配置。 */
    fun uninstall(id: String) {
        // 本地指定版：内置湖北二师包是校园能力的固定来源，不提供卸载；其它包不存在
        if (localOnly) return
        if (debugPack?.id == id) debugPack = null
        if (!CampusPackParser.isValidId(id)) return
        val wasLocal = isLocalPack(id)
        val localAfter = localIds() - id
        if (wasLocal) localPackFile(id).delete()
        packFile(id).delete()
        val remaining = installedIds() - id - localAfter
        val prefs = AppStorage.store(PREFS_NAME)
        val selected = prefs.getString(KEY_SELECTED, "")
        prefs.edit {
            putStringSet(KEY_LOCAL, localAfter)
            putStringSet(KEY_INSTALLED, remaining)
            if (selected == id) remove(KEY_SELECTED)
        }
        CampusPackStore.clear(id)
        CampusInputStore.clearAll(id)
        CampusRecordsCache.clearAll(id)
    }

    private suspend fun download(url: String): ByteArray? = try {
        val response = http.get(url, maxBytes = MAX_DOWNLOAD_BYTES)
        if (response.isSuccessful && !response.truncated && response.bytes.isNotEmpty()) response.bytes else null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

/**
 * 功能包账号配置的通用存储：不关心字段含义，按「包 id + 字段 key」原样存取。
 * 字段定义（key、标签、是否必填、是否密钥）全部来自云端包清单。
 */
object CampusPackStore {
    private const val PREFS_NAME = "campus_packs"
    private const val VALUE_PREFIX = "v:"

    private val prefs get() = AppStorage.store(PREFS_NAME)

    fun get(packId: String): Map<String, String> {
        val prefix = "$VALUE_PREFIX$packId:"
        return prefs.all().mapNotNull { (key, value) ->
            if (!key.startsWith(prefix) || value !is String) return@mapNotNull null
            key.removePrefix(prefix) to value
        }.toMap()
    }

    fun save(packId: String, values: Map<String, String>) {
        prefs.edit {
            for ((key, value) in values) putString("$VALUE_PREFIX$packId:$key", value)
        }
    }

    fun clear(packId: String) {
        val prefix = "$VALUE_PREFIX$packId:"
        val keys = prefs.all().keys.filter { it.startsWith(prefix) }
        prefs.edit { keys.forEach { remove(it) } }
    }

    /** 是否已保存了该包的全部必填字段（自动拉取成绩/考试前用来跳过未配置的包）。 */
    fun isConfigured(pack: CampusPack): Boolean {
        val values = get(pack.id)
        return pack.fields.filter { it.required }.all { values[it.key].orEmpty().isNotBlank() }
    }

    /**
     * 合并已保存值与本次输入（密钥类字段留空表示沿用旧值），校验必填与 URL 格式。
     * 不合法抛 [IllegalArgumentException]，消息可直接展示。
     */
    fun resolve(pack: CampusPack, stored: Map<String, String>, draft: Map<String, String>): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for ((key, label1, kind, required, defaultValue) in pack.fields) {
            val input = draft[key]?.trim().orEmpty()
            val value = when {
                kind == CampusFieldKind.SECRET && input.isEmpty() -> stored[key].orEmpty()
                input.isEmpty() && defaultValue.isNotEmpty() -> defaultValue
                else -> input
            }
            val label = label1.resolve()
            if (required && value.isBlank()) {
                throw IllegalArgumentException(
                    displayText("请填写：$label", "Fill in: $label", "請填寫：$label", "請填寫：$label", "入力してください：$label")
                )
            }
            if (kind == CampusFieldKind.URL && value.isNotBlank() &&
                !Regex("""https?://[^/?#\s]+(?:/[^?#\s]*)?""").matches(value.trimEnd('/'))
            ) {
                throw IllegalArgumentException(
                    displayText(
                        "请输入完整的 HTTP 或 HTTPS 地址", "Enter a full HTTP or HTTPS URL",
                        "請輸入完整的 HTTP 或 HTTPS 位址", "請輸入完整的 HTTP 或 HTTPS 位址",
                        "完全な HTTP または HTTPS の URL を入力してください",
                    )
                )
            }
            result[key] = value
        }
        return result
    }
}
