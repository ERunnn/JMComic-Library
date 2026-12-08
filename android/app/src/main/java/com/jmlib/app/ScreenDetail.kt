package com.jmlib.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
fun DetailScreen(
    albumId: String,
    onBack: () -> Unit,
    onRead: (albumId: String, chapterId: String, chapterName: String) -> Unit,
) {
    var album by remember(albumId) { mutableStateOf<AlbumDetail?>(null) }
    var error by remember(albumId) { mutableStateOf<String?>(null) }
    var coverUrl by remember(albumId) { mutableStateOf<String?>(null) }
    var following by remember(albumId) { mutableStateOf(Store.isFollowing(albumId)) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(albumId) {
        try {
            val result = io {
                JmApi.refreshImgHost()
                val d = JmApi.albumDetail(albumId)
                val first = d.chapters.firstOrNull()
                val cu = if (first != null) {
                    try {
                        JmApi.chapter(first.id).images.firstOrNull()
                            ?.let { f -> JmApi.imageUrl(first.id, f) }
                    } catch (_: Exception) {
                        null
                    }
                } else null
                d to cu
            }
            album = result.first
            coverUrl = result.second
            following = Store.isFollowing(result.first.id)
        } catch (e: Exception) {
            error = "${e.javaClass.simpleName}: ${e.message}"
        }
    }

    val d = album
    if (error != null) {
        EmptyState("加载失败", error ?: "", "返回", onBack)
        return
    }
    if (d == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Accent)
        }
        return
    }

    val progress = Store.progress(d.id)

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(
                Modifier
                    .background(Surface1)
                    .statusBarsPadding()
                    .padding(16.dp),
            ) {
                Row {
                    Box(
                        Modifier
                            .size(width = 104.dp, height = 144.dp)
                            .clip(RoundedCornerShape(RCard)),
                    ) {
                        val cu = coverUrl
                        if (cu != null) {
                            RemoteImage(
                                key = "c:${d.id}",
                                url = cu,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            CoverPlaceholder(d.title, Modifier.fillMaxSize())
                        }
                    }
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text(
                            d.title,
                            color = TextMain,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            d.author.ifEmpty { "未知作者" },
                            color = TextDim,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Tag("${d.chapterCount} 话")
                            Tag("${d.pageCount} 页")
                        }
                    }
                }

                if (d.tags.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        d.tags.take(4).forEach { Tag(it) }
                    }
                }

                Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            onRead(d.id, d.chapters.first().id, d.chapters.first().name)
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (progress != null) "继续阅读" else "开始阅读", fontSize = 14.sp)
                    }

                    OutlinedButton(
                        onClick = {
                            if (busy) return@OutlinedButton
                            busy = true
                            scope.launch {
                                try {
                                    if (following) {
                                        Store.removeFollow(d.id)
                                        following = false
                                    } else {
                                        val first = d.chapters.first()
                                        val coverFile = try {
                                            io { JmApi.chapter(first.id).images.firstOrNull().orEmpty() }
                                        } catch (_: Exception) {
                                            ""
                                        }
                                        Store.addFollow(
                                            FollowItem(
                                                albumId = d.id,
                                                title = d.title,
                                                author = d.author,
                                                coverPhotoId = first.id,
                                                coverFile = coverFile,
                                                chapters = d.chapterCount,
                                            )
                                        )
                                        following = true
                                    }
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            if (following) "已追更" else "追更",
                            fontSize = 14.sp,
                            color = if (following) Accent else TextMain,
                        )
                    }
                }
            }
        }

        item {
            Text(
                "章节 · ${d.chapterCount}",
                color = TextDim,
                fontSize = 12.sp,
                modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 6.dp),
            )
        }

        itemsIndexed(d.chapters) { idx, ch ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onRead(d.id, ch.id, ch.name) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    ch.name.ifEmpty { "第 ${idx + 1} 话" },
                    color = TextMain,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text("›", color = TextDim, fontSize = 16.sp)
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Surface2))
        }

        item { Box(Modifier.height(30.dp)) }
    }
}
