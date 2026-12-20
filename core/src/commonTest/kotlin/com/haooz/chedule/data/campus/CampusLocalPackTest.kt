package com.haooz.chedule.data.campus

import com.haooz.chedule.data.InMemoryAppFile
import com.haooz.chedule.data.platform.AppFiles
import com.haooz.chedule.data.storage.AppStorage
import com.haooz.chedule.data.storage.InMemoryKeyValueStore
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 个人本地功能包：持久化 / 目录不覆盖 / 内置包播种只在首次安装 / 卸载不再装回。 */
class CampusLocalPackTest {

    private val storage = InMemoryKeyValueStore()
    private var assetText: String? = null

    private fun packJson(version: String, name: String = "测试学校") = """
        {"protocol_version":2,"id":"hue_local_test","name":{"zh-CN":"$name"},"description":{"zh-CN":"本地"},
         "version":"$version","maintainer":"me","category":"school",
         "fields":[{"key":"username","label":{"zh-CN":"学号"},"required":true}],
         "capabilities":[{"id":"electricity","kind":"records","title":{"zh-CN":"电费"},
           "request":{"method":"GET","url":"'https://example.invalid/electricity'"},
           "rows":"[{'balance': 1}]","rowTitle":"'电量'","columns":[{"label":{"zh-CN":"余额"},"expr":"row['balance']"}]}]}
    """.trimIndent()

    @BeforeTest
    fun setUp() {
        AppStorage.init { storage }
        assetText = null
        AppFiles.init(InMemoryAppFile.root(), readAsset = { assetText?.encodeToByteArray() ?: error("no asset") })
    }

    @AfterTest
    fun tearDown() {
        assetText = null
    }

    @Test
    fun installLocalPackPersistsAcrossRepositoryInstances() {
        val repo = CampusPackRepository(remotes = listOf("https://example.invalid"))
        val pack = repo.installLocalPack(packJson("1.0.0"))
        assertEquals("hue_local_test", pack.id)
        assertTrue(repo.isLocalPack(pack.id))
        assertTrue(pack.id in repo.installedIds())

        // 新实例（模拟重启）仍能读到本地包
        val fresh = CampusPackRepository(remotes = listOf("https://example.invalid"))
        assertTrue(fresh.isLocalPack("hue_local_test"))
        val loaded = fresh.installedPack("hue_local_test")
        assertNotNull(loaded)
        assertEquals("测试学校", loaded.name.values["zh-CN"])
        assertTrue(fresh.isLocalPack("hue_local_test"))

        fresh.uninstall("hue_local_test")
        assertFalse(fresh.isLocalPack("hue_local_test"))
        assertNull(fresh.installedPack("hue_local_test"))
        assertFalse(fresh.isLocalPack("hue_local_test"))
    }

    @Test
    fun bundledPackIsSeededOnceThenRespectsUninstall() {
        assetText = packJson("1.0.0", "内置学校")
        val repo = CampusPackRepository(remotes = listOf("https://example.invalid"))
        repo.ensureBundledPack("campus/hue.json")
        assertTrue(repo.isLocalPack("hue_local_test"))
        assertEquals("hue_local_test", repo.selectedPackId())
        val installed = repo.installedPack("hue_local_test")
        assertNotNull(installed)
        assertEquals("内置学校", installed.name.values["zh-CN"])

        // 配置账号后升级内置包版本：文件更新、配置保留
        CampusPackStore.save("hue_local_test", mapOf("username" to "20230001"))
        assetText = packJson("1.0.1", "内置学校")
        repo.ensureBundledPack("campus/hue.json")
        assertEquals("1.0.1", repo.installedPack("hue_local_test")?.version)
        assertEquals("20230001", CampusPackStore.get("hue_local_test")["username"])

        // 用户卸载后不再自动装回
        repo.uninstall("hue_local_test")
        repo.ensureBundledPack("campus/hue.json")
        assertFalse(repo.isLocalPack("hue_local_test"))
        assertNull(repo.installedPack("hue_local_test"))
    }
}
