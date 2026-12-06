package com.zhixu.app.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhixu.app.data.homework.AttachmentFileType
import com.zhixu.app.data.homework.ChaoxingDetailParser
import com.zhixu.app.data.homework.CollectionAttachmentItem
import com.zhixu.app.data.homework.CollectionPreviewPage
import com.zhixu.app.data.homework.HomeworkCollection
import com.zhixu.app.feature.homework.ChaoxingImageLoader
import com.zhixu.app.feature.homework.LocalFileImageThumbnail
import com.zhixu.app.feature.homework.attachmentIconFor
import com.zhixu.app.ui.components.MiuixHalfSheet
import com.zhixu.app.ui.miuix.MiuixTagBadge
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * MIUIX Half-Sheet showing a single Homework Collection:
 * - Displays homework title, subject, course, creation time, and all distinct attachments.
 * - Tapping an attachment or a page thumbnail opens the continuous PDF-like document reader.
 * - Supports deleting a single page, a single attachment, or the entire Collection, explicitly
 *   distinguishing in-app records from actual local disk files.
 */
@Composable
fun HomeworkCollectionDetailSheet(
    collection: HomeworkCollection?,
    imageLoader: ChaoxingImageLoader,
    onOpenAttachmentReader: (CollectionAttachmentItem, Int) -> Unit,
    onNavigateToHomeworkTask: (String) -> Unit,
    onDeletePage: (CollectionPreviewPage, Boolean) -> Unit,
    onDeleteAttachment: (CollectionAttachmentItem, Boolean) -> Unit,
    onDeleteCollection: (HomeworkCollection, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var retained by remember { mutableStateOf(collection) }
    if (collection != null) retained = collection
    val display = collection ?: retained

    var deletingAttachment by remember { mutableStateOf<CollectionAttachmentItem?>(null) }
    var deletingPage by remember { mutableStateOf<CollectionPreviewPage?>(null) }
    var deletingWholeCollection by remember { mutableStateOf(false) }

    MiuixHalfSheet(
        show = collection != null,
        title = display?.homeworkTitle ?: "作业附件合集",
        onDismissRequest = onDismiss
    ) { _ ->
        if (display != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Collection metadata summary card
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MiuixTagBadge(
                                text = display.resolvedSubject?.label ?: "未关联科目",
                                accent = MiuixTheme.colorScheme.primary
                            )
                            if (display.courseName.isNotBlank()) {
                                MiuixTagBadge(
                                    text = display.courseName,
                                    accent = Color(0xFF149E92)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        val createdFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                            .format(Date(display.createdAt))
                        Text(
                            text = "共 ${display.attachmentCount} 个独立附件 · ${display.totalPageCount} 页预览图 · ${ChaoxingDetailParser.formatFileSize(display.totalSizeBytes)}",
                            fontSize = 12.5.sp,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "创建时间：$createdFmt",
                            fontSize = 11.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                        if (display.taskKey.isNotBlank()) {
                            Spacer(modifier = Modifier.height(2.dp))
                            TextButton(
                                text = "返回对应作业详情",
                                onClick = {
                                    val tk = display.taskKey
                                    onDismiss()
                                    onNavigateToHomeworkTask(tk)
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                SmallTitle(text = "包含的附件（${display.attachments.size}）")

                if (display.attachments.isEmpty()) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "该合集暂无附件预览图",
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                } else {
                    display.attachments.forEachIndexed { idx, att ->
                        val accent = collectionFileTypeAccent(att.originalFileType)
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(13.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(accent.copy(alpha = 0.14f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        val cover = att.coverPage?.localPath.orEmpty()
                                        if (cover.isNotBlank()) {
                                            LocalFileImageThumbnail(
                                                localPath = cover,
                                                contentUri = "",
                                                loader = imageLoader,
                                                size = 44.dp
                                            )
                                        } else {
                                            Icon(
                                                imageVector = attachmentIconFor(att.originalFileType),
                                                contentDescription = null,
                                                tint = accent,
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }
                                    }

                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "附件 ${idx + 1} · ${att.originalFileName}",
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MiuixTheme.colorScheme.onSurface,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val oidHint = att.objectId?.take(8)?.let { "ID:$it" }
                                        Text(
                                            text = listOfNotNull(
                                                att.originalFileType.badge,
                                                "${att.pageCount} 页连续预览",
                                                oidHint
                                            ).joinToString(" · "),
                                            fontSize = 11.5.sp,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                        )
                                    }

                                    IconButton(
                                        onClick = { deletingAttachment = att },
                                        minWidth = 34.dp,
                                        minHeight = 34.dp
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = "删除此附件",
                                            tint = MiuixTheme.colorScheme.error
                                        )
                                    }
                                }

                                // Ordered horizontal page thumbnail strip (tap any page to open reader directly at that page; long-press/button to manage)
                                if (att.pages.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        att.pages.forEachIndexed { pageIdx, page ->
                                            Column(
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .border(
                                                        0.75.dp,
                                                        MiuixTheme.colorScheme.dividerLine,
                                                        RoundedCornerShape(8.dp)
                                                    )
                                                    .clickable { onOpenAttachmentReader(att, pageIdx) }
                                                    .padding(4.dp)
                                            ) {
                                                LocalFileImageThumbnail(
                                                    localPath = page.localPath,
                                                    contentUri = "",
                                                    loader = imageLoader,
                                                    size = 56.dp
                                                )
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    Text(
                                                        text = "P${page.pageIndex}",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                                    )
                                                    Text(
                                                        text = "删",
                                                        fontSize = 10.sp,
                                                        color = MiuixTheme.colorScheme.error,
                                                        modifier = Modifier.clickable { deletingPage = page }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MiuixTheme.colorScheme.primary)
                                            .clickable(enabled = att.pages.isNotEmpty()) {
                                                onOpenAttachmentReader(att, 0)
                                            }
                                            .padding(vertical = 9.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.MenuBook,
                                            contentDescription = null,
                                            tint = MiuixTheme.colorScheme.onPrimary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "连续文档式阅读（${att.pageCount} 页）",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MiuixTheme.colorScheme.onPrimary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MiuixTheme.colorScheme.error.copy(alpha = 0.12f))
                        .clickable { deletingWholeCollection = true }
                        .padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "删除整个作业合集",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.error
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }

    // Delete single preview page confirmation
    val targetPage = deletingPage
    OverlayDialog(
        title = "删除单张预览图（第 ${targetPage?.pageIndex ?: 1} 页）",
        summary = "明确选择仅移除应用内记录，或同时删除本地磁盘上的预览图文件。",
        show = targetPage != null,
        onDismissRequest = { deletingPage = null }
    ) {
        if (targetPage != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    text = "仅移除应用内记录（保留本地文件）",
                    onClick = {
                        val p = targetPage
                        deletingPage = null
                        onDeletePage(p, false)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(
                    text = "同时删除记录与本地图片文件",
                    colors = ButtonDefaults.textButtonColors(
                        color = MiuixTheme.colorScheme.errorContainer,
                        textColor = MiuixTheme.colorScheme.error
                    ),
                    onClick = {
                        val p = targetPage
                        deletingPage = null
                        onDeletePage(p, true)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    // Delete single attachment confirmation
    val targetAtt = deletingAttachment
    OverlayDialog(
        title = "删除附件",
        summary = targetAtt?.let { "${it.originalFileName}（共 ${it.pageCount} 页预览图）" }.orEmpty(),
        show = targetAtt != null,
        onDismissRequest = { deletingAttachment = null }
    ) {
        if (targetAtt != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    text = "仅移除应用内记录（保留本地图片）",
                    onClick = {
                        val a = targetAtt
                        deletingAttachment = null
                        onDeleteAttachment(a, false)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(
                    text = "删除记录及全部 ${targetAtt.pageCount} 张本地预览图",
                    colors = ButtonDefaults.textButtonColors(
                        color = MiuixTheme.colorScheme.errorContainer,
                        textColor = MiuixTheme.colorScheme.error
                    ),
                    onClick = {
                        val a = targetAtt
                        deletingAttachment = null
                        onDeleteAttachment(a, true)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    // Delete entire Collection confirmation
    OverlayDialog(
        title = "删除整个作业合集",
        summary = display?.let {
            "「${it.homeworkTitle}」包含 ${it.attachmentCount} 个附件、共 ${it.totalPageCount} 页预览图。"
        }.orEmpty(),
        show = deletingWholeCollection && display != null,
        onDismissRequest = { deletingWholeCollection = false }
    ) {
        if (display != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    text = "仅移除应用内合集记录（保留本地图片文件）",
                    onClick = {
                        deletingWholeCollection = false
                        onDismiss()
                        onDeleteCollection(display, false)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(
                    text = "同时删除合集记录与全部本地图片文件",
                    colors = ButtonDefaults.textButtonColors(
                        color = MiuixTheme.colorScheme.errorContainer,
                        textColor = MiuixTheme.colorScheme.error
                    ),
                    onClick = {
                        deletingWholeCollection = false
                        onDismiss()
                        onDeleteCollection(display, true)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

private fun collectionFileTypeAccent(type: AttachmentFileType): Color = when (type) {
    AttachmentFileType.PDF -> Color(0xFFE53E51)
    AttachmentFileType.WORD -> Color(0xFF3482FF)
    AttachmentFileType.EXCEL -> Color(0xFF24B35B)
    AttachmentFileType.PPT -> Color(0xFFF07C19)
    AttachmentFileType.IMAGE -> Color(0xFF6B5CE7)
    AttachmentFileType.ARCHIVE -> Color(0xFFB56E2E)
    AttachmentFileType.CODE -> Color(0xFF00A39B)
    else -> Color(0xFF64748B)
}
