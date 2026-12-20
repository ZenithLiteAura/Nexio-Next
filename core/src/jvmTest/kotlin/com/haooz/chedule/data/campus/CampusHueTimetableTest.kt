package com.haooz.chedule.data.campus

import com.haooz.chedule.data.platform.HttpResult
import com.haooz.chedule.data.platform.HttpService
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * 湖北第二师范学院教务（湖南强智）课表适配的离线验证：
 * 1) 用浏览器真实抓到的「学期理论课表」HTML（已去掉学号哈希）验证 rows/term/totalWeeks 表达式解析出 36 条课程记录；
 * 2) 用假 HTTP 模拟 szcw 登录 → 教务 SSO → xsMain → POST xskb_list.do 全链路，验证 syncTimetable 生成 30 门课程。
 */
class CampusHueTimetableTest {

    private fun projectFile(rel: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(6) {
            val candidate = File(dir, rel)
            if (candidate.isFile) return candidate
            dir = dir?.parentFile
        }
        error("找不到测试素材 $rel（user.dir=" + System.getProperty("user.dir") + "）")
    }

    private fun loadPack(): CampusPack = CampusPackParser.parsePack(projectFile("campus-packs/private/hue.json").readText())
    private fun loadSample(): String = projectFile("campus-packs/private/fixtures/hue_timetable_sample.html").readText()

    @Test
    fun timetableMetadataAndAllOccurrencesAreParsed() {
        val pack = loadPack()
        val spec = pack.timetableCapability()
        assertNotNull(spec)
        assertEquals("课表", spec.title.values["zh-CN"])
        val html = loadSample()
        val env = mapOf<String, Any?>("body" to html)
        assertEquals(30L, spec.totalWeeks!!.eval(env, pack.defs, pack.captchaModels))
        assertEquals("2026-2027-1", spec.term.eval(env, pack.defs, pack.captchaModels))
        assertEquals(11L, spec.maxSections.eval(env, pack.defs, pack.captchaModels))
        val rows = spec.rows!!.eval(env, pack.defs, pack.captchaModels) as List<*>
        assertEquals(36, rows.size, "详细模式课表应有 36 条上课记录")
        val parsed = rows.map { it as Map<*, *> }
        // 课程名里的红色调课标记（&nbspP）必须清掉，不能带进课程名
        assertTrue(parsed.none { it["name"].toString().contains("&nbsp") || it["name"].toString().endsWith("P") })
        // 周末课程：国家安全教育，星期日（第7天）9-10 节，6-11 周，线上教室
        val safety = parsed.single { it["name"] == "国家安全教育" }
        assertEquals(7L, safety["day"])
        assertEquals(listOf(9L, 10L), safety["sections"])
        assertEquals((6..11).map { it.toLong() }, safety["weeks"])
        assertEquals("刘雯", safety["teacher"])
        assertEquals("APP线上课程学习", safety["room"])
        // 多条记录挤在同一格的课程：周二1-2节，数学分析BⅠ(胡慧,BY416,5,7-16周) + 大学外语Ⅰ(黎闯进,10102,18周)
        val english = parsed.single { it["name"] == "大学外语Ⅰ" && it["day"] == 2L && it["sections"] == listOf(1L, 2L) }
        assertEquals(listOf(18L), english["weeks"])
        assertEquals("黎闯进", english["teacher"])
        assertEquals("10102", english["room"])
        val mathTue = parsed.single { it["name"] == "数学分析BⅠ" && it["day"] == 2L && it["sections"] == listOf(1L, 2L) }
        assertEquals(listOf(5L, 7L, 8L, 9L, 10L, 11L, 12L, 13L, 14L, 15L, 16L), mathTue["weeks"])
        assertEquals("胡慧", mathTue["teacher"])
        assertEquals("BY416", mathTue["room"])
        // 分散周次：周一1-2节 专业认知与职业生涯规划 5,7-11周
        val career = parsed.single { it["name"] == "专业认知与职业生涯规划" && it["sections"] == listOf(1L, 2L) }
        assertEquals(listOf(5L, 7L, 8L, 9L, 10L, 11L), career["weeks"])
        // 一间没有教室的体育课：仍保留（教室为空）
        val peLast = parsed.single { it["name"] == "体育Ⅰ" && it["room"] == "" }
        assertEquals(listOf(18L), peLast["weeks"])
        assertEquals("华厚杰", peLast["teacher"])
    }

    @Test
    fun fakeBrowserFlowThenSyncCreatesThirtyCourses() = runBlocking {
        val pack = loadPack()
        val sample = loadSample()
        val fake = FakeJwxtHttp(sample)
        val runtime = CampusPackRuntime(http = fake, sessionCache = CampusSessionCache())
        val credentials = mapOf("username" to "20260001", "password" to "WrongPass#12345")
        val (courses, result) = runtime.syncTimetable(pack, credentials, emptyList())
        assertEquals(30, result.courseCount, "36 条上课记录按 课程/星期/节次/教室/老师 合并后应为 30 门课")
        assertEquals(30, result.totalWeeks)
        assertEquals("2026-2027-1", result.term)
        assertEquals(11, result.timeSlots.size)
        assertEquals("08:00", result.timeSlots.first().range.substringBefore("-").trim())
        assertTrue(result.startDate.isNullOrBlank(), "教务课表 HTML 没有开学日期，保持目标课表原设置")
        assertEquals(30, courses.size)
        assertTrue(courses.none { it.name.contains("&nbsp") || it.name.endsWith("P") })
        // 周二1-2节 大学外语Ⅰ：18周，黎闯进，10102
        val english = courses.singleOrNull { it.name == "大学外语Ⅰ" && it.dayOfWeek == 2 && it.startSection == 1 } ?: error("NO_ENGLISH")
        assertEquals(18, english.startWeek)
        assertEquals(18, english.endWeek)
        assertEquals(listOf(18), english.selectedWeeks)
        assertEquals("黎闯进", english.teacher)
        assertEquals("10102", english.classroom)
        assertEquals(2, english.endSection)
        // 周一5-6节 数学分析BⅠ：5,7-15,17 周（中间停周的记录不能被压成连续周次）
        val mathMon = courses.singleOrNull { it.name == "数学分析BⅠ" && it.dayOfWeek == 1 && it.startSection == 5 && it.classroom == "BY416" } ?: error("NO_MATHMON")
        assertEquals(listOf(5, 7, 8, 9, 10, 11, 12, 13, 14, 15, 17), mathMon.selectedWeeks)
        assertEquals("BY416", mathMon.classroom)
        // 线上课
        val safety = courses.singleOrNull { it.name == "国家安全教育" } ?: error("NO_SAFETY")
        assertEquals(7, safety.dayOfWeek)
        assertEquals(9, safety.startSection)
        assertEquals(10, safety.endSection)
        assertEquals((6..11).toList(), safety.selectedWeeks)
        // 登录链：szcw → 教务 sso.jsp → rz → jwxt ticket → xsMain → POST xskb_list.do
        assertTrue(fake.calls.any { it == "GET https://jwxt.hue.edu.cn/sso.jsp" }, fake.calls.joinToString(" | "))
        assertTrue(fake.calls.any { it.startsWith("GET https://rz.hue.edu.cn/ZAS/cas/login") })
        assertTrue(fake.calls.any { it.startsWith("GET https://jwxt.hue.edu.cn/sso.jsp?ticket=") })
        assertTrue(fake.calls.any { it == "GET https://jwxt.hue.edu.cn/jsxsd/framework/xsMain.jsp" })
        assertTrue(fake.calls.any { it == "POST https://jwxt.hue.edu.cn/jsxsd/xskb/xskb_list.do" })
        assertEquals(1, fake.calls.count { it == "POST https://jwxt.hue.edu.cn/jsxsd/xskb/xskb_list.do" })
        assertTrue(fake.lastTimetableBody!!.contains("sfFD=1"))
        assertTrue(fake.lastTimetableBody!!.contains("xnxq01id="), "空 xnxq01id 让教务默认当前学期: " + fake.lastTimetableBody)
    }

    private class FakeJwxtHttp(private val sample: String) : HttpService {
        val calls = mutableListOf<String>()
        var lastTimetableBody: String? = null

        private fun html(code: Int, text: String, url: String) = HttpResult(code, text.encodeToByteArray(), finalUrl = url)
        private fun redirect(location: String, url: String) = HttpResult(302, ByteArray(0), finalUrl = url, location = location)

        private fun route(method: String, url: String, body: String?): HttpResult {
            calls += "$method $url"
            return when {
                method == "GET" && url == "https://szcw.hue.edu.cn/xysf/caslogin.aspx" ->
                    html(200, "<p id=\"login-page-flowkey\">flowkey-demo-123</p><p id=\"login-croypto\">ZSIeBjRGhPdJWqvamhupFg==</p>", url)
                method == "POST" && url == "https://sso.hue.edu.cn/cas/login" -> {
                    assertTrue(body!!.contains("username=20260001"))
                    assertTrue(body.contains("password=T4AVXgBz8SToEzo8NQoSRA%3D%3D"), "CAS 密码 AES-128-ECB/PKCS7 密文不符: " + body)
                    redirect("https://szcw.hue.edu.cn/xysf/caslogin.aspx?ticket=ST-szcw-demo", url)
                }
                method == "GET" && url.startsWith("https://szcw.hue.edu.cn/xysf/caslogin.aspx?ticket=") ->
                    redirect("https://szcw.hue.edu.cn/xysf/aAppPage/index.aspx?type=1", url)
                method == "GET" && url.startsWith("https://szcw.hue.edu.cn/xysf/aAppPage/index.aspx") ->
                    html(200, "<html><title>校园统一支付平台</title></html>", url)
                method == "GET" && url == "https://jwxt.hue.edu.cn/sso.jsp" ->
                    html(200, "<script languge='javascript'>window.location.href='https://rz.hue.edu.cn/ZAS/cas/login?client_id=3454b5d41c254123bc41577b5c0326cf&service=https%3A%2F%2Fjwxt.hue.edu.cn%2Fsso.jsp'</script>", url)
                method == "GET" && url.startsWith("https://rz.hue.edu.cn/ZAS/cas/login") ->
                    redirect("https://jwxt.hue.edu.cn/sso.jsp?ticket=ST-jwxt-demo", url)
                method == "GET" && url.startsWith("https://jwxt.hue.edu.cn/sso.jsp?ticket=") ->
                    html(200, "<script>window.location.href='/jsxsd/framework/xsMain.jsp'</script>", url)
                method == "GET" && url == "https://jwxt.hue.edu.cn/jsxsd/framework/xsMain.jsp" ->
                    html(200, "<html><title>教学一体化服务平台</title><body>xsMain 学期理论课表</body></html>", url)
                method == "POST" && url == "https://jwxt.hue.edu.cn/jsxsd/xskb/xskb_list.do" -> {
                    lastTimetableBody = body
                    html(200, sample, url)
                }
                else -> error("unexpected request: $method $url body=" + body?.take(120))
            }
        }

        override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Long): HttpResult = route("GET", url, null)
        override suspend fun post(url: String, body: String, contentType: String, headers: Map<String, String>): HttpResult = route("POST", url, body)
        override suspend fun request(method: String, url: String, body: String?, contentType: String?, headers: Map<String, String>): HttpResult = route(method, url, body)
        override suspend fun requestEx(method: String, url: String, body: String?, contentType: String?, headers: Map<String, String>, followRedirects: Boolean): HttpResult = route(method, url, body)
    }
}
