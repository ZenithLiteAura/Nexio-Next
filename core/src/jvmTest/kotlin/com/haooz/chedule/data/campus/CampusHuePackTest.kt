package com.haooz.chedule.data.campus

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 内置的湖北第二师范学院校园包（hue.json）解析 + 关键表达式/加密向量的离线校验。 */
class CampusHuePackTest {

    private fun hueFile(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(5) {
            val candidate = File(dir, "campus-packs/private/hue.json")
            if (candidate.isFile) return candidate
            dir = dir?.parentFile
        }
        error("找不到 campus-packs/private/hue.json（user.dir=" + System.getProperty("user.dir") + "）")
    }

    @Test
    fun packParsesWithAutoLoginAndElectricityCapability() {
        val pack = CampusPackParser.parsePack(hueFile().readText())
        assertEquals("hue_electricity", pack.id)
        // 标题只写学校名，不再带「· 校园服务」
        assertEquals("湖北第二师范学院", pack.name.values["zh-CN"])
        // 描述已精简
        assertEquals("湖北第二师范学院：统一认证自动登录，查询电费、同步课表。", pack.description.values["zh-CN"])
        assertEquals(listOf("username", "password"), pack.fields.map { it.key })
        val login = pack.login
        assertNotNull(login)
        // 0:取 CAS 登录页 1:提交 CAS 2:打开教务 sso.jsp 3:rz→教务 SSO 4:进入 xsMain
        assertEquals(5, login.steps.size)
        // 登录第二步必须用 AES-ECB + Base64 密钥加密密码（与 Wisedu CAS login-croypto 一致）
        val body = login.steps[1].request.body.toMap()
        assertEquals("aesEcbEncryptB64(password, croypto)", body["password"]?.toString())
        assertEquals("aesEcbEncryptB64('{}', croypto)", body["captcha_payload"]?.toString())
        val records = pack.recordsCapabilities().single { it.id == "electricity" }
        // 用户要求：能力名只叫「电费」，不要括号后缀「（剩余电量）」
        assertEquals("电费", records.title.values["zh-CN"])
        assertEquals("https://szcw.hue.edu.cn/xysf/aAppPage/index.aspx/GetRechargeInfo", pack.defs["electricityApi"]?.eval(emptyMap()) as String?)
        assertTrue(records.request.url.toString().contains("electricityApi"))
        // 电费不是直接查：必须先选 楼区 → 楼栋 → 楼层 → 房间/电表，最终请求只带选中的电表号
        assertEquals(listOf("areaId", "architectureKey", "floor", "meterId"), records.inputs.map { it.key })
        assertEquals("{'rybh': meterId, 'category': 'Synjones'}", records.request.bodyJson?.toString())
        val area = records.inputs[0]
        val building = records.inputs[1]
        val floor = records.inputs[2]
        val meter = records.inputs[3]
        assertEquals("szcwApiBase + 'GetDfLdInfo'", area.request?.url?.toString())
        assertEquals("szcwApiBase + 'GetFjInfoInfo'", building.request?.url?.toString())
        assertEquals("{'loudong': areaId}", building.request?.bodyJson?.toString())
        assertEquals("szcwApiBase + 'GetDbInfo'", meter.request?.url?.toString())
        assertEquals("{'loudong': architectureKey, 'lc': floor}", meter.request?.bodyJson?.toString())
        assertNotNull(floor.options)
    }

    @Test
    fun cascadingOptionsAreGeneratedFromSelectedParents() {
        val pack = CampusPackParser.parsePack(hueFile().readText())
        val spec = pack.recordsCapabilities().single { it.id == "electricity" }
        val floor = spec.inputs.first { it.key == "floor" }
        val env = mapOf<String, Any?>("architectureKey" to "101-2-5-层")
        val raw = floor.options!!.eval(env, pack.defs, pack.captchaModels) as List<*>
        // 与支付平台前端一致：for (i = ArchitectureBegin; i < ArchitectureStorys + 1; i++) 选项值=i，文案=i+ArchitectureUnit
        val mapped = raw.map { item ->
            val itemEnv = env + ("item" to item)
            (floor.value!!.eval(itemEnv, pack.defs, pack.captchaModels) as String?) to (floor.label!!.eval(itemEnv, pack.defs, pack.captchaModels) as String?)
        }
        assertEquals(listOf("2" to "2层", "3" to "3层", "4" to "4层", "5" to "5层"), mapped)

        // 楼区/楼栋/房间接口的 Content 是 JSON 字符串：jsonDecode 后按字段映射
        val decoded = CampusExpr.parse("jsonDecode(str(body['d']['Content']))").eval(
            mapOf("body" to mapOf("d" to mapOf("Content" to "[{\"AreaID\":\"3\",\"AreaName\":\"东区\"}]"))),
            pack.defs, pack.captchaModels,
        ) as List<*>
        val areaItem = decoded.single() as Map<*, *>
        assertEquals("3", spec.inputs[0].value!!.eval(mapOf("item" to areaItem), pack.defs, pack.captchaModels))
        assertEquals("东区", spec.inputs[0].label!!.eval(mapOf("item" to areaItem), pack.defs, pack.captchaModels))
    }

    @Test
    fun aesEcbEncryptB64MatchesReferenceVector() {
        // 参考向量由 OpenSSL/Node aes-128-ecb + PKCS7 生成（密钥为 Base64 文本解码后的 16 字节）
        val expr = CampusExpr.parse("aesEcbEncryptB64('WrongPass#12345', 'ZSIeBjRGhPdJWqvamhupFg==')")
        assertEquals("T4AVXgBz8SToEzo8NQoSRA==", expr.eval(emptyMap()) as String?)
        val payload = CampusExpr.parse("aesEcbEncryptB64('{}', 'ZSIeBjRGhPdJWqvamhupFg==')")
        assertEquals("eYwLxTBu5kOMFBoxdcmkpg==", payload.eval(emptyMap()) as String?)
    }

    @Test
    fun hiddenFieldsAreExtractedFromCasLoginHtml() {
        val html = "<p id=\"login-page-flowkey\">flow-abc_123</p>\n<p id=\"signature\">x</p>" +
            "<div style=\"display: none\"><p id=\"login-croypto\">ZSIeBjRGhPdJWqvamhupFg==</p></div>"
        val pack = CampusPackParser.parsePack(hueFile().readText())
        val outputs = pack.login!!.steps[0].outputs.toMap()
        val env = mapOf("body" to html)
        assertEquals("flow-abc_123", outputs["execution"]!!.eval(env, pack.defs, pack.captchaModels) as String?)
        assertEquals("ZSIeBjRGhPdJWqvamhupFg==", outputs["croypto"]!!.eval(env, pack.defs, pack.captchaModels) as String?)
    }

    @Test
    fun loginErrorMessageIsExtractedFromCasErrorPage() {
        val errorHtml = "<div class=\"alert alert-danger\" id=\"login-error-msg\" > <span >用户名或密码错误</span > </div>"
        val pack = CampusPackParser.parsePack(hueFile().readText())
        val message = pack.login!!.message!!.eval(mapOf("body" to errorHtml, "finalUrl" to "https://sso.hue.edu.cn/cas/login", "httpStatus" to 401L), pack.defs, pack.captchaModels)
        assertEquals("用户名或密码错误", message as String?)
        // 错误页不应被判为登录成功
        val ok = CampusExpr.parse(pack.login!!.success.toString()).eval(mapOf("body" to errorHtml, "finalUrl" to "https://sso.hue.edu.cn/cas/login", "httpStatus" to 401L), pack.defs, pack.captchaModels)
        assertEquals(false, truthy(ok))
    }

    @Test
    fun electricityResponseMapsToBalanceRecord() {
        val pack = CampusPackParser.parsePack(hueFile().readText())
        val spec = pack.recordsCapabilities().single { it.id == "electricity" }
        val czxxJson = "{\"account\":\"1719\",\"balance\":33.85}"
        val info = mapOf<String, Any?>(
            "Balance" to 33.85, "Czzjh" to "1719", "State" to "正常", "ReadTime" to "2026/12/19 20:47:18",
            // 平台返回的累计示数字段名就是拼错的 ZVlaue（与示例响应一致）
            "ZVlaue" to "10418.15",
            "Czxx" to czxxJson, "Czzjlx" to "电量",
        )
        val body: Map<String, Any?> = mapOf("d" to mapOf(
            "IsSuccess" to true, "RetCode" to "T", "RetMsg" to "执行成功",
            "Content" to mapOf("PayAble" to true, "CzThirdInfo" to info),
        ))
        val env = mapOf<String, Any?>("body" to body)
        assertTrue(truthy(spec.check!!.eval(env, pack.defs, pack.captchaModels)))
        val rows = spec.rows!!.eval(env, pack.defs, pack.captchaModels) as List<*>
        assertEquals(1, rows.size)
        val rowEnv = env + ("row" to rows[0])
        val title = spec.rowTitle.eval(rowEnv, pack.defs, pack.captchaModels)
        assertEquals("剩余电量 33.85 度", title as String?)
        // 卡片只展示：标题「剩余电量 xx 度」+ 两行明细「总示数」「最后抄表时间」；不再有 当前余额/账户/状态 等冗余小标题
        assertEquals(listOf("总示数", "最后抄表时间"), spec.columns.map { it.label!!.values["zh-CN"] })
        val values = spec.columns.map { it.expr.eval(rowEnv, pack.defs, pack.captchaModels)?.toString() }
        assertEquals(listOf<String?>("10418.15 KW/H", "2026/12/19 20:47:18"), values)
        // 界面按 columns 拼出明细：每项 "标签 值"，并逐行渲染
        val details = spec.columns.mapIndexed { i, column -> column.label!!.values["zh-CN"] + " " + values[i] }
        assertEquals(listOf("总示数 10418.15 KW/H", "最后抄表时间 2026/12/19 20:47:18"), details)
        // 响应解析成 JSON 原始值：解析失败的业务码不应通过 check
        val failedBody: Map<String, Any?> = mapOf("d" to mapOf("IsSuccess" to false, "RetCode" to "N", "RetMsg" to "会话已过期"))
        assertEquals(false, truthy(spec.check!!.eval(mapOf("body" to failedBody), pack.defs, pack.captchaModels)))
        assertEquals("会话已过期", spec.message!!.eval(mapOf("body" to failedBody), pack.defs, pack.captchaModels) as String?)
    }
}
