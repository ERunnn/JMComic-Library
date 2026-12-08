package com.jmlib.app

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
fun ReaderScreen(
    albumId: String,
    chapterId: String,
    chapterName: String,
    onBack: () -> Unit,
) {
    var chapter by remember(chapterId) { mutableStateOf<ChapterDetail?>(null) }
    var error by remember(chapterId) { mutableStateOf<String?>(null) }
    var showBar by remember { mutableStateOf(true) }
    val vertical = Store.settings.readerMode == "vertical"
    val scope = rememberCoroutineScope()

    LaunchedEffect(chapterId) {
        try {
            chapter = io {
                JmApi.refreshImgHost()
                JmApi.chapter(chapterId)
            }
        } catch (e: Exception) {
            error = "${e.javaClass.simpleName}: ${e.message}"
        }
    }

    val ch = chapter

    Box(Modifier.fillMaxSize().background(Color(0xFF0B0D10))) {
        when {
            error != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("加载失败", color = TextMain, fontSize = 15.sp)
                    Text(error ?: "", color = TextDim, fontSize = 12.sp,
                        modifier = Modifier.padding(20.dp))
                    TextButton(onClick = onBack) { Text("返回") }
                }
            }

            ch == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Accent)
            }

            else -> {
                val startPage = Store.progress(albumId)
                    ?.takeIf { it.first == chapterId }?.second ?: 0

                if (vertical) {
                    VerticalReader(ch, albumId, chapterId, startPage)
                } else {
                    PagedReader(
                        ch = ch,
                        albumId = albumId,
                        chapterId = chapterId,
                        startPage = startPage,
                        onToggleBar = { showBar = !showBar },
                    )
                }
            }
        }

        // 顶部信息条
        if (showBar) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Color(0xE6141619))
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onBack) { Text("‹ 返回", color = TextMain, fontSize = 14.sp) }
                    Column(Modifier.weight(1f)) {
                        Text(
                            chapterName.ifEmpty { ch?.name.orEmpty() },
                            color = TextMain,
                            fontSize = 13.sp,
                            maxLines = 1,
                        )
                        Text(
                            "${ch?.images?.size ?: 0} 页 · ${if (vertical) "竖向" else "翻页"}",
                            color = TextDim,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PagedReader(
    ch: ChapterDetail,
    albumId: String,
    chapterId: String,
    startPage: Int,
    onToggleBar: () -> Unit,
) {
    val pager = rememberPagerState(
        initialPage = startPage.coerceIn(0, (ch.images.size - 1).coerceAtLeast(0)),
        pageCount = { ch.images.size },
    )
    val scope = rememberCoroutineScope()

    LaunchedEffect(pager.currentPage) {
        Store.saveProgress(albumId, chapterId, pager.currentPage)
    }

    Box(Modifier.fillMaxSize()) {
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            PageView(
                photoId = ch.id,
                filename = ch.images[page],
                onTapLeft = {
                    scope.launch {
                        if (pager.currentPage > 0) pager.animateScrollToPage(pager.currentPage - 1)
                    }
                },
                onTapRight = {
                    scope.launch {
                        if (pager.currentPage < ch.images.size - 1) {
                            pager.animateScrollToPage(pager.currentPage + 1)
                        }
                    }
                },
                onTapCenter = onToggleBar,
            )
        }

        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 12.dp)
                .background(Color(0x99000000), androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Text(
                "${pager.currentPage + 1} / ${ch.images.size}",
                color = Color(0xFFD6DCE8),
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun VerticalReader(
    ch: ChapterDetail,
    albumId: String,
    chapterId: String,
    startPage: Int,
) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = startPage.coerceAtLeast(0))

    LaunchedEffect(state.firstVisibleItemIndex) {
        Store.saveProgress(albumId, chapterId, state.firstVisibleItemIndex)
    }

    LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
        itemsIndexed(ch.images) { _, file ->
            PageView(
                photoId = ch.id,
                filename = file,
                onTapLeft = {},
                onTapRight = {},
                onTapCenter = {},
                scrollable = false,
            )
        }
    }
}

@Composable
private fun PageView(
    photoId: String,
    filename: String,
    onTapLeft: () -> Unit,
    onTapRight: () -> Unit,
    onTapCenter: () -> Unit,
    scrollable: Boolean = true,
) {
    val key = "p:$photoId:$filename"
    var bmp by remember(key) { mutableStateOf<Bitmap?>(ImageLoader.peek(key)) }

    LaunchedEffect(key) {
        if (bmp == null) bmp = ImageLoader.loadPage(photoId, filename)
    }

    val tapModifier = Modifier.pointerInput(key) {
        detectTapGestures { offset ->
            val w = size.width
            when {
                offset.x < w * 0.3f -> onTapLeft()
                offset.x > w * 0.7f -> onTapRight()
                else -> onTapCenter()
            }
        }
    }

    val b = bmp
    if (b == null) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(420.dp)
                .then(tapModifier),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(color = Accent, modifier = Modifier.height(28.dp))
        }
    } else {
        val img = Modifier
            .fillMaxWidth()
            .then(tapModifier)

        if (scrollable) {
            Box(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
            ) {
                Image(
                    bitmap = b.asImageBitmap(),
                    contentDescription = null,
                    modifier = img,
                    contentScale = ContentScale.FillWidth,
                )
            }
        } else {
            Image(
                bitmap = b.asImageBitmap(),
                contentDescription = null,
                modifier = img,
                contentScale = ContentScale.FillWidth,
            )
        }
    }
}
