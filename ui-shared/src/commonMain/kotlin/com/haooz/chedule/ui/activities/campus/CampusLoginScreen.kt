package com.haooz.chedule.ui.activities.campus

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.haooz.chedule.data.backup.NoopScheduleFileController
import com.haooz.chedule.data.backup.ScheduleFileController
import com.haooz.chedule.data.campus.CampusFieldKind
import com.haooz.chedule.data.campus.CampusInputStore
import com.haooz.chedule.data.campus.CampusPack
import com.haooz.chedule.data.campus.CampusPackCategory
import com.haooz.chedule.data.campus.CampusPackRepository
import com.haooz.chedule.data.campus.CampusPackRuntime
import com.haooz.chedule.data.campus.CampusPackStore
import com.haooz.chedule.data.campus.CampusPackSummary
import com.haooz.chedule.data.campus.CampusRecord
import com.haooz.chedule.data.campus.CampusRecordOption
import com.haooz.chedule.data.campus.CampusRecordsCache
import com.haooz.chedule.data.campus.CampusRecordsSpec
import com.haooz.chedule.data.platform.DisplayLang
import com.haooz.chedule.data.platform.ioDispatcher
import com.haooz.chedule.data.platform.showToast
import com.haooz.chedule.i18n.CampusStr
import com.haooz.chedule.i18n.CommonStr
import com.haooz.chedule.ui.navigation.AppRoute
import com.haooz.chedule.ui.navigation.LocalAppRouter
import com.haooz.chedule.ui.components.DocumentPageScaffold
import com.haooz.chedule.ui.components.LazyPageEmptyState
import com.haooz.chedule.ui.components.SettingInputRow
import com.haooz.chedule.ui.components.pageTopExtra
import com.haooz.chedule.ui.components.text.material.Text
import com.haooz.chedule.ui.utils.AppMaterialSettings
import com.haooz.nexioui.button.ButtonDefaults
import com.haooz.nexioui.button.FlatTextButton
import com.haooz.nexioui.card.Card
import com.haooz.nexioui.dropdown.DropdownEntry
import com.haooz.nexioui.dropdown.DropdownItem
import com.haooz.nexioui.dropdown.OptionDropdownMenu
import com.haooz.nexioui.icon.NexioIcons
import com.haooz.nexioui.icon.extended.Close
import com.haooz.nexioui.progressindicator.CircularProgressIndicator
import com.haooz.nexioui.scaffold.Scaffold
import com.haooz.nexioui.scrolledge.scrollEdge
import com.haooz.nexioui.searchbar.InputField
import com.haooz.nexioui.searchbar.SearchBar
import com.haooz.nexioui.smalltitle.SmallTitle
import com.haooz.nexioui.surface.Surface
import com.haooz.nexioui.theme.NexioTheme
import com.haooz.nexioui.topappbar.CollapsibleTopAppBarDefaults
import com.haooz.nexioui.topappbar.SharedScrollBehavior
import com.haooz.nexioui.topappbar.collapsibleTopInset
import com.haooz.nexioui.topbarmaterial.LocalTopBarMaterial
import com.haooz.nexioui.window.isTabletWidth
import com.haooz.softglass.backdrop.GlassBackdrop
import com.haooz.softglass.shape.ContinuousCapsule
import com.haooz.softglass.shape.ContinuousRoundedRectangle
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * 校园登录方式页：版式与「教务导入」一致（折叠顶栏 + 右上角更新 + 搜索 + 分类标签 + 文本列表）。
 * 列表数据来自云端功能包目录，点开已下载的包进入详情；详情界面全部由包清单驱动。
 */
@Composable
internal fun CampusLoginScreen(
    onBack: () -> Unit,
    filePicker: ScheduleFileController = NoopScheduleFileController,
) {
    val repository = remember { CampusPackRepository.shared }
    // 本机正式版：仓库锁定为只使用内置的湖北二师个人本地包（无云端目录/不下载/不可导入其它包）
    val localOnly = repository.localOnly
    val scope = rememberCoroutineScope()
    val hapticFeedback = LocalHapticFeedback.current
    val lang = DisplayLang.tag
    var catalogue by remember { mutableStateOf(repository.cachedCatalogue()?.packs) }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var installedIds by remember { mutableStateOf(repository.installedIds()) }
    var downloadingId by remember { mutableStateOf<String?>(null) }
    var selectedId by remember { mutableStateOf(repository.selectedPackId()) }
    var searchQuery by remember { mutableStateOf("") }
    var searchExpanded by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var packRevision by remember { mutableIntStateOf(0) }
    var pickingDebugPack by remember { mutableStateOf(false) }
    var pickingLocalPack by remember { mutableStateOf(false) }
    // 点开任意 records 能力（成绩/考试/学分或包自定义能力）时的通用记录页
    var viewingCapability by remember { mutableStateOf<Pair<String, CampusRecordsSpec>?>(null) }
    val selectedPack = remember(selectedId, installedIds, packRevision) {
        selectedId?.let { repository.installedPack(it) }
    }
    val viewing = viewingCapability?.takeIf { it.first == selectedPack?.id }?.second

    fun refresh() {
        if (localOnly) return
        if (refreshing) return
        refreshing = true
        error = null
        scope.launch {
            try {
                val next = withContext(ioDispatcher) { repository.refreshCatalogue() }
                catalogue = next.packs
                showToast(CampusStr.packUpdateSuccess())
            } catch (e: Exception) {
                val message = CampusStr.packUpdateFailed(e.message ?: e.toString())
                error = message
                showToast(message)
                if (catalogue == null) catalogue = repository.cachedCatalogue()?.packs
            } finally {
                refreshing = false
            }
        }
    }

    fun download(summary: CampusPackSummary) {
        if (localOnly) return
        if (downloadingId != null) return
        downloadingId = summary.id
        error = null
        scope.launch {
            try {
                withContext(ioDispatcher) { repository.downloadPack(summary) }
                installedIds = repository.installedIds()
                repository.selectPack(summary.id)
                selectedId = summary.id
            } catch (e: Exception) {
                error = CampusStr.packDownloadFailed(e.message ?: e.toString())
            } finally {
                downloadingId = null
            }
        }
    }

    fun pickDebugPack() {
        if (localOnly) return
        if (pickingDebugPack) return
        pickingDebugPack = true
        filePicker.openTextFile(listOf("application/json", "text/plain", "*/*")) { text ->
            pickingDebugPack = false
            if (text == null) return@openTextFile
            scope.launch {
                try {
                    val pack = withContext(ioDispatcher) { repository.loadDebugPack(text) }
                    installedIds = repository.installedIds()
                    repository.selectPack(pack.id)
                    selectedId = pack.id
                    viewingCapability = null
                    error = null
                    packRevision++
                } catch (e: Exception) {
                    error = CampusStr.packDebugFailed(e.message ?: e.toString())
                }
            }
        }
    }

    /** 导入个人本地功能包：持久保存到应用私有目录，重启后仍在、官方目录刷新不覆盖。 */
    fun pickLocalPack() {
        if (localOnly) return
        if (pickingLocalPack) return
        pickingLocalPack = true
        filePicker.openTextFile(listOf("application/json", "text/plain", "*/*")) { text ->
            pickingLocalPack = false
            if (text == null) return@openTextFile
            scope.launch {
                try {
                    val pack = withContext(ioDispatcher) { repository.installLocalPack(text) }
                    installedIds = repository.installedIds()
                    repository.selectPack(pack.id)
                    selectedId = pack.id
                    viewingCapability = null
                    error = null
                    packRevision++
                    showToast(CampusStr.packImportLocalDone())
                } catch (e: Exception) {
                    error = CampusStr.packDebugFailed(e.message ?: e.toString())
                }
            }
        }
    }

    fun checkUpdates() {
        if (localOnly) return
        if (refreshing) return
        refreshing = true
        error = null
        scope.launch {
            try {
                if (selectedPack != null) {
                    withContext(ioDispatcher) { repository.updateInstalledPack(selectedPack) }
                    catalogue = repository.cachedCatalogue()?.packs ?: catalogue
                    installedIds = repository.installedIds()
                    packRevision++
                } else {
                    val next = withContext(ioDispatcher) { repository.refreshCatalogue() }
                    catalogue = next.packs
                }
                showToast(CampusStr.packUpdateSuccess())
            } catch (e: Exception) {
                val message = CampusStr.packUpdateFailed(e.message ?: e.toString())
                error = message
                showToast(message)
            } finally {
                refreshing = false
            }
        }
    }

    LaunchedEffect(Unit) {
        // 本地指定版：不拉云端目录、不检查云端包更新
        if (!localOnly && repository.catalogueNeedsRefresh()) refresh()
    }

    LaunchedEffect(selectedId) {
        viewingCapability = null
        if (!localOnly && repository.packCheckNeedsRefresh()) {
            checkUpdates()
        }
    }

    val isTablet = isTabletWidth()
    val horizontalPadding = if (isTablet) 20.dp else 16.dp
    val isDetail = selectedPack != null
    val searchIsLightTheme = !NexioTheme.isDark

    DocumentPageScaffold(
        title = viewing?.title?.resolve(lang)?.takeIf { it.isNotBlank() }
            ?: selectedPack?.name?.resolve(lang)
            ?: CampusStr.loginMethods(),
        onBack = { if (viewing != null) viewingCapability = null else onBack() },
        recordKey = listOf(selectedId, installedIds, catalogue, error, refreshing, downloadingId, searchQuery, searchExpanded, selectedTab, lang, viewing?.id),
        endAction = if (viewing != null || localOnly) null else { { backdropAlpha, shadowAlpha, backdrop ->
            RefreshAction(
                loading = refreshing,
                backdrop = backdrop,
                backdropAlpha = backdropAlpha,
                shadowAlpha = shadowAlpha,
                onClick = { if (isDetail) checkUpdates() else refresh() },
            )
        } },
        headerOverlay = if (!isDetail) {
            { backdrop, _ ->
                val glassDisabled = AppMaterialSettings.isNoneTier()
                val material = LocalTopBarMaterial.current
                // 非无材质档时让搜索框始终处于玻璃状态，启用 SearchBar 的融球/水滴链
                val glassAlpha: () -> Float = if (glassDisabled) { { 0f } } else { { 1f } }
                val searchBackdrop = if (glassDisabled) null else backdrop
                Column(Modifier.fillMaxWidth()) {
                    SearchBar(
                        modifier = Modifier.padding(
                            top = 8.dp,
                            bottom = 6.dp,
                            start = (horizontalPadding - 10.dp).coerceAtLeast(0.dp),
                            end = (horizontalPadding - 10.dp).coerceAtLeast(0.dp),
                        ),
                        inputField = {
                            InputField(
                                query = searchQuery,
                                onQueryChange = { searchQuery = it },
                                onSearch = { searchExpanded = false },
                                expanded = searchExpanded,
                                onExpandedChange = { searchExpanded = it },
                                label = CampusStr.packSearch(),
                                backdrop = searchBackdrop,
                                backdropAlpha = glassAlpha(),
                                shadowAlpha = glassAlpha(),
                                isLightTheme = { searchIsLightTheme },
                            )
                        },
                        expanded = searchExpanded,
                        onExpandedChange = { searchExpanded = it },
                        actionIcon = NexioIcons.Normal.Close,
                        onActionClick = {
                            searchExpanded = false
                            searchQuery = ""
                        },
                        backdrop = searchBackdrop,
                        backdropAlpha = glassAlpha(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = horizontalPadding, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(CampusStr.tabSchoolExclusive(), CampusStr.tabGeneralTools()).forEachIndexed { index, tabName ->
                            val isSelected = selectedTab == index
                            Surface(
                                modifier = Modifier
                                    .clip(ContinuousRoundedRectangle(20.dp))
                                    .clickable {
                                        hapticFeedback.performHapticFeedback(HapticFeedbackType.VirtualKey)
                                        selectedTab = index
                                    },
                                color = if (isSelected) NexioTheme.colorScheme.primary else NexioTheme.colorScheme.surfaceVariant,
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 16.dp).height(35.dp).clip(ContinuousCapsule()),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = tabName,
                                        fontSize = 14.sp,
                                        color = if (isSelected) NexioTheme.colorScheme.onPrimary else NexioTheme.colorScheme.onSurfaceVariantActions,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else null,
    ) { behavior, _ ->
        if (selectedPack != null && viewing != null) {
            PackRecordsView(
                behavior = behavior,
                pack = selectedPack,
                spec = viewing,
                credentials = CampusPackStore.get(selectedPack.id),
            )
        } else if (selectedPack != null) {
            CampusPackDetail(
                behavior = behavior,
                pack = selectedPack,
                onUninstall = {
                    repository.uninstall(selectedPack.id)
                    installedIds = repository.installedIds()
                    selectedId = null
                    viewingCapability = null
                },
            )
        } else {
            // 本地功能包不在官方目录里：直接显示在列表最前（按当前 tab / 搜索词过滤），否则返回列表后找不到它
            val localSummaries = remember(packRevision, installedIds, selectedTab, searchQuery, lang) {
                val query = searchQuery.trim()
                val category = if (selectedTab == 0) CampusPackCategory.SCHOOL else CampusPackCategory.TOOL
                repository.installedPacks()
                    .filter { repository.isLocalPack(it.id) && it.category == category }
                    .filter { query.isEmpty() || it.name.resolve(lang).contains(query, true) || it.description.resolve(lang).contains(query, true) }
                    .map { pk ->
                        com.haooz.chedule.data.campus.CampusPackSummary(
                            id = pk.id, name = pk.name, description = pk.description, version = pk.version,
                            maintainer = pk.maintainer,
                            capabilities = pk.capabilities.map { com.haooz.chedule.data.campus.CampusCapabilitySummary(it.id, it.title) },
                            path = com.haooz.chedule.data.campus.CampusPackParser.expectedPath(pk.id),
                            category = pk.category,
                        )
                    }
            }
            val filtered = remember(catalogue, selectedTab, searchQuery, lang) {
                val query = searchQuery.trim()
                val category = if (selectedTab == 0) CampusPackCategory.SCHOOL else CampusPackCategory.TOOL
                catalogue.orEmpty().filter { item ->
                    val tabMatch = item.category == category
                    val searchMatch = query.isEmpty() ||
                        item.name.resolve(lang).contains(query, ignoreCase = true) ||
                        item.description.resolve(lang).contains(query, ignoreCase = true) ||
                        item.capabilities.any { it.title.resolve(lang).contains(query, ignoreCase = true) }
                    tabMatch && searchMatch
                }
            }
            val localIdsNow = localSummaries.mapTo(HashSet()) { it.id }
            PackList(
                behavior = behavior,
                horizontalPadding = horizontalPadding,
                refreshing = refreshing,
                error = error,
                packs = localSummaries + filtered.filterNot { it.id in localIdsNow },
                searching = searchQuery.isNotBlank(),
                installedIds = installedIds,
                downloadingId = downloadingId,
                onOpen = {
                    repository.selectPack(it)
                    selectedId = it
                },
                onDownload = { download(it) },
                onPickDebugPack = { pickDebugPack() },
                onPickLocalPack = { pickLocalPack() },
            )
        }
    }
}

@Composable
private fun RefreshAction(
    loading: Boolean,
    backdrop: GlassBackdrop,
    backdropAlpha: Float,
    shadowAlpha: Float,
    onClick: () -> Unit,
) {
    CampusRefreshAction(
        loading = loading,
        backdrop = backdrop,
        backdropAlpha = backdropAlpha,
        shadowAlpha = shadowAlpha,
        contentDescription = CommonStr.update(),
        onClick = onClick,
    )
}

@Composable
private fun PackList(
    behavior: SharedScrollBehavior,
    horizontalPadding: Dp,
    refreshing: Boolean,
    error: String?,
    packs: List<CampusPackSummary>,
    searching: Boolean,
    installedIds: Set<String>,
    downloadingId: String?,
    onOpen: (String) -> Unit,
    onDownload: (CampusPackSummary) -> Unit,
    onPickDebugPack: () -> Unit,
    onPickLocalPack: () -> Unit,
) {
    val colors = NexioTheme.colorScheme
    val lang = DisplayLang.tag
    val tablet = isTabletWidth()
    val haptic = LocalHapticFeedback.current
    val state = rememberLazyListState()
    Scaffold(topBar = {}) { padding ->
        if (refreshing && packs.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text(
                        CampusStr.packDownloading(),
                        style = NexioTheme.textStyles.body2,
                        color = colors.onSurfaceVariantActions,
                    )
                }
            }
        } else {
            LazyColumn(
                state = state,
                modifier = Modifier.fillMaxSize().scrollEdge(state, behavior)
                    .collapsibleTopInset(behavior).nestedScroll(behavior.nestedScrollConnection),
                contentPadding = PaddingValues(
                    start = horizontalPadding,
                    end = horizontalPadding,
                    top = padding.calculateTopPadding() + CollapsibleTopAppBarDefaults.CollapsedHeight +
                        pageTopExtra(tablet, hasSmallTitle = false) + HEADER_EXTRA,
                    bottom = padding.calculateBottomPadding() + 60.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (error != null) {
                    item(key = "error") {
                        Text(error, Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            style = NexioTheme.textStyles.footnote1, color = colors.error)
                    }
                }
                if (packs.isEmpty()) {
                    item(key = "empty") {
                        LazyPageEmptyState(
                            CampusIcons.exams,
                            if (searching) CampusStr.packSearchEmpty() else CampusStr.packEmpty(),
                            if (searching) CommonStr.searchHint() else CampusStr.packEmptyHint(),
                        )
                    }
                } else {
                    items(count = packs.size, key = { "pack:${packs[it].id}" }) { index ->
                        val summary = packs[index]
                        val installed = summary.id in installedIds
                        val downloading = downloadingId == summary.id
                        Card(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.VirtualKey)
                                if (installed) onOpen(summary.id) else onDownload(summary)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                            showIndication = true,
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = summary.name.resolve(lang),
                                    modifier = Modifier.weight(1f),
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.onSurface,
                                )
                                if (installed) {
                                    Text(CampusStr.packInstalled(), fontSize = 14.sp, color = colors.primary)
                                } else if (downloading) {
                                    Text(
                                        text = CampusStr.packDownloading(),
                                        fontSize = 14.sp,
                                        color = colors.primary,
                                    )
                                } else {
                                    Text(CampusStr.packDownload(), fontSize = 14.sp, color = colors.primary)
                                }
                            }
                            val description = summary.description.resolve(lang)
                            if (description.isNotBlank()) {
                                Text(
                                    text = description,
                                    fontSize = 13.sp,
                                    color = colors.onSurfaceVariantActions,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                            if (summary.capabilities.isNotEmpty()) {
                                Text(
                                    text = summary.capabilities.joinToString(" · ") { it.title.resolve(lang) },
                                    fontSize = 12.sp,
                                    color = colors.primary,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                            if (summary.maintainer.isNotBlank()) {
                                Text(
                                    text = CampusStr.packMaintainer(summary.maintainer),
                                    fontSize = 12.sp,
                                    color = colors.onSurfaceVariantActions,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                }
                item(key = "local_pack") {
                    Card(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.VirtualKey)
                            onPickLocalPack()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                        showIndication = true,
                    ) {
                        Text(
                            text = CampusStr.packImportLocal(),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface,
                        )
                        Text(
                            text = CampusStr.packImportLocalHint(),
                            fontSize = 12.sp,
                            color = colors.onSurfaceVariantActions,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                item(key = "debug_pack") {
                    Card(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.VirtualKey)
                            onPickDebugPack()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                        showIndication = true,
                    ) {
                        Text(
                            text = CampusStr.packDebug(),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface,
                        )
                        Text(
                            text = CampusStr.packDebugHint(),
                            fontSize = 12.sp,
                            color = colors.onSurfaceVariantActions,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CampusPackDetail(
    behavior: SharedScrollBehavior,
    pack: CampusPack,
    onUninstall: () -> Unit,
) {
    val colors = NexioTheme.colorScheme
    val dark = NexioTheme.isDark
    val lang = DisplayLang.tag
    val router = LocalAppRouter.current
    var capturedCookie by remember(pack.id) { mutableStateOf<Pair<String, String>?>(null) }
    val captureResult = CampusCookieCaptureSession.result
    LaunchedEffect(captureResult) {
        captureResult?.let {
            capturedCookie = it
            CampusCookieCaptureSession.clearResult()
        }
    }
    Box(modifier = Modifier.fillMaxSize()) {
    CampusList(behavior) {
        item(key = "info") {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                val description = pack.description.resolve(lang)
                if (description.isNotBlank()) {
                    Text(
                        text = description,
                        fontSize = 13.sp,
                        color = colors.onSurfaceVariantActions,
                    )
                }
                if (pack.capabilities.isNotEmpty()) {
                    Text(
                        text = pack.capabilities.joinToString(" · ") { it.title.resolve(lang) },
                        fontSize = 12.sp,
                        color = colors.primary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (pack.maintainer.isNotBlank() || pack.version.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (pack.maintainer.isNotBlank()) {
                            Text(
                                text = CampusStr.packMaintainer(pack.maintainer),
                                fontSize = 12.sp,
                                color = colors.primary,
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                        if (pack.version.isNotBlank()) {
                            Text(
                                text = CampusStr.packVersion(pack.version),
                                fontSize = 12.sp,
                                color = colors.onSurfaceVariantActions,
                            )
                        }
                    }
                }
                if (CampusPackRepository.shared.isLocalPack(pack.id)) {
                    Text(
                        text = CampusStr.packLocalActive(),
                        fontSize = 12.sp,
                        color = colors.primary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (CampusPackRepository.shared.isDebugPack(pack.id)) {
                    Text(
                        text = CampusStr.packDebugActive(),
                        fontSize = 12.sp,
                        color = colors.primary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
        item(key = "runner") {
            PackRunnerPanel(
                pack = pack,
                capturedCookie = capturedCookie,
                onRequestCookieCapture = { request ->
                    CampusCookieCaptureSession.request = request
                    router.navigate(AppRoute.CampusCookieCapture)
                },
            )
        }
        if (!CampusPackRepository.shared.localOnly) item(key = "uninstall") {
            FlatTextButton(
                text = CampusStr.packUninstall(),
                textColor = colors.error,
                colors = ButtonDefaults.textButtonColors(
                    color = if (dark) Color.White else Color.Black,
                    alpha = if (dark) 0.1f else 0.06f,
                    textColor = colors.error,
                ),
                modifier = Modifier.fillMaxWidth(),
                onClick = onUninstall,
            )
        }
    }
    }
}

@Composable
private fun PackRunnerPanel(
    pack: CampusPack,
    capturedCookie: Pair<String, String>? = null,
    onRequestCookieCapture: (CampusCookieCaptureRequest) -> Unit = {},
) {
    // 字段完全由功能包声明驱动，应用侧不裁剪任何学校/字段
    val colors = NexioTheme.colorScheme
    val lang = DisplayLang.tag
    val runtime = remember { CampusPackRuntime() }
    val scope = rememberCoroutineScope()
    var stored by remember(pack.id) { mutableStateOf(CampusPackStore.get(pack.id)) }
    val draft = remember(pack.id) {
        mutableStateMapOf<String, String>().apply {
            pack.fields.forEach { field ->
                put(field.key, stored[field.key] ?: field.defaultValue)
            }
        }
    }
    var testState by remember(pack.id) { mutableStateOf<PackTestState>(PackTestState.Idle) }

    fun save(): Map<String, String> {
        val resolved = CampusPackStore.resolve(pack, stored, draft.toMap())
        CampusPackStore.save(pack.id, resolved)
        stored = resolved
        draft.putAll(resolved)
        return resolved
    }

    fun runTest() {
        if (testState == PackTestState.Running) return
        val creds = try {
            save()
        } catch (e: Exception) {
            testState = PackTestState.Failed(e.message ?: e.toString())
            return
        }
        testState = PackTestState.Running
        scope.launch {
            testState = try {
                withContext(ioDispatcher) { runtime.testLogin(pack, creds) }
                PackTestState.Ok
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PackTestState.Failed(e.message ?: e.toString())
            }
        }
    }

    val busy = testState == PackTestState.Running
    LaunchedEffect(capturedCookie) {
        capturedCookie?.let { [key, value] ->
            draft[key] = value
            if (testState != PackTestState.Running) testState = PackTestState.Idle
            showToast(CampusStr.packCookieDone())
        }
    }
    val entryUrlField = pack.fields.firstOrNull { it.key.equals("baseUrl", ignoreCase = true) }
        ?: pack.fields.firstOrNull { it.kind == CampusFieldKind.URL }
    fun entryUrl(): String {
        val raw = draft["baseUrl"]?.takeIf { it.isNotBlank() }
            ?: entryUrlField?.let { field ->
                draft[field.key]?.takeIf { it.isNotBlank() } ?: field.defaultValue
            }.orEmpty()
        return normalizeEntryUrl(raw)
    }
    fun isCookieField(field: com.haooz.chedule.data.campus.CampusPackField): Boolean {
        val label = field.label.resolve(lang)
        return field.key.contains("cookie", ignoreCase = true) || label.contains("cookie", ignoreCase = true)
    }

    val defaultGroup = CampusStr.packAccount()
    val groups = pack.fields.groupBy { field ->
        field.group?.resolve(lang)?.trim()?.takeIf { it.isNotEmpty() } ?: defaultGroup
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        groups.entries.forEachIndexed { groupIndex, [title, fields] ->
            if (groupIndex > 0) Spacer(Modifier.height(12.dp))
            SmallTitle(text = title)
            Card(
                modifier = Modifier.fillMaxWidth(),
                insideMargin = PaddingValues(0.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    fields.forEach { field ->
                        val secret = field.kind == CampusFieldKind.SECRET
                        val cookieField = isCookieField(field)
                        SettingInputRow(
                            label = field.label.resolve(lang),
                            value = draft[field.key].orEmpty(),
                            onValueChange = {
                                draft[field.key] = it
                                if (testState != PackTestState.Running) testState = PackTestState.Idle
                            },
                            hint = "",
                            enabled = !busy,
                            masked = secret,
                            keyboardType = when (field.kind) {
                                CampusFieldKind.URL -> KeyboardType.Uri
                                CampusFieldKind.SECRET -> KeyboardType.Password
                                else -> KeyboardType.Text
                            },
                            action = if (cookieField) {
                                {
                                    FlatTextButton(
                                        text = CampusStr.packCookieFetch(),
                                        enabled = !busy,
                                        onClick = {
                                            val url = entryUrl()
                                            if (url.isBlank()) {
                                                showToast(CampusStr.packCookieNoUrl())
                                            } else {
                                                onRequestCookieCapture(
                                                    CampusCookieCaptureRequest(
                                                        fieldKey = field.key,
                                                        fieldLabel = field.label.resolve(lang).ifBlank { CampusStr.packCookieCaptureTitle() },
                                                        entryUrl = url,
                                                        cookieUrl = url,
                                                    )
                                                )
                                            }
                                        },
                                        colors = ButtonDefaults.textButtonColors(
                                            color = colors.primary,
                                            alpha = 0.14f,
                                            textColor = colors.primary,
                                            disabledColor = colors.onSurface.copy(alpha = 0.06f),
                                            disabledTextColor = colors.onSurface.copy(alpha = 0.38f),
                                        ),
                                        cornerRadius = 100.dp,
                                        minWidth = 0.dp,
                                        minHeight = 30.dp,
                                        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                        textStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 14.dp, horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val status = testState
                Text(
                    text = when (status) {
                        PackTestState.Idle -> CampusStr.packTestIdle()
                        PackTestState.Running -> CampusStr.packTesting()
                        PackTestState.Ok -> CampusStr.packTestOk()
                        is PackTestState.Failed -> CampusStr.packTestFailed(status.message)
                    },
                    fontSize = 17.sp,
                    color = when (status) {
                        PackTestState.Ok -> colors.primary
                        is PackTestState.Failed -> colors.error
                        else -> colors.onSurfaceVariantSummary
                    },
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                )
                // 只保存账号密码：之后查电费等能力时由运行时自动登录（也可直接点「测试」= 保存并登录验证）
                FlatTextButton(
                    text = CampusStr.packSave(),
                    enabled = !busy,
                    onClick = {
                        try {
                            save()
                            if (testState != PackTestState.Running) testState = PackTestState.Idle
                            showToast(CampusStr.packSaved())
                        } catch (e: Exception) {
                            testState = PackTestState.Failed(e.message ?: e.toString())
                        }
                    },
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    cornerRadius = 100.dp,
                    minWidth = 60.dp,
                    minHeight = 36.dp,
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                )
                Spacer(Modifier.width(4.dp))
                FlatTextButton(
                    text = CampusStr.packTest(),
                    enabled = !busy,
                    onClick = { runTest() },
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    cornerRadius = 100.dp,
                    minWidth = 72.dp,
                    minHeight = 36.dp,
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                )
            }
        }

    }
}

/** 通用记录查看页：任何 records 能力（成绩、考试、学分或包自定义能力）都走同一套渲染。 */
@Composable
internal fun PackRecordsView(
    behavior: SharedScrollBehavior,
    pack: CampusPack,
    spec: CampusRecordsSpec,
    credentials: Map<String, String>,
    liquidGlassBackdrop: GlassBackdrop? = null,
) {
    val colors = NexioTheme.colorScheme
    val styles = NexioTheme.textStyles
    val lang = DisplayLang.tag
    val runtime = remember { CampusPackRuntime() }
    val inputs = spec.inputs
    // 上次保存的下拉选择（楼区/楼栋/楼层/房间-电表）
    val initialSelections = remember(pack.id, spec.id) { CampusInputStore.get(pack.id, spec.id) }
    // 上次查询结果的本地缓存：选择齐全且与缓存记录的选择一致才使用；打开页面先显示它，不等网络
    val cachedAtStart = remember(pack.id, spec.id) {
        val ready = inputs.all { !initialSelections[it.key].isNullOrBlank() }
        if (ready) {
            CampusRecordsCache.get(pack.id, pack.version, spec.id, if (inputs.isEmpty()) emptyMap() else initialSelections)
        } else null
    }
    var records by remember(pack.id, spec.id) { mutableStateOf<List<CampusRecord>>(cachedAtStart?.records.orEmpty()) }
    var loading by remember(pack.id, spec.id) { mutableStateOf(cachedAtStart?.records.isNullOrEmpty()) }
    var refreshing by remember(pack.id, spec.id) { mutableStateOf(false) }
    var outcome by remember(pack.id, spec.id) { mutableStateOf(RecordRefreshOutcome.None) }
    // 当前 records 对应的选择；选择变了（换房间）就不能再把旧结果显示成新选择的数据
    var resultInputs by remember(pack.id, spec.id) { mutableStateOf<Map<String, String>?>(cachedAtStart?.inputs) }
    var error by remember(pack.id, spec.id) { mutableStateOf<String?>(null) }
    var reload by remember(pack.id, spec.id) { mutableIntStateOf(0) }

    // 第一次选完就记住（楼区/楼栋/楼层/房间-电表），以后打开直接用保存的选择自动加载并查询
    var selections by remember(pack.id, spec.id) { mutableStateOf(initialSelections) }
    var options by remember(pack.id, spec.id) { mutableStateOf<Map<String, List<CampusRecordOption>>>(emptyMap()) }
    var optionsLoadingKey by remember(pack.id, spec.id) { mutableStateOf<String?>(null) }
    var optionsError by remember(pack.id, spec.id) { mutableStateOf<String?>(null) }
    val allSelected = inputs.all { !selections[it.key].isNullOrBlank() }

    LaunchedEffect(pack.id, spec.id, selections, reload) {
        if (inputs.isEmpty()) return@LaunchedEffect
        optionsError = null
        try {
            val loaded = LinkedHashMap<String, List<CampusRecordOption>>()
            var invalidKey: String? = null
            for ((index, input) in inputs.withIndex()) {
                // 前面的输入项都选了，本级才能加载/可选
                val ready = inputs.take(index).all { !selections[it.key].isNullOrBlank() }
                if (!ready) { loaded[input.key] = emptyList(); continue }
                optionsLoadingKey = input.key
                val opts = withContext(ioDispatcher) {
                    runtime.loadRecordOptions(pack, spec, input, credentials, selections)
                }
                loaded[input.key] = opts
                val chosen = selections[input.key]
                if (!chosen.isNullOrBlank() && opts.isNotEmpty() && opts.none { it.value == chosen }) {
                    // 以前保存的选择已失效（换过宿舍/平台调整了房间等）
                    invalidKey = input.key
                    break
                }
            }
            if (invalidKey != null) {
                // 清掉失效项及其后的选择，保留仍然有效的上级，交给用户只重选变化的部分
                val invalidIndex = inputs.indexOfFirst { it.key == invalidKey }
                options = loaded
                CampusInputStore.clear(pack.id, spec.id)
                selections = inputs.take(invalidIndex).mapNotNull { prev -> selections[prev.key]?.let { prev.key to it } }.toMap()
                return@LaunchedEffect
            }
            options = loaded
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            optionsError = CampusStr.refreshFailed(e.message ?: e.toString())
        } finally {
            optionsLoadingKey = null
        }
    }

    LaunchedEffect(pack.id, spec.id, reload, selections) {
        val effectiveInputs = if (inputs.isEmpty()) emptyMap() else selections
        if (inputs.isNotEmpty() && !allSelected) {
            // 还没选完：不请求电费，等用户把楼栋/楼层/房间选完
            loading = false
            refreshing = false
            error = null
            records = emptyList()
            outcome = RecordRefreshOutcome.None
            resultInputs = null
            return@LaunchedEffect
        }
        // 换了房间等导致选择变化：旧结果不属于新选择，立即清掉，避免短暂显示错房间的数据
        if (resultInputs != null && resultInputs != effectiveInputs) {
            records = emptyList()
            outcome = RecordRefreshOutcome.None
            resultInputs = null
        }
        // 先展示缓存/上次结果；同时在后台拉最新值
        val previous = records
        val hadPrevious = previous.isNotEmpty()
        if (records.isEmpty()) loading = true
        refreshing = true
        error = null
        try {
            val fresh = withContext(ioDispatcher) { runtime.loadRecords(pack, spec, credentials, selections) }
            val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
            records = fresh
            resultInputs = effectiveInputs
            outcome = when {
                !hadPrevious -> RecordRefreshOutcome.None
                fresh != previous -> RecordRefreshOutcome.Updated
                else -> RecordRefreshOutcome.UpToDate
            }
            // 每次成功都刷新本地缓存（值没变也更新检查时间）
            CampusRecordsCache.save(pack.id, pack.version, spec.id, effectiveInputs, fresh, now)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = e.message ?: e.toString()
            error = if (records.isNotEmpty()) {
                // 有缓存/上次结果：旧数据继续显示，只提示本次更新失败
                CampusStr.recordsStaleError() + reason
            } else {
                CampusStr.refreshFailed(reason)
            }
        } finally {
            loading = false
            refreshing = false
        }
    }

    // 级联选择全部完成时落盘：下次打开直接复用并自动查询（第一次选完才保存，选到一半退出不会覆盖旧的有效选择）
    LaunchedEffect(pack.id, spec.id, allSelected, selections) {
        if (inputs.isNotEmpty() && allSelected) {
            CampusInputStore.save(pack.id, spec.id, selections)
        }
    }

    CampusList(behavior) {
        if (inputs.isNotEmpty()) {
            item(key = "records-inputs") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    inputs.forEachIndexed { index, input ->
                        val chosen = selections[input.key].orEmpty()
                        val list = options[input.key].orEmpty()
                        val entry = DropdownEntry(
                            items = list.map { opt ->
                                DropdownItem(
                                    text = opt.label,
                                    selected = chosen == opt.value,
                                    onClick = {
                                        // 改上级选择：丢弃本级及之后的选择，下级选项与结果自动重载
                                        val keep = inputs.take(index)
                                            .mapNotNull { prev -> selections[prev.key]?.let { prev.key to it } }
                                            .toMap()
                                        selections = keep + (input.key to opt.value)
                                    },
                                )
                            }
                        )
                        val enabled = inputs.take(index).all { !selections[it.key].isNullOrBlank() } &&
                                (optionsLoadingKey == null || optionsLoadingKey == input.key)
                        OptionDropdownMenu(
                            title = input.title.resolve(lang),
                            summary = if (chosen.isEmpty()) CampusStr.packChoose() else (list.firstOrNull { it.value == chosen }?.label ?: chosen),
                            entry = entry,
                            enabled = enabled,
                            collapseOnSelection = true,
                            liquidGlassBackdrop = liquidGlassBackdrop,
                        )
                    }
                    when {
                        optionsError != null -> Text(optionsError!!, style = styles.footnote1, color = colors.error)
                        optionsLoadingKey != null -> Text(CampusStr.packWorking(), style = styles.footnote1, color = colors.onSurfaceVariantSummary)
                    }
                }
            }
        }
        item(key = "records-header") {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp), showIndication = false) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val showingResult = records.isNotEmpty()
                    val statusText = when {
                        inputs.isNotEmpty() && !allSelected -> CampusStr.packChoose()
                        loading && !showingResult -> CampusStr.packWorking()
                        refreshing && showingResult -> CampusStr.recordsUpdating()
                        outcome == RecordRefreshOutcome.Updated -> CampusStr.recordsUpdated()
                        outcome == RecordRefreshOutcome.UpToDate -> CampusStr.recordsUpToDate()
                        else -> CampusStr.packResultCount(records.size)
                    }
                    val statusColor = if (!refreshing && outcome == RecordRefreshOutcome.Updated) colors.primary else colors.onSurfaceVariantSummary
                    Text(
                        text = statusText,
                        style = styles.body2,
                        color = statusColor,
                        modifier = Modifier.weight(1f),
                    )
                    FlatTextButton(
                        text = CampusStr.recordsRefresh(),
                        enabled = !loading && !refreshing && optionsLoadingKey == null,
                        onClick = {
                            // 刷新时保留当前/缓存数据在屏幕上，后台拉最新值；回来后有变化显示「已更新」
                            outcome = RecordRefreshOutcome.None
                            reload++
                        },
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        cornerRadius = 100.dp,
                        minWidth = 72.dp,
                        minHeight = 36.dp,
                        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                    )
                }
            }
        }
        error?.let { message ->
            item(key = "records-error") {
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp), showIndication = false) {
                    Text(message, style = styles.body2, color = colors.error)
                }
            }
        }
        if (!loading && error == null && records.isEmpty()) {
            item(key = "records-empty") {
                LazyPageEmptyState(CampusIcons.life, CampusStr.packNoData(), spec.title.resolve(lang))
            }
        }
        itemsIndexed(records, key = { index, _ -> "record:$index" }) { _, record ->
            // 所有字段放在同一张卡片：剩余电量是大标题，总示数 / 最后抄表时间是下面的小字
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp), showIndication = false) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = record.title,
                        style = styles.title4,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                    )
                    record.details.forEach { line ->
                        Text(
                            text = line,
                            style = styles.body2,
                            color = colors.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
    }
}

/** 本次后台刷新相对屏幕上原有结果（缓存/上次查询）的变化。 */
private enum class RecordRefreshOutcome { None, Updated, UpToDate }

private sealed interface PackTestState {
    data object Idle : PackTestState
    data object Running : PackTestState
    data object Ok : PackTestState
    data class Failed(val message: String) : PackTestState
}

private val HEADER_EXTRA = 104.dp
