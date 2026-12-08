package com.jmlib.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// 与电脑端 web/style.css 的 :root 变量保持一致
val Bg = Color(0xFF000000)          // --bg
val Surface1 = Color(0xFF0E0E10)    // --panel
val Surface2 = Color(0xFF16161A)    // --card-hover
val Line = Color(0xFF1E1E22)        // --line
val Accent = Color(0xFF8AC6DF)      // --accent
val AccentOrange = Color(0xFFFF9762) // --accent-orange
val TextMain = Color(0xFFF2F1F6)    // --text
val TextDim = Color(0xFF8A8796)     // --muted
val RedDot = Color(0xFFE5484D)      // .card-upd 的气泡色

/**
 * 圆角与间距，跟电脑端 web/style.css 对齐：
 * RCard  = --radius (10px)   封面、卡片
 * RPill  = 18px              胶囊标签
 * RBtn   = 8px               按钮、输入框
 * RPanel = 14px              设置分组那种大面板
 * RBadge = 4px               封面上的小角标
 */
val RCard = 10.dp
val RPill = 18.dp
val RBtn = 8.dp
val RPanel = 14.dp
val RBadge = 4.dp

private val scheme = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF06222B),
    background = Bg,
    onBackground = TextMain,
    surface = Surface1,
    onSurface = TextMain,
    surfaceVariant = Surface2,
    onSurfaceVariant = TextDim,
    error = RedDot,
)

@Composable
fun JmTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = Bg) { content() }
    }
}

/** 没封面时的占位：取标题首字，按 id 换个色。 */
@Composable
fun CoverPlaceholder(title: String, modifier: Modifier = Modifier) {
    val palette = listOf(
        Color(0xFF2B3A55), Color(0xFF3A2B45), Color(0xFF2B4536),
        Color(0xFF453A2B), Color(0xFF2B4345), Color(0xFF3F2B3A),
    )
    val c = palette[(title.hashCode().let { if (it < 0) -it else it }) % palette.size]
    Box(modifier.background(c), contentAlignment = Alignment.Center) {
        Text(
            text = title.take(1),
            color = Color(0xFFB9C4D6),
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
fun EmptyState(title: String, desc: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        Text(
            desc,
            color = TextDim,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 10.dp),
        )
        if (action != null && onAction != null) {
            Button(onClick = onAction, modifier = Modifier.padding(top = 20.dp)) {
                Text(action)
            }
        }
    }
}

@Composable
fun Tag(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Surface2)
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) {
        Text(text, color = TextDim, fontSize = 11.sp)
    }
}

@Composable
fun NewBadge(count: Int) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(RedDot)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(
            if (count > 99) "99+" else "+$count",
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
fun HSpacer(w: Int) = Box(Modifier.size(w.dp, 1.dp))

@Composable
fun RowScopeSpacer() = Box(Modifier.fillMaxWidth())

/**
 * 网络请求一律走这里。
 * JmApi 是阻塞实现，直接在主线程调会抛 NetworkOnMainThreadException。
 */
suspend fun <T> io(block: () -> T): T = kotlinx.coroutines.withContext(
    kotlinx.coroutines.Dispatchers.IO,
) { block() }
