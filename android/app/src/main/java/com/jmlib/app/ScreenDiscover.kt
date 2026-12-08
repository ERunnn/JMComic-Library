package com.jmlib.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private val RANKS = listOf("month" to "月榜", "week" to "周榜", "day" to "日榜")

@Composable
fun DiscoverScreen(onOpenAlbum: (String) -> Unit) {
    var rank by remember { mutableStateOf("month") }
    var items by remember { mutableStateOf<List<AlbumBrief>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun load(r: String) {
        loading = true
        error = null
        scope.launch {
            try {
                items = io {
                    JmApi.refreshImgHost()
                    JmApi.categoriesFilter(1, r)
                }
            } catch (e: Exception) {
                error = "${e.javaClass.simpleName}: ${e.message}"
                items = emptyList()
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(rank) { load(rank) }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Surface1)
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RANKS.forEach { (key, label) ->
                val active = key == rank
                Box(
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .clip(RoundedCornerShape(RPill))
                        .background(if (active) Accent else Surface2)
                        .clickable { rank = key }
                        .padding(horizontal = 16.dp, vertical = 7.dp),
                ) {
                    Text(
                        label,
                        color = if (active) Color.White else TextDim,
                        fontSize = 13.sp,
                    )
                }
            }
            Box(Modifier.weight(1f))
            TextButton(onClick = { load(rank) }) { Text("刷新", fontSize = 13.sp) }
        }

        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Accent)
            }

            error != null -> EmptyState(
                title = "榜单拉不下来",
                desc = "$error\n\n检查手机网络，或稍后再试。",
                action = "重试",
                onAction = { load(rank) },
            )

            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(items, key = { it.id }) { a ->
                    AlbumCard(a, onClick = { onOpenAlbum(a.id) })
                }
            }
        }
    }
}

@Composable
fun AlbumCard(a: AlbumBrief, onClick: () -> Unit) {
    Column(Modifier.clickable(onClick = onClick)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(RCard)),
        ) {
            CoverPlaceholder(a.title, Modifier.fillMaxSize())
            if (Store.isFollowing(a.id)) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(RBadge))
                        .background(Accent)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text("追更中", color = Color.White, fontSize = 9.sp)
                }
            }
        }
        Text(
            a.title,
            color = TextMain,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        Text(
            a.author.ifEmpty { "—" },
            color = TextDim,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@Composable
fun SearchScreen(onOpenAlbum: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<AlbumBrief>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var searched by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun doSearch() {
        val q = query.trim()
        if (q.isEmpty()) return
        loading = true
        error = null
        searched = true
        scope.launch {
            try {
                items = io {
                    JmApi.refreshImgHost()
                    JmApi.search(q, 1)
                }
            } catch (e: Exception) {
                error = "${e.javaClass.simpleName}: ${e.message}"
                items = emptyList()
            } finally {
                loading = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Surface1)
                .statusBarsPadding()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("标题关键词 或 JM 号", fontSize = 13.sp) },
                singleLine = true,
            )
            TextButton(onClick = { doSearch() }) { Text("搜索") }
        }

        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Accent)
            }

            error != null -> EmptyState(
                title = "搜索失败",
                desc = error ?: "",
                action = "重试",
                onAction = { doSearch() },
            )

            searched && items.isEmpty() -> EmptyState(
                title = "没有结果",
                desc = "换个关键词，或直接输入 JM 编号试试。",
            )

            !searched -> EmptyState(
                title = "搜索",
                desc = "输入标题关键词，或直接输 JM 号（例如 420432）。",
            )

            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(items, key = { it.id }) { a ->
                    AlbumCard(a, onClick = { onOpenAlbum(a.id) })
                }
            }
        }
    }
}
