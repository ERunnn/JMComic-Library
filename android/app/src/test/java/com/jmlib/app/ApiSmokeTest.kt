package com.jmlib.app

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 真连 JM 接口，验证 Kotlin 版的加解密、域名、请求、解析是否和 Python 版一致。
 * 需要本机代理 127.0.0.1:7890 可用。
 */
class ApiSmokeTest {

    private fun setupProxy() {
        System.setProperty("http.proxyHost", "127.0.0.1")
        System.setProperty("http.proxyPort", "7890")
        System.setProperty("https.proxyHost", "127.0.0.1")
        System.setProperty("https.proxyPort", "7890")
        System.setProperty("http.nonProxyHosts", "localhost|127.0.0.1")
    }

    @Test
    fun realApiWorks() {
        setupProxy()

        // 1. 域名更新 + cookie + 榜单
        val list = JmApi.categoriesFilter(1, "m")
        println("[1] 月榜条数 = ${list.size}")
        assertTrue("榜单为空", list.isNotEmpty())
        println("    首条 = ${list[0].id} / ${list[0].title} / ${list[0].author} / ${list[0].category}")

        // 2. 详情
        val d = JmApi.albumDetail("286368")
        println("[2] 详情 = ${d.title}")
        println("    作者=${d.author} 章节=${d.chapterCount} 页=${d.pageCount} 标签=${d.tags.take(4)}")
        assertTrue("详情标题为空", d.title.isNotEmpty())
        assertTrue("章节为空", d.chapters.isNotEmpty())

        // 3. 章节 + 图片列表
        val first = d.chapters.first()
        val ch = JmApi.chapter(first.id)
        println("[3] 章节 = ${ch.name} / 图片数=${ch.images.size} / 首图=${ch.images.firstOrNull()}")
        assertTrue("图片列表为空", ch.images.isNotEmpty())

        // 4. 图床 + 实际下字节
        JmApi.refreshImgHost()
        println("[4] 图床 = ${JmApi.imgHost}")
        val url = JmApi.imageUrl(ch.id, ch.images.first())
        println("    图片URL = $url")
        val bytes = Http.get(
            url,
            mapOf(
                "User-Agent" to Http.UA,
                "Referer" to "https://${JmApi.currentDomains().first()}",
            ),
            25000,
        )
        println("    图片字节 = ${bytes.size}")
        assertTrue("图片下载失败", bytes.size > 1000)

        // 5. 切割参数
        val sid = JmApi.scrambleId(ch.id)
        val num = Scramble.cutNum(sid, ch.id, ch.images.first())
        println("[5] scrambleId = $sid / 分割数 = $num")

        // 6. 搜索
        val s = JmApi.search("芙莉蓮", 1)
        println("[6] 搜索结果 = ${s.size} 条")
        s.take(3).forEach { println("    ${it.id} ${it.title.take(30)}") }
    }
}
