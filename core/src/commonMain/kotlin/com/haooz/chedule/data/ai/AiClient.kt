package com.haooz.chedule.data.ai

import com.haooz.chedule.data.platform.ApiEndpoints
import com.haooz.chedule.data.platform.HttpService
import com.haooz.chedule.data.platform.StatsReporter
import com.haooz.chedule.data.util.jsonToPlainValue
import com.haooz.chedule.data.util.optInt
import com.haooz.chedule.data.util.optJsonArray
import com.haooz.chedule.data.util.optJsonObject
import com.haooz.chedule.data.util.optString
import com.haooz.chedule.data.util.parseJsonObject
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * AI 调用的结果。
 *
 * 刻意不用「失败一律 null」：这条链路跨了加密、HTTP、服务端、模型四段，
 * 全都返回 null 时用户只看到一句「失败」，分不清是没网、没配公钥、服务端拒了
 * 还是模型没按格式回。每种失败都有自己的说法，界面直接显示 [Error.message]。
 */
sealed class AiResult<out T> {
    /** @param remaining 今天还剩几次；服务端没给就是 null */
    data class Ok<T>(val value: T, val remaining: Int? = null) : AiResult<T>()
    data class Error(val message: String) : AiResult<Nothing>()
}

/**
 * 云端 AI 客户端。
 *
 * ## 自带服务商（BYOK）
 *
 * 所有 AI 请求都直连用户在「AI 功能」页填的服务商：key 只在本机，不经过我们的服务器。
 *
 * ## 加密
 *
 * 每条请求都现开一个 [AiCryptoSession]：会话密钥一次性，请求与响应共用同一把。
 */
class AiClient(
    private val http: HttpService,
    private val baseUrl: String = DEFAULT_BASE_URL,
) {

    /**
     * 缩略态文案精简：把课程名和上课地点一起交给云端 AI，拿回一张「原名=缩写」对照。
     *
     * 两类条目混在一张表里：客户端做的是纯文本替换，键互不重叠，没必要分两张表。
     */
    suspend fun shrinkLabels(
        classrooms: List<String>,
        courses: List<String>,
    ): AiResult<List<Pair<String, String>>> {
        val cleanRooms = classrooms.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val cleanCourses = courses.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanRooms.isEmpty() && cleanCourses.isEmpty()) {
            return AiResult.Error("课表里还没有课程名和地点")
        }

        // 只走用户自带服务商（BYOK）
        val byok = AiByokStore.load()
        if (!byok.isUsable) {
            return AiResult.Error("请先在「AI 功能」页填写模型服务商与 API key")
        }
        return AiDirectClient(http).shrinkLabels(classrooms = cleanRooms, courses = cleanCourses)
    }

    /**
     * 测试本机配置的服务商能否接通（只发一条最小请求）。
     *
     * @return 耗时（毫秒）
     */
    suspend fun testByokConnection(): AiResult<Long> {
        val cfg = AiByokStore.load()
        if (!cfg.isUsable) return AiResult.Error("服务商配置不完整")
        return AiDirectClient(http).ping(cfg)
    }


    companion object {
        /** 与 `NoticeFetcher` / `StatsReporter` 等服务地址同源。 */
        const val DEFAULT_BASE_URL = ApiEndpoints.AI

        /** 服务端 `AI_TASKS` 里上课地点精简的任务名，逐字不能改。 */
        const val TASK_SHRINK_CLASSROOMS = "shrink_classrooms"
    }
}

/**
 * 混合加密信封：会话密钥 RSA-OAEP 加密为 [ek]，正文 AES-256-GCM 为 [iv]/[ct]，响应复用同一会话密钥。
 * @property ek RSA-OAEP 加密的会话密钥（base64）
 * @property iv AES-GCM 的 12 字节 nonce（base64）
 * @property ct 密文含 16 字节 GCM tag（base64）
 */
data class AiEnvelope(val ek: String, val iv: String, val ct: String)

/** 服务端 RSA 公钥（PEM/SPKI）；换服务器或密钥对后须同步更新，否则 AI 不可用。 */
object AiServerKey {

    private const val PLACEHOLDER = "REPLACE_WITH_SERVER_PUBLIC_KEY"

    /** 线上服务端公钥（`/api/ai/public-key`）；[isConfigured] 为 false 时 AI 调用一律跳过。 */
    val PUBLIC_KEY_PEM = """
        -----BEGIN PUBLIC KEY-----
        MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA49D6/61K00ruiFPLyjuZ
        FuBkZgf04YLyQoVac6JMyRTZGIyqxqiD6XgK+NNNasZFgkJZIZ2zCcopKPOy56sd
        yAK+NCDtOTs2uvFPutUR01/zFDrpMV4xYB+0zMRqfM4whovta4q6AihkLgyunhBE
        joHe7NOWDYznweHSCOWjGz+66u1jKVzX+TX7nkT34GVJIiEHtfhR9sB2MzPISK9X
        3w0PAdGRNCj/VhXgwkPsAMfqYw5XTgg0N01mB1OJUkcrNRtKCueVcteNEckU6hRm
        Ph+kmHLKhwaG0v7d3HuYCiQhdGCQ6prOQfmjjmyjL38xaCLV4VSts9lBNDoQWSSk
        lQIDAQAB
        -----END PUBLIC KEY-----
    """.trimIndent()

    fun isConfigured(): Boolean = PUBLIC_KEY_PEM != PLACEHOLDER
}

/**
 * 把 PEM 正文解成 DER 字节：剔掉 `\r`、`-----` 行与首尾空白。
 *
 * 只取正文再 base64 解码，是因为公钥常量里带换行与缩进（`trimIndent()` 之后仍有 `\n`）。
 * 四端（JCA 与 Rust）共用这一份，避免「谁的 PEM 容错更宽」这种低级分歧。
 *
 * @throws IllegalArgumentException 正文为空或不是合法 base64
 */
@OptIn(ExperimentalEncodingApi::class)
internal fun decodePublicKeyPem(pem: String): ByteArray {
    val body = pem
        .replace("\r", "")
        .lineSequence()
        .filterNot { it.startsWith("-----") }
        .joinToString("")
        .trim()
    require(body.isNotEmpty()) { "公钥 PEM 为空" }
    return Base64.decode(body)
}

/**
 * 一次 AI 调用的加密会话。
 *
 * 构造时就地生成会话密钥并算出 [wrappedKey]（被公钥加密的形态）。
 * 加密实现按平台分两路：iOS 与鸿蒙走 Rust（`native/nexio-native/src/ai_crypto.rs`，
 * C ABI），Android 与桌面走 JVM 自带的 JCA。两路的参数一致性由
 * `AiCryptoSessionTest` 里那组共享向量钉住，改任何一端都会有一边变红。
 *
 * @throws IllegalStateException 公钥不可用或这端没有加密能力
 */
expect class AiCryptoSession(publicKeyPem: String) {

    /** 被服务端公钥加密后的会话密钥（base64）。 */
    val wrappedKey: String

    /** 把请求正文封成信封。 */
    fun encrypt(plainText: String): AiEnvelope

    /** 解开服务端回的响应体。密文被改过或密钥不对时抛异常。 */
    fun decrypt(iv: String, ct: String): String
}
