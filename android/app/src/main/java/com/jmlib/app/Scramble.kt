package com.jmlib.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect

/**
 * 禁漫的图片是横切成若干段后倒序拼接的，阅读前必须还原。
 * 分割数由 (scrambleId, 章节ID, 文件名) 决定。
 */
object Scramble {

    fun cutNum(scrambleId: Int, photoId: String, filename: String): Int {
        val aid = photoId.toLongOrNull() ?: return 0
        if (aid < scrambleId) return 0
        if (aid < 268850L) return 10
        val x = if (aid < 421926L) 10 else 8
        val h = JmCrypto.md5("$photoId$filename")
        var num = h.last().code % x
        num = num * 2 + 2
        return num
    }

    /** 把打乱的图还原。num 为 0 时原样返回。 */
    fun decode(src: Bitmap, num: Int): Bitmap {
        if (num <= 0) return src
        val w = src.width
        val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val over = h % num
        for (i in 0 until num) {
            var move = h / num
            val ySrc = h - move * (i + 1) - over
            var yDst = move * i
            if (i == 0) move += over else yDst += over
            if (move <= 0) continue
            canvas.drawBitmap(
                src,
                Rect(0, ySrc, w, ySrc + move),
                Rect(0, yDst, w, yDst + move),
                paint,
            )
        }
        return out
    }
}
