package com.jmlib.app

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** 一个追更条目。chapters 记的是「已知章节数」基线。 */
data class FollowItem(
    val albumId: String,
    val title: String,
    val author: String = "",
    val coverPhotoId: String = "",
    val coverFile: String = "",
    val chapters: Int = 0,
    val lastCheck: Long = 0L,
    val newChapters: Int = 0,
    val addedAt: Long = System.currentTimeMillis(),
)

data class Settings(
    val intervalHours: Int = 6,
    val notifyEnabled: Boolean = true,
    val onlyWifi: Boolean = false,
    val readerMode: String = "paged",   // paged / vertical
)

object Store {

    private const val PREF = "jmlib"
    private const val K_FOLLOW = "follows"
    private const val K_INTERVAL = "interval_hours"
    private const val K_NOTIFY = "notify"
    private const val K_WIFI = "only_wifi"
    private const val K_READER = "reader_mode"
    private const val K_LAST_CHECK = "last_check"

    private lateinit var sp: SharedPreferences

    private val _follows = MutableStateFlow<List<FollowItem>>(emptyList())
    val follows: StateFlow<List<FollowItem>> = _follows

    fun init(ctx: Context) {
        sp = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        _follows.value = readFollows()
    }

    // ---------- 追更 ----------

    private fun readFollows(): List<FollowItem> {
        val raw = sp.getString(K_FOLLOW, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<FollowItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    FollowItem(
                        albumId = o.optString("albumId"),
                        title = o.optString("title"),
                        author = o.optString("author", ""),
                        coverPhotoId = o.optString("coverPhotoId", ""),
                        coverFile = o.optString("coverFile", ""),
                        chapters = o.optInt("chapters", 0),
                        lastCheck = o.optLong("lastCheck", 0L),
                        newChapters = o.optInt("newChapters", 0),
                        addedAt = o.optLong("addedAt", 0L),
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeFollows(list: List<FollowItem>) {
        val arr = JSONArray()
        list.forEach { f ->
            arr.put(
                JSONObject().apply {
                    put("albumId", f.albumId)
                    put("title", f.title)
                    put("author", f.author)
                    put("coverPhotoId", f.coverPhotoId)
                    put("coverFile", f.coverFile)
                    put("chapters", f.chapters)
                    put("lastCheck", f.lastCheck)
                    put("newChapters", f.newChapters)
                    put("addedAt", f.addedAt)
                }
            )
        }
        sp.edit().putString(K_FOLLOW, arr.toString()).apply()
        _follows.value = list
    }

    fun isFollowing(albumId: String): Boolean = _follows.value.any { it.albumId == albumId }

    fun addFollow(item: FollowItem) {
        val list = _follows.value.toMutableList()
        list.removeAll { it.albumId == item.albumId }
        list.add(0, item)
        writeFollows(list)
    }

    fun removeFollow(albumId: String) {
        writeFollows(_follows.value.filterNot { it.albumId == albumId })
    }

    fun updateFollow(item: FollowItem) {
        writeFollows(_follows.value.map { if (it.albumId == item.albumId) item else it })
    }

    fun replaceAll(list: List<FollowItem>) = writeFollows(list)

    // ---------- 设置 ----------

    val settings: Settings
        get() = Settings(
            intervalHours = sp.getInt(K_INTERVAL, 6),
            notifyEnabled = sp.getBoolean(K_NOTIFY, true),
            onlyWifi = sp.getBoolean(K_WIFI, false),
            readerMode = sp.getString(K_READER, "paged") ?: "paged",
        )

    fun saveSettings(s: Settings) {
        sp.edit()
            .putInt(K_INTERVAL, s.intervalHours)
            .putBoolean(K_NOTIFY, s.notifyEnabled)
            .putBoolean(K_WIFI, s.onlyWifi)
            .putString(K_READER, s.readerMode)
            .apply()
    }

    var lastCheck: Long
        get() = sp.getLong(K_LAST_CHECK, 0L)
        set(v) = sp.edit().putLong(K_LAST_CHECK, v).apply()

    // ---------- 阅读进度 ----------

    fun saveProgress(albumId: String, chapterId: String, page: Int) {
        sp.edit()
            .putString("p_$albumId", "$chapterId|$page")
            .apply()
    }

    fun progress(albumId: String): Pair<String, Int>? {
        val v = sp.getString("p_$albumId", null) ?: return null
        val parts = v.split("|")
        if (parts.size != 2) return null
        return parts[0] to (parts[1].toIntOrNull() ?: 0)
    }
}
