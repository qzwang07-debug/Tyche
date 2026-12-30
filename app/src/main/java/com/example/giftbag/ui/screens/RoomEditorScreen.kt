package com.example.giftbag.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.giftbag.data.LeadTimePolicy
import com.example.giftbag.data.Room
import com.example.giftbag.data.ShareLinkParser
import com.example.giftbag.ui.components.AppCard
import com.example.giftbag.ui.components.AppCompactButton
import com.example.giftbag.ui.components.AppGroupedCard
import com.example.giftbag.ui.components.AppInsetDivider
import com.example.giftbag.ui.components.AppListRow
import com.example.giftbag.ui.components.AppPrimaryButton
import com.example.giftbag.ui.components.AppSecondaryButton
import com.example.giftbag.ui.components.AppSlider
import com.example.giftbag.ui.components.AppSmallTitle
import com.example.giftbag.ui.components.AppSwitch
import com.example.giftbag.ui.components.AppTextField
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

@Composable
fun RoomEditorScreen(
    existingRoom: Room?,
    defaultLeadSeconds: Int,
    contentPadding: PaddingValues,
    onSave: (
        id: Long?,
        name: String,
        url: String,
        enabled: Boolean,
        priority: Int,
        leadOverride: Int?,
        loopPatrolEnabled: Boolean,
    ) -> Unit,
    onClearSavedRoi: (Long) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    var rawUrlInput by remember(existingRoom?.id) { mutableStateOf(existingRoom?.url ?: "") }
    var name by remember(existingRoom?.id) { mutableStateOf(existingRoom?.name ?: "") }
    var enabled by remember(existingRoom?.id) { mutableStateOf(existingRoom?.enabled ?: true) }
    var loopPatrolEnabled by remember(existingRoom?.id) { mutableStateOf(existingRoom?.loopPatrolEnabled ?: false) }
    var priority by remember(existingRoom?.id) { mutableIntStateOf(existingRoom?.priority ?: 5) }
    var useCustomLead by remember(existingRoom?.id) { mutableStateOf(existingRoom?.leadSecondsOverride != null) }
    var leadOverride by remember(existingRoom?.id) {
        mutableIntStateOf(LeadTimePolicy.normalize(existingRoom?.leadSecondsOverride ?: defaultLeadSeconds))
    }
    var roiCleared by remember(existingRoom?.id) { mutableStateOf(false) }

    val extractedUrl = remember(rawUrlInput) { ShareLinkParser.extractUrl(rawUrlInput) }
    val urlValid = extractedUrl != null && ShareLinkParser.isValidUrl(extractedUrl)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AppSmallTitle(text = "链接与名称")
        AppCard(
            modifier = Modifier.fillMaxWidth(),
            insideMargin = PaddingValues(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("分享链接", fontWeight = FontWeight.Medium, fontSize = 14.5.sp, modifier = Modifier.weight(1f))
                AppCompactButton(
                    text = "粘贴",
                    primary = false,
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clipText = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        if (clipText.isNotBlank()) {
                            rawUrlInput = clipText
                            val suggestedName = ShareLinkParser.extractSuggestedName(clipText)
                            if (name.isBlank() && suggestedName != null) name = suggestedName
                        }
                    },
                )
            }
            Spacer(Modifier.height(8.dp))
            AppTextField(
                value = rawUrlInput,
                onValueChange = {
                    rawUrlInput = it
                    val suggested = ShareLinkParser.extractSuggestedName(it)
                    if (name.isBlank() && suggested != null) name = suggested
                },
                label = "抖音直播间链接或分享文案",
                singleLine = false,
                minLines = 2,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            AppTextField(
                value = name,
                onValueChange = { name = it },
                label = "直播间名称",
                modifier = Modifier.fillMaxWidth(),
            )
        }

        AppSmallTitle(text = "调度设置")
        AppGroupedCard(modifier = Modifier.fillMaxWidth()) {
            AppListRow(
                title = "启用",
                trailing = { AppSwitch(checked = enabled, onCheckedChange = { enabled = it }) },
            )
            AppInsetDivider()
            AppListRow(
                title = "加入循环巡检",
                trailing = {
                    AppSwitch(
                        checked = loopPatrolEnabled,
                        onCheckedChange = { loopPatrolEnabled = it },
                    )
                },
            )
            AppInsetDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("优先级", fontSize = 15.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Text(
                        text = "P$priority",
                        fontSize = 14.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(8.dp))
                AppSlider(
                    value = priority.toFloat(),
                    onValueChange = { priority = it.roundToInt().coerceIn(1, 9) },
                    valueRange = 1f..9f,
                    steps = 7,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            AppInsetDivider()
            AppListRow(
                title = "自定义提前秒数",
                trailing = { AppSwitch(checked = useCustomLead, onCheckedChange = { useCustomLead = it }) },
            )
            if (useCustomLead) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("提前提醒", fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(1f))
                        Text(
                            text = "${leadOverride} 秒",
                            fontSize = 14.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.primary,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    AppSlider(
                        value = leadOverride.toFloat(),
                        onValueChange = { leadOverride = LeadTimePolicy.normalize(it.roundToInt()) },
                        valueRange = LeadTimePolicy.MIN_SECONDS.toFloat()..LeadTimePolicy.MAX_SECONDS.toFloat(),
                        steps = 10,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (existingRoom?.savedRoi != null && !roiCleared) {
                AppInsetDivider()
                AppListRow(
                    title = "已保存识别区域",
                    valueText = "清除",
                    showChevron = false,
                    onClick = {
                        onClearSavedRoi(existingRoom.id)
                        roiCleared = true
                    },
                )
            }
        }

        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            AppSecondaryButton(text = "取消", onClick = onCancel, modifier = Modifier.weight(1f))
            AppPrimaryButton(
                text = "保存",
                enabled = urlValid,
                onClick = {
                    val urlToSave = extractedUrl ?: return@AppPrimaryButton
                    onSave(
                        existingRoom?.id,
                        name,
                        urlToSave,
                        enabled,
                        priority,
                        if (useCustomLead) leadOverride else null,
                        loopPatrolEnabled,
                    )
                },
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(10.dp))
    }
}
