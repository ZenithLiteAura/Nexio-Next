package com.haooz.chedule.data.campus

import com.haooz.chedule.data.InMemoryAppFile
import com.haooz.chedule.data.platform.AppFiles
import com.haooz.chedule.data.storage.AppStorage
import com.haooz.chedule.data.storage.InMemoryKeyValueStore
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * 本机正式版「校园包只认湖北第二师范学院个人本地包」的回归：
 * 旧版装过其它学校的云端包、选中过别的包、磁盘上有旧目录/旧包文件时，也要被锁定干净，且完全不访问云端。
 */
class CampusPinnedRepositoryTest {
    private val storage = InMemoryKeyValueStore()
    private lateinit var root: InMemoryAppFile
    private lateinit var hueJson: String

    private fun projectFile(rel: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(6) {
            val c = File(dir, rel)
            if (c.isFile) return c
            dir = dir?.parentFile
        }
        error("missing " + rel)
    }

    @BeforeTest
    fun setUp() {
        AppStorage.init { storage }
        root = InMemoryAppFile.root()
        hueJson = projectFile("campus-packs/private/hue.json").readText()
        AppFiles.init(root, readAsset = { hueJson.encodeToByteArray() })
    }

    private fun pinnedRepo() = CampusPackRepository(
        remotes = listOf("https://cloud.invalid"),
        pinnedPackId = CampusPackRepository.LOCAL_ONLY_PACK_ID,
    )

    @Test
    fun oldCloudPacksAndSelectionAreCleanedAndOnlyHueRemains() {
        // 模拟老版本遗留：装过 haust 官方包、目录缓存、选中过 haust、本地还存着一个别的包 id
        val prefs = AppStorage.store("campus_packs")
        prefs.edit {
            putStringSet("installed", setOf("haust", "hue_electricity"))
            putStringSet("local_packs", setOf("other_local"))
            putString("selected_pack", "haust")
        }
        root.resolve("campus/packs/haust.json").writeBytes("{}".encodeToByteArray())
        root.resolve("campus/local/other_local.json").writeBytes("{}".encodeToByteArray())
        root.resolve("campus/index.json").writeBytes("{}".encodeToByteArray())

        val repo = pinnedRepo()
        assertTrue(repo.localOnly)
        repo.ensureBundledPack("campus/hue.json")

        assertEquals(setOf("hue_electricity"), repo.installedIds())
        assertEquals(listOf("hue_electricity"), repo.installedPacks().map { it.id })
        assertEquals("hue_electricity", repo.selectedPackId())
        val hue = repo.installedPack("hue_electricity")
        assertNotNull(hue)
        assertEquals("湖北第二师范学院", hue.name.values["zh-CN"])
        assertEquals("电费", hue.recordsCapabilities().single().title.values["zh-CN"])
        assertNotNull(hue.timetableCapability())
        // 其它包（不管以前是官方下载的、本地导入的、还是临时调试的）都拿不到
        assertNull(repo.installedPack("haust"))
        assertNull(repo.installedPack("other_local"))
        assertFalse(repo.isLocalPack("haust"))
        assertTrue(repo.isLocalPack("hue_electricity"))
        assertFalse(repo.isDebugPack("hue_electricity"))
        // 旧缓存/旧包文件被清掉，不保留云端残留
        assertNull(repo.cachedCatalogue())
        assertFalse(root.resolve("campus/packs/haust.json").exists())
        assertFalse(root.resolve("campus/local/other_local.json").exists())
        assertFalse(root.resolve("campus/index.json").exists())
        // 也不能通过 selectPack 改去别的学校
        repo.selectPack("haust")
        assertEquals("hue_electricity", repo.selectedPackId())
        // 内置包不允许卸载
        repo.uninstall("hue_electricity")
        assertEquals(setOf("hue_electricity"), repo.installedIds())
        assertNotNull(repo.installedPack("hue_electricity"))
    }

    @Test
    fun noCloudNetworkOrOtherPackEntryPointsInPinnedMode() = runBlocking {
        val repo = pinnedRepo()
        repo.ensureBundledPack("campus/hue.json")
        // 云端目录/包更新检查全部关闭
        assertFalse(repo.catalogueNeedsRefresh())
        assertFalse(repo.packCheckNeedsRefresh())
        assertNull(repo.cachedCatalogue())
        assertFailsWith<IllegalStateException> { repo.refreshCatalogue() }
        val summary = CampusPackSummary(
            id = "haust",
            name = CampusLocalizedText(mapOf("zh-CN" to "别的学校")),
            description = CampusLocalizedText(mapOf("zh-CN" to "x")),
            version = "1.0.0", maintainer = "x", capabilities = emptyList(),
            path = "packs/haust.json", category = CampusPackCategory.SCHOOL,
        )
        assertFailsWith<IllegalStateException> { repo.downloadPack(summary) }
        assertFailsWith<IllegalStateException> { repo.loadDebugPack("{}") }
        // 导入别的本地包被拒
        val other = """{"protocol_version":2,"id":"other_school","name":{"zh-CN":"别的学校"},"description":{"zh-CN":"x"},"version":"1.0.0","maintainer":"me","category":"school","fields":[{"key":"username","label":{"zh-CN":"账号"},"required":true}],"capabilities":[{"id":"electricity","kind":"records","title":{"zh-CN":"电费"},"request":{"method":"GET","url":"'https://example.invalid/x'"},"rows":"[]","rowTitle":"'x'"}]}"""
        assertFailsWith<IllegalStateException> { repo.installLocalPack(other) }
        assertEquals(setOf("hue_electricity"), repo.installedIds())
        // 内置包「检查更新」是纯本地 no-op，不联网、不变版本
        val hue = repo.installedPack("hue_electricity")!!
        val same = repo.updateInstalledPack(hue)
        assertEquals(hue.version, same.version)
        assertEquals("hue_electricity", repo.selectedPackId())
    }

    @Test
    fun bundledAssetAlwaysWinsOnStartupSoLocalFileCannotBeReplacedByAnotherPack() {
        val repo = pinnedRepo()
        repo.ensureBundledPack("campus/hue.json")
        // 模拟本地包文件被改坏/旧版本：下次启动 ensureBundledPack 直接以 APK 内置清单覆盖
        root.resolve("campus/local/hue_electricity.json").writeBytes("{}".encodeToByteArray())
        assertNull(repo.installedPack("hue_electricity"))
        repo.ensureBundledPack("campus/hue.json")
        val restored = repo.installedPack("hue_electricity")
        assertNotNull(restored)
        assertEquals("1.1.0", restored.version)
        assertEquals("湖北第二师范学院", restored.name.values["zh-CN"])
        assertEquals("hue_electricity", repo.selectedPackId())
        assertTrue(repo.installedIds() == setOf("hue_electricity"))
    }
}
