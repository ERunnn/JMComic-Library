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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun SettingsScreen() {
    var s by remember { mutableStateOf(Store.settings) }

    fun apply(n: Settings) {
        s = n
        Store.saveSettings(n)
        FollowCheck.schedule(App.instance)
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .background(Surface1)
                .statusBarsPadding()
                .padding(16.dp),
        ) {
            Text("设置", color = TextMain, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }

        SectionTitle("追更提醒")

        SettingRow("定时检查", "${s.intervalHours} 小时一次") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "关", 3 to "3h", 6 to "6h", 12 to "12h", 24 to "24h").forEach { (h, label) ->
                    val active = s.intervalHours == h
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(RPanel))
                            .background(if (active) Accent else Surface2)
                            .clickable { apply(s.copy(intervalHours = h)) }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            label,
                            color = if (active) androidx.compose.ui.graphics.Color.White else TextDim,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }

        SettingRow("新章节通知", "有更新时发系统通知") {
            Switch(
                checked = s.notifyEnabled,
                onCheckedChange = { apply(s.copy(notifyEnabled = it)) },
            )
        }

        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(RBtn))
                .background(Surface2)
                .padding(12.dp),
        ) {
            Text(
                "检查是串行请求，每次间隔 350ms，避免被接口限流。" +
                    "系统省电策略可能推迟后台检查，若久未提醒，打开一次 App 会立即检查。",
                color = TextDim,
                fontSize = 11.sp,
                lineHeight = 17.sp,
            )
        }

        SectionTitle("阅读")

        SettingRow("阅读模式", if (s.readerMode == "paged") "左右翻页" else "竖向滚动") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("paged" to "翻页", "vertical" to "竖向").forEach { (k, label) ->
                    val active = s.readerMode == k
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(RPanel))
                            .background(if (active) Accent else Surface2)
                            .clickable { apply(s.copy(readerMode = k)) }
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    ) {
                        Text(
                            label,
                            color = if (active) androidx.compose.ui.graphics.Color.White else TextDim,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }

        SectionTitle("接口")

        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(RBtn))
                .background(Surface2)
                .padding(12.dp),
        ) {
            Column {
                Text("当前 API 域名", color = TextDim, fontSize = 11.sp)
                Text(
                    JmApi.currentDomains().joinToString("\n"),
                    color = TextMain,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Text(
                    "图床：${JmApi.imgHost}",
                    color = TextDim,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }

        Box(Modifier.height(20.dp))

        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(RBtn))
                .background(Surface2)
                .padding(12.dp),
        ) {
            Text(
                "内容来自网络，本应用不存储、不分发任何内容，仅供技术学习。请确认已满 18 岁并遵守所在地法律。",
                color = TextDim,
                fontSize = 11.sp,
                lineHeight = 17.sp,
            )
        }

        Box(Modifier.height(40.dp))
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        color = Accent,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 4.dp),
    )
}

@Composable
private fun SettingRow(title: String, subtitle: String, trailing: @Composable () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = TextMain, fontSize = 14.sp)
            Text(subtitle, color = TextDim, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
        }
        trailing()
    }
}
