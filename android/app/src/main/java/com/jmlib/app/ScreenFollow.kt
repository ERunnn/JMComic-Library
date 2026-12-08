package com.jmlib.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
fun FollowScreen(
    onOpenAlbum: (String) -> Unit,
    onGoDiscover: () -> Unit,
) {
    val follows by Store.follows.collectAsState()
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var pendingRemove by remember { mutableStateOf<FollowItem?>(null) }

    Column(Modifier.fillMaxSize()) {
        // 顶部
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Surface1)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("追更", color = TextMain, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (follows.isEmpty()) "还没有追更的漫画"
                    else "${follows.size} 本 · 上次检查 ${relTime(Store.lastCheck)}",
                    color = TextDim,
                    fontSize = 12.sp,
                )
            }
            Button(
                onClick = {
                    if (checking) return@Button
                    checking = true
                    status = null
                    scope.launch {
                        val r = try {
                            FollowCheck.run(App.instance, notify = true)
                        } catch (e: Exception) {
                            null
                        }
                        checking = false
                        status = when {
                            r == null -> "检查失败，网络或接口异常"
                            r.error != null && r.checked == 0 -> "检查失败：${r.error}"
                            r.hasUpdate -> "发现 ${r.updated.size} 本更新，共 ${r.newTotal} 话"
                            else -> "检查完成，暂时没有更新"
                        }
                    }
                },
                enabled = follows.isNotEmpty() && !checking,
            ) {
                Text(if (checking) "检查中…" else "检查更新", fontSize = 13.sp)
            }
        }

        if (checking) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = Accent,
                trackColor = Surface2,
            )
        }

        status?.let {
            Text(
                it,
                color = if (it.startsWith("发现")) Accent else TextDim,
                fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().background(Surface2).padding(10.dp),
            )
        }

        if (follows.isEmpty()) {
            EmptyState(
                title = "还没有追更",
                desc = "去「发现」或「搜索」找到想追的漫画，\n进详情页点一下「追更」，\n有新章节时会通知你。",
                action = "去发现",
                onAction = onGoDiscover,
            )
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(follows, key = { it.albumId }) { item ->
                    FollowRow(
                        item = item,
                        onClick = { onOpenAlbum(item.albumId) },
                        onLongClick = { pendingRemove = item },
                    )
                }
                item { Box(Modifier.height(24.dp)) }
            }
        }
    }

    pendingRemove?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingRemove = null },
            title = { Text("取消追更") },
            text = { Text("不再检查《${item.title.take(24)}》的更新？") },
            confirmButton = {
                TextButton(onClick = {
                    Store.removeFollow(item.albumId)
                    pendingRemove = null
                }) { Text("取消追更", color = RedDot) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemove = null }) { Text("保留") }
            },
            containerColor = Surface1,
            titleContentColor = TextMain,
            textContentColor = TextDim,
        )
    }
}

@Composable
private fun FollowRow(
    item: FollowItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(width = 58.dp, height = 80.dp)
                .clip(RoundedCornerShape(RCard)),
        ) {
            if (item.coverPhotoId.isNotEmpty() && item.coverFile.isNotEmpty()) {
                RemoteImage(
                    key = "c:${item.albumId}",
                    url = JmApi.imageUrl(item.coverPhotoId, item.coverFile),
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                CoverPlaceholder(item.title, Modifier.fillMaxSize())
            }
        }

        Column(
            Modifier
                .weight(1f)
                .padding(start = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.title,
                    color = TextMain,
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (item.newChapters > 0) {
                    Box(Modifier.padding(start = 6.dp)) { NewBadge(item.newChapters) }
                }
            }
            Text(
                item.author.ifEmpty { "未知作者" },
                color = TextDim,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                "共 ${item.chapters} 话 · ${relTime(item.lastCheck)}",
                color = TextDim.copy(alpha = 0.8f),
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

fun relTime(ts: Long): String {
    if (ts <= 0L) return "从未检查"
    val diff = System.currentTimeMillis() - ts
    return when {
        diff < 60_000 -> "刚刚"
        diff < 3600_000 -> "${diff / 60_000} 分钟前"
        diff < 86_400_000 -> "${diff / 3_600_000} 小时前"
        else -> "${diff / 86_400_000} 天前"
    }
}
