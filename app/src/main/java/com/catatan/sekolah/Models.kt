package com.catatan.sekolah

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

data class Task(
    val id: Long,
    var title: String,
    var subject: String,
    var dueDate: Long, // milidetik, awal hari deadline
    var notes: String,
    var done: Boolean,
    var u: Long = 0 // stempel perubahan terakhir (ms), dipakai sinkron dengan Kas Kelas
)

data class Lesson(
    val id: Long,
    var day: Int, // Calendar.MONDAY .. Calendar.SUNDAY
    var subject: String,
    var start: String, // "HH:mm"
    var end: String,
    var room: String,
    var u: Long = 0,
    var jp: Int = 0 // jumlah jam pelajaran (0 = tidak diisi)
)

val DAY_ORDER = intArrayOf(
    Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY,
    Calendar.FRIDAY, Calendar.SATURDAY, Calendar.SUNDAY
)
val DAY_NAMES = arrayOf("Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu", "Minggu")

/** 1 jam pelajaran = 40 menit (Senin–Kamis, Sabtu–Minggu), 30 menit (Jumat). */
fun jpMinutes(day: Int): Int = if (day == Calendar.FRIDAY) 30 else 40

fun toMin(hm: String): Int = try { hm.substringBefore(":").toInt() * 60 + hm.substringAfter(":").toInt() } catch (_: Exception) { 0 }

fun fromMin(m: Int): String { val t = ((m % 1440) + 1440) % 1440; return "%02d:%02d".format(t / 60, t % 60) }

fun dayName(day: Int): String = DAY_NAMES[DAY_ORDER.indexOf(day).coerceAtLeast(0)]

object Store {
    /** Naik tiap ada perubahan lokal; Sync memakainya untuk mendeteksi perubahan saat permintaan berjalan. */
    @Volatile var rev: Long = 0

    private fun prefs(c: Context) = c.getSharedPreferences("data", Context.MODE_PRIVATE)

    fun tasks(c: Context): MutableList<Task> {
        val out = mutableListOf<Task>()
        try {
            val arr = JSONArray(prefs(c).getString("tasks", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    Task(
                        o.getLong("id"), o.getString("title"), o.optString("subject"),
                        o.getLong("dueDate"), o.optString("notes"), o.optBoolean("done"), o.optLong("u", 0)
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun saveTasks(c: Context, list: List<Task>, silent: Boolean = false) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject().put("id", it.id).put("title", it.title).put("subject", it.subject)
                    .put("dueDate", it.dueDate).put("notes", it.notes).put("done", it.done).put("u", it.u)
            )
        }
        prefs(c).edit().putString("tasks", arr.toString()).apply()
        if (!silent) rev++
    }

    fun lessons(c: Context): MutableList<Lesson> {
        val out = mutableListOf<Lesson>()
        try {
            val arr = JSONArray(prefs(c).getString("lessons", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    Lesson(
                        o.getLong("id"), o.getInt("day"), o.getString("subject"),
                        o.getString("start"), o.getString("end"), o.optString("room"), o.optLong("u", 0), o.optInt("jp", 0)
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun saveLessons(c: Context, list: List<Lesson>, silent: Boolean = false) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject().put("id", it.id).put("day", it.day).put("subject", it.subject)
                    .put("start", it.start).put("end", it.end).put("room", it.room).put("u", it.u).put("jp", it.jp)
            )
        }
        prefs(c).edit().putString("lessons", arr.toString()).apply()
        if (!silent) rev++
    }

    /** Tanda hapus (id -> waktu hapus) untuk kind "tasks" atau "lessons"; dikirim ke server agar item tidak hidup lagi. */
    fun tombs(c: Context, kind: String): MutableMap<Long, Long> {
        val out = mutableMapOf<Long, Long>()
        try {
            val o = JSONObject(prefs(c).getString("del_$kind", "{}") ?: "{}")
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                out[k.toLong()] = o.optLong(k, 0)
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun saveTombs(c: Context, kind: String, m: Map<Long, Long>, silent: Boolean = false) {
        val o = JSONObject()
        for ((k, v) in m) o.put(k.toString(), v)
        prefs(c).edit().putString("del_$kind", o.toString()).apply()
        if (!silent) rev++
    }

    fun addTomb(c: Context, kind: String, id: Long) {
        val m = tombs(c, kind)
        m[id] = System.currentTimeMillis()
        saveTombs(c, kind, m)
    }
}
