package com.catatan.sekolah

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.app.TimePickerDialog
import android.text.InputType
import androidx.appcompat.app.AlertDialog
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/** Satu waktu istirahat. days kosong = berlaku semua hari. */
data class Brk(val id: Long, var s: String, var e: String, var n: String, var days: MutableList<String> = mutableListOf())

/** Pengaturan jadwal: menit per 1 JP tiap hari + jam istirahat. u = stempel perubahan (sinkron: yang terbaru menang). */
class SchedCfg(var u: Long = 0, val jm: MutableMap<String, Int> = mutableMapOf(), val br: MutableList<Brk> = mutableListOf())

fun defaultJp(day: Int): Int = if (day == Calendar.FRIDAY) 30 else 40

object SchedStore {
    private fun prefs(c: Context) = c.getSharedPreferences("data", Context.MODE_PRIVATE)

    fun fromJson(o: JSONObject?): SchedCfg {
        val cfg = SchedCfg()
        if (o == null) return cfg
        cfg.u = o.optLong("u", 0)
        val jm = o.optJSONObject("jm")
        if (jm != null) for (d in DAY_NAMES) { val v = jm.optInt(d, 0); if (v in 5..180) cfg.jm[d] = v }
        val br = o.optJSONArray("br") ?: JSONArray()
        for (i in 0 until br.length()) {
            val b = br.optJSONObject(i) ?: continue
            val dl = mutableListOf<String>()
            val da = b.optJSONArray("d")
            if (da != null) for (k in 0 until da.length()) { val d = da.optString(k); if (d in DAY_NAMES) dl.add(d) }
            val s = b.optString("s"); val e = b.optString("e")
            if (s.length == 5 && e.length == 5 && toMin(s) < toMin(e)) cfg.br.add(Brk(b.optLong("id", System.currentTimeMillis() + i), s, e, b.optString("n"), dl))
        }
        return cfg
    }

    fun toJson(cfg: SchedCfg): JSONObject {
        val jm = JSONObject()
        for ((k, v) in cfg.jm) jm.put(k, v)
        val br = JSONArray()
        for (b in cfg.br) br.put(JSONObject().put("id", b.id).put("s", b.s).put("e", b.e).put("n", b.n).put("d", JSONArray(b.days)))
        return JSONObject().put("u", cfg.u).put("jm", jm).put("br", br)
    }

    fun get(c: Context): SchedCfg = try { fromJson(JSONObject(prefs(c).getString("cfg", "{}") ?: "{}")) } catch (_: Exception) { SchedCfg() }

    fun save(c: Context, cfg: SchedCfg, silent: Boolean = false) {
        prefs(c).edit().putString("cfg", toJson(cfg).toString()).apply()
        if (!silent) Store.rev++
    }
}

/** Menit untuk 1 JP pada hari itu (pengaturan; bila belum diatur: 40, Jumat 30). */
fun jpLen(cfg: SchedCfg, day: Int): Int = cfg.jm[dayName(day)]?.takeIf { it in 5..180 } ?: defaultJp(day)

/** Istirahat yang berlaku di hari itu, urut jam (menit sejak 00:00). */
fun breaksFor(cfg: SchedCfg, day: Int): List<Pair<Int, Int>> =
    cfg.br.filter { it.days.isEmpty() || dayName(day) in it.days }.map { toMin(it.s) to toMin(it.e) }.sortedBy { it.first }

/** Jam selesai bila pelajaran jp JP dimulai pukul start; waktu istirahat dilompati (tidak ikut dihitung). */
fun endAfterJp(cfg: SchedCfg, day: Int, start: String, jp: Int): String {
    var need = jp * jpLen(cfg, day)
    var cur = toMin(start)
    val br = breaksFor(cfg, day)
    var guard = 0
    while (need > 0 && guard++ < 40) {
        val inside = br.firstOrNull { cur >= it.first && cur < it.second }
        if (inside != null) { cur = inside.second; continue }
        val next = br.firstOrNull { it.first > cur }
        if (next == null || next.first - cur >= need) { cur += need; need = 0 } else { need -= next.first - cur; cur = next.second }
    }
    return fromMin(cur)
}

/** Potongan waktu belajar pelajaran ini (istirahat di tengahnya dikeluarkan). */
fun lessonSegments(cfg: SchedCfg, day: Int, start: String, end: String): List<Pair<Int, Int>> {
    var cur = toMin(start)
    val fin = toMin(end)
    val out = mutableListOf<Pair<Int, Int>>()
    for (b in breaksFor(cfg, day)) {
        if (b.second <= cur || b.first >= fin) continue
        if (b.first > cur) out.add(cur to b.first)
        cur = maxOf(cur, b.second)
    }
    if (cur < fin) out.add(cur to fin)
    return out
}

private fun fmtJp(x: Double): String = if (x % 1.0 == 0.0) x.toInt().toString() else (Math.round(x * 100) / 100.0).toString().replace('.', ',')

/** Keterangan: " • 120 menit • 3 JP (1 + 2 JP, istirahat 12:00–12:30)". Menit = waktu belajar saja, tanpa istirahat. */
fun lessonInfo(cfg: SchedCfg, l: Lesson): String {
    val segs = lessonSegments(cfg, l.day, l.start, l.end)
    val mnt = segs.sumOf { it.second - it.first }
    val per = jpLen(cfg, l.day).toDouble()
    val parts = mutableListOf<String>()
    if (mnt > 0) parts.add("$mnt menit")
    val total = if (l.jp > 0) l.jp.toDouble() else mnt / per
    if (mnt > 0 || l.jp > 0) parts.add((if (l.jp > 0 || total % 1.0 == 0.0) "" else "≈") + fmtJp(total) + " JP")
    var s = if (parts.isEmpty()) "" else " • " + parts.joinToString(" • ")
    if (segs.size > 1) {
        val inner = lessonSegmentsBreaks(cfg, l)
        s += " (" + segs.joinToString(" + ") { fmtJp((it.second - it.first) / per) } + " JP" + (if (inner.isNotEmpty()) ", istirahat $inner" else "") + ")"
    }
    return s
}

/** Keterangan satu potongan pelajaran yang terbelah istirahat: menit + JP bagiannya (JP terdaftar dibagi menurut menit). */
fun lessonSegInfo(cfg: SchedCfg, l: Lesson, segs: List<Pair<Int, Int>>, i: Int): String {
    val per = jpLen(cfg, l.day).toDouble()
    val tot = segs.sumOf { it.second - it.first }
    val m = segs[i].second - segs[i].first
    val x = if (l.jp > 0 && tot > 0) l.jp.toDouble() * m / tot else m / per
    val approx = if (Math.abs(x - Math.round(x)) < 0.05) "" else "≈"
    var s = " • $m menit • $approx" + fmtJp(x) + " JP"
    if (i == 0) s += " • total $tot menit" + (if (l.jp > 0) " • ${l.jp} JP" else "")
    return s
}

private fun lessonSegmentsBreaks(cfg: SchedCfg, l: Lesson): String {
    val s = toMin(l.start); val e = toMin(l.end)
    return breaksFor(cfg, l.day).filter { it.first > s && it.second < e }.joinToString(", ") { fromMin(it.first) + "–" + fromMin(it.second) }
}

object SchedSettings {
    private fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    /** Dialog Pengaturan jadwal: menit per JP tiap hari + daftar istirahat. */
    fun show(ctx: Context, onDone: () -> Unit) {
        if (Sync.readOnly(ctx)) {
            Toast.makeText(ctx, "Token lihat saja: pengaturan jadwal hanya bisa dilihat. Pakai token Admin untuk mengubah.", Toast.LENGTH_LONG).show()
            return
        }
        val cfg = SchedStore.get(ctx)
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(ctx, 22), dp(ctx, 8), dp(ctx, 22), dp(ctx, 4)) }
        val sv = ScrollView(ctx).apply { addView(root) }

        fun head(t: String) = TextView(ctx).apply { text = t; textSize = 14f; setTypeface(typeface, android.graphics.Typeface.BOLD); setPadding(0, dp(ctx, 10), 0, dp(ctx, 4)) }
        root.addView(head("Menit dalam 1 jam pelajaran (JP)"))
        val fields = mutableMapOf<String, EditText>()
        for ((i, d) in DAY_NAMES.withIndex()) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(TextView(ctx).apply { text = d; textSize = 15f }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val et = EditText(ctx).apply {
                inputType = InputType.TYPE_CLASS_NUMBER; setText(jpLen(cfg, DAY_ORDER[i]).toString()); gravity = Gravity.CENTER
                maxLines = 1; filters = arrayOf(android.text.InputFilter.LengthFilter(3))
            }
            fields[d] = et
            row.addView(et, LinearLayout.LayoutParams(dp(ctx, 70), LinearLayout.LayoutParams.WRAP_CONTENT))
            row.addView(TextView(ctx).apply { text = " menit"; textSize = 14f })
            root.addView(row)
        }
        root.addView(head("Jam istirahat"))
        root.addView(TextView(ctx).apply { text = "Waktu istirahat tidak dihitung sebagai JP. Pelajaran yang melewati istirahat otomatis terbagi (mis. 3 JP = 1 JP sebelum + 2 JP sesudah istirahat)."; textSize = 12f; alpha = 0.7f })
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)

        fun daysText(b: Brk) = if (b.days.isEmpty()) "Semua hari" else b.days.joinToString(", ") { it.take(3) }
        fun editBreak(b: Brk?, refresh: () -> Unit) {
            val v = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(ctx, 22), dp(ctx, 8), dp(ctx, 22), 0) }
            val name = EditText(ctx).apply { hint = "Nama (mis. Istirahat 1)"; setText(b?.n ?: ""); maxLines = 1 }
            var st = b?.s ?: "09:45"; var en = b?.e ?: "10:10"
            val bs = Button(ctx); val be = Button(ctx)
            fun show() { bs.text = "Mulai $st"; be.text = "Selesai $en" }
            show()
            bs.setOnClickListener { TimePickerDialog(ctx, { _, h, m -> st = "%02d:%02d".format(h, m); show() }, st.substringBefore(":").toInt(), st.substringAfter(":").toInt(), true).show() }
            be.setOnClickListener { TimePickerDialog(ctx, { _, h, m -> en = "%02d:%02d".format(h, m); show() }, en.substringBefore(":").toInt(), en.substringAfter(":").toInt(), true).show() }
            val chosen = BooleanArray(7) { b != null && DAY_NAMES[it] in b.days }
            val daysBtn = Button(ctx)
            fun dtext() { val sel = DAY_NAMES.filterIndexed { i, _ -> chosen[i] }; daysBtn.text = if (sel.isEmpty()) "Berlaku: semua hari" else "Berlaku: " + sel.joinToString(", ") { it.take(3) } }
            dtext()
            daysBtn.setOnClickListener {
                AlertDialog.Builder(ctx).setTitle("Hari berlaku (kosongkan = semua hari)")
                    .setMultiChoiceItems(DAY_NAMES, chosen) { _, i, c -> chosen[i] = c }
                    .setPositiveButton("OK") { _, _ -> dtext() }.show()
            }
            v.addView(name); v.addView(bs); v.addView(be); v.addView(daysBtn)
            AlertDialog.Builder(ctx).setTitle(if (b == null) "Tambah istirahat" else "Ubah istirahat").setView(v)
                .setPositiveButton("Simpan") { _, _ ->
                    if (toMin(st) >= toMin(en)) { Toast.makeText(ctx, "Jam selesai harus setelah jam mulai.", Toast.LENGTH_LONG).show(); return@setPositiveButton }
                    val days = DAY_NAMES.filterIndexed { i, _ -> chosen[i] }.toMutableList()
                    val nm = name.text.toString().trim().ifEmpty { "Istirahat" }
                    if (b == null) cfg.br.add(Brk(System.currentTimeMillis(), st, en, nm, days))
                    else { b.s = st; b.e = en; b.n = nm; b.days = days }
                    refresh()
                }
                .setNegativeButton("Batal", null).show()
        }
        fun renderList() {
            list.removeAllViews()
            if (cfg.br.isEmpty()) list.addView(TextView(ctx).apply { text = "Belum ada jam istirahat."; textSize = 13f; setPadding(0, dp(ctx, 6), 0, dp(ctx, 6)) })
            for (b in cfg.br.sortedBy { toMin(it.s) }) {
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(ctx, 6), 0, dp(ctx, 6)) }
                row.addView(TextView(ctx).apply { text = "${b.n}\n${b.s}–${b.e} • ${daysText(b)}"; textSize = 14f }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(Button(ctx).apply { text = "Ubah"; setOnClickListener { editBreak(b) { renderList() } } })
                row.addView(Button(ctx).apply { text = "✕"; setOnClickListener { cfg.br.remove(b); renderList() } })
                list.addView(row)
            }
        }
        renderList()
        root.addView(Button(ctx).apply { text = "+ Tambah istirahat"; setOnClickListener { editBreak(null) { renderList() } } })

        AlertDialog.Builder(ctx).setTitle("Pengaturan jadwal").setView(sv)
            .setPositiveButton("Simpan") { _, _ ->
                for ((i, d) in DAY_NAMES.withIndex()) {
                    val v = fields[d]?.text.toString().toIntOrNull() ?: defaultJp(DAY_ORDER[i])
                    cfg.jm[d] = v.coerceIn(5, 180)
                }
                cfg.u = System.currentTimeMillis()
                SchedStore.save(ctx, cfg)
                Sync.scheduleSync(ctx)
                onDone()
            }
            .setNegativeButton("Batal", null).show()
    }
}
