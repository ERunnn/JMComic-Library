package com.jmlib.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
        }

        FollowCheck.schedule(this)

        setContent {
            JmTheme {
                AppRoot()
            }
        }
    }
}

private val TABS = listOf("追更", "发现", "搜索", "设置")

@Composable
private fun AppRoot() {
    var tab by remember { mutableStateOf(0) }
    var detailId by remember { mutableStateOf<String?>(null) }
    var reader by remember { mutableStateOf<Triple<String, String, String>?>(null) }
    var checking by remember { mutableStateOf(false) }

    // 启动时若已过检查周期，自动查一次
    LaunchedEffect(Unit) {
        val hours = Store.settings.intervalHours
        if (hours <= 0) return@LaunchedEffect
        if (Store.follows.value.isEmpty()) return@LaunchedEffect
        val due = System.currentTimeMillis() - Store.lastCheck > hours * 3600_000L
        if (!due) return@LaunchedEffect
        checking = true
        withContext(Dispatchers.IO) {
            try {
                FollowCheck.run(App.instance, notify = true)
            } catch (_: Exception) {
            }
        }
        checking = false
    }

    val r = reader
    if (r != null) {
        ReaderScreen(
            albumId = r.first,
            chapterId = r.second,
            chapterName = r.third,
            onBack = { reader = null },
        )
        BackHandler { reader = null }
        return
    }

    val d = detailId
    if (d != null) {
        DetailScreen(
            albumId = d,
            onBack = { detailId = null },
            onRead = { aid, cid, cname -> reader = Triple(aid, cid, cname) },
        )
        BackHandler { detailId = null }
        return
    }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> FollowScreen(
                    onOpenAlbum = { detailId = it },
                    onGoDiscover = { tab = 1 },
                )
                1 -> DiscoverScreen(onOpenAlbum = { detailId = it })
                2 -> SearchScreen(onOpenAlbum = { detailId = it })
                else -> SettingsScreen()
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .background(Surface1)
                .navigationBarsPadding()
                .padding(vertical = 10.dp),
        ) {
            TABS.forEachIndexed { i, label ->
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { tab = i },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        label,
                        color = if (tab == i) Accent else TextDim,
                        fontSize = 13.sp,
                        fontWeight = if (tab == i) FontWeight.Medium else FontWeight.Normal,
                    )
                }
            }
        }
    }
}
