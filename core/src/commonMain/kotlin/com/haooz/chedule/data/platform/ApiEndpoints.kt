package com.haooz.chedule.data.platform

/**
 * Nexio Next 自建云端接口（ZenithLiteAura，Cloudflare Worker + ADMIN_KV）。
 * 已接入能力：课表分享口令、反馈/开发进度、AI 教务脚本上传、匿名安装/活跃统计。
 * 原项目的公告、赞赏、旧加密 AI 等在新站没有实现（404），这里保持不可解析占位，禁止误调用。
 */
object ApiEndpoints {
    const val BASE = "https://zenithliteaura.site/Nexio-Next"

    const val SHARE = "$BASE/api/share"
    const val FEEDBACK = "$BASE/api/feedback"
    const val AI_EDU_SCRIPTS = "$BASE/api/ai/edu-scripts"
    // 匿名上报（install / active）：新站 ADMIN_KV 统计接口，客户端仅在隐私同意后上报
    const val STATS_REPORT = "$BASE/api/stats/report"

    // 新站明确不提供的接口：保留给旧代码/单测编译，但绝不指向任何真实服务器
    private const val DISABLED_BASE = "https://api.nexio-next.invalid"
    const val NOTICE = "$DISABLED_BASE/api/notice"
    const val APPRECIATIONS = "$DISABLED_BASE/api/appreciations"
    const val APPRECIATIONS_TOP = "$DISABLED_BASE/api/appreciations/top"
    const val AI = "$DISABLED_BASE/api/ai"
}
