package com.haooz.chedule.ui.activities.campus

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.haooz.chedule.data.campus.CampusPack
import com.haooz.chedule.data.campus.CampusPackRepository
import com.haooz.chedule.data.campus.CampusPackStore
import com.haooz.chedule.data.campus.CampusRecordsSpec
import com.haooz.chedule.data.platform.DisplayLang
import com.haooz.chedule.i18n.CampusStr
import com.haooz.chedule.ui.components.DocumentPageScaffold
import com.haooz.chedule.ui.components.LazyPageEmptyState
import com.haooz.chedule.ui.components.text.material.Text
import com.haooz.nexioui.card.Card
import com.haooz.nexioui.theme.NexioTheme

/** 内置的固定能力 id（有专门页面）；其余 records 能力都算「生活服务」自定义项。 */
internal val BuiltinRecordCapabilityIds = setOf("exams", "grades", "credits", "classrooms")

/** 已安装且已配置完成的个人/官方功能包里的自定义 records 能力（如 electricity 电费）。 */
internal fun configuredCustomRecordCapabilities(): List<Pair<CampusPack, CampusRecordsSpec>> =
    CampusPackRepository.shared.installedPacks()
        .filter { CampusPackStore.isConfigured(it) }
        .sortedBy { it.id }
        .flatMap { pack ->
            pack.recordsCapabilities()
                .filter { it.id !in BuiltinRecordCapabilityIds }
                .map { pack to it }
        }

/**
 * 校园「生活服务」：列出功能包里除成绩/考试/学分以外的 records 能力（电费、网费、校园卡…）。
 * 点开任意一项 → 通用记录页（与成绩同一套渲染：标题 + 若干「列名 值」），数据来自功能包声明的请求与映射。
 */
@Composable
internal fun CampusLifeServicesScreen(onBack: () -> Unit) {
    val lang = DisplayLang.tag
    val colors = NexioTheme.colorScheme
    var opened by remember { mutableStateOf<Pair<CampusPack, CampusRecordsSpec>?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val services = remember(revision) { configuredCustomRecordCapabilities() }
    val current = opened
    if (current != null) {
        val (pack, spec) = current
        DocumentPageScaffold(
            title = spec.title.resolve(lang).ifBlank { CampusStr.lifeServices() },
            onBack = { opened = null },
            recordKey = listOf(pack.id, spec.id, revision),
        ) { behavior, liquidGlassBackdrop ->
            PackRecordsView(
                behavior = behavior,
                pack = pack,
                spec = spec,
                credentials = CampusPackStore.get(pack.id),
                liquidGlassBackdrop = liquidGlassBackdrop,
            )
        }
        return
    }
    DocumentPageScaffold(
        title = CampusStr.lifeServices(),
        onBack = onBack,
        recordKey = listOf(revision, services.size, lang),
    ) { behavior, _ ->
        if (services.isEmpty()) {
            CampusList(behavior) {
                item(key = "life_empty") {
                    LazyPageEmptyState(
                        CampusIcons.life,
                        CampusStr.packEmpty(),
                        CampusStr.lifeEmptyHint(),
                    )
                }
            }
        } else {
            CampusList(behavior) {
                items(count = services.size, key = { index -> services[index].first.id + "/" + services[index].second.id }) { index ->
                    val (pack, spec) = services[index]
                    Card(
                        onClick = { opened = pack to spec },
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                        showIndication = true,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = spec.title.resolve(lang).ifBlank { spec.id },
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.onSurface,
                                )
                                Text(
                                    text = pack.name.resolve(lang).ifBlank { pack.id },
                                    fontSize = 12.sp,
                                    color = colors.onSurfaceVariantActions,
                                    modifier = Modifier.padding(top = 3.dp),
                                )
                            }
                            Text(text = "›", fontSize = 20.sp, color = colors.primary)
                        }
                    }
                }
            }
        }
    }
}
