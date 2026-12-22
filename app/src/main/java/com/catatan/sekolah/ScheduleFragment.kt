package com.catatan.sekolah

import android.app.TimePickerDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.text.Editable
import android.text.TextWatcher
import android.widget.AdapterView
import android.widget.LinearLayout
import android.widget.Toast
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.FloatingActionButton

class ScheduleFragment : Fragment(R.layout.fragment_list) {

    private lateinit var adapter: SchedAdapter
    private lateinit var empty: TextView
    private var data = mutableListOf<Lesson>()
    private val listener: () -> Unit = { if (isAdded && view != null) refresh() }

    override fun onStart() {
        super.onStart()
        Sync.onChanged = listener
        refresh()
    }

    override fun onStop() {
        super.onStop()
        if (Sync.onChanged === listener) Sync.onChanged = null
    }

    fun openSettings() { SchedSettings.show(requireContext()) { refresh() } }

    private fun blocked(): Boolean {
        if (Sync.readOnly(requireContext())) {
            Toast.makeText(requireContext(), "Token lihat saja: jadwal hanya bisa dilihat. Pakai token Admin untuk mengubah.", Toast.LENGTH_LONG).show()
            return true
        }
        return false
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val rv = view.findViewById<RecyclerView>(R.id.list)
        empty = view.findViewById(R.id.empty)
        empty.text = "Belum ada jadwal.\nKetuk + untuk menambah."
        rv.layoutManager = LinearLayoutManager(requireContext())
        adapter = SchedAdapter(emptyList(), ::bindItem, ::onItemClick, ::onItemLong)
        rv.adapter = adapter
        view.findViewById<FloatingActionButton>(R.id.fab).setOnClickListener { showDialog(null) }
        refresh()
    }

    private fun refresh() {
        val ctx = requireContext()
        data = Store.lessons(ctx)
        val prevCount = adapter.itemCount
        val cfg = SchedStore.get(ctx)
        val items = mutableListOf<SItem>()
        // dikelompokkan per hari: judul hari, lalu pelajaran + istirahat berurutan menurut jam
        for (d in DAY_ORDER) {
            val ls = data.filter { it.day == d }.sortedBy { toMin(it.start) }
            if (ls.isEmpty()) continue
            items.add(SItem.Head(d, ls.size))
            val rows = mutableListOf<Pair<Int, SItem>>()
            for (l in ls) {
                val segs = lessonSegments(cfg, d, l.start, l.end)
                if (segs.size > 1) segs.forEachIndexed { i, sg -> rows.add(sg.first to SItem.Seg(l, i, segs)) }
                else rows.add(toMin(l.start) to SItem.Seg(l, 0, segs))   // pelajaran yang terpotong istirahat dipecah jadi dua baris
            }
            for (b in cfg.br) {
                if (b.days.isNotEmpty() && dayName(d) !in b.days) continue
                rows.add(toMin(b.s) to SItem.Rest(b, d))
            }
            rows.sortedBy { it.first }.forEach { items.add(it.second) }
        }
        adapter.items = items
        val wasEmpty = prevCount == 0
        adapter.notifyDataSetChanged()
        if (wasEmpty && data.isNotEmpty()) {
            view?.findViewById<RecyclerView>(R.id.list)?.scheduleLayoutAnimation()
        }
        empty.visibility = if (data.isEmpty()) View.VISIBLE else View.GONE
        view?.findViewById<FloatingActionButton>(R.id.fab)?.let {
            if (Sync.readOnly(ctx)) it.hide() else it.show()
        }
    }

    private fun onItemClick(it: SItem) {
        when (it) {
            is SItem.Head -> showGroup(it.day)
            is SItem.Seg -> showGroup(it.l.day)
            is SItem.Rest -> showGroup(it.day)
        }
    }

    private fun onItemLong(it: SItem) { if (it is SItem.Seg) confirmDelete(it.l) }

    private fun bindItem(v: View, item: SItem) {
        when (item) {
            is SItem.Head -> {
                v.findViewById<TextView>(R.id.dayTitle).text = dayName(item.day)
                v.findViewById<TextView>(R.id.dayCount).text = "${item.n} mapel"
                v.findViewById<View>(R.id.dayEdit).visibility = if (Sync.readOnly(requireContext())) View.GONE else View.VISIBLE
            }
            is SItem.Rest -> {   // baris istirahat: ketuk untuk mengubah bersama jadwal hari itu
                v.findViewById<View>(R.id.check).visibility = View.GONE
                v.findViewById<View>(R.id.delete).visibility = View.GONE
                v.findViewById<TextView>(R.id.title).text = "☕ ${item.b.n.ifEmpty { "Istirahat" }}"
                v.findViewById<TextView>(R.id.sub).text = "${item.b.s}–${item.b.e} • tidak dihitung JP"
            }
            is SItem.Seg -> {
                val l = item.l
                val cfg = SchedStore.get(requireContext())
                v.findViewById<View>(R.id.check).visibility = View.GONE
                val del = v.findViewById<View>(R.id.delete)
                del.visibility = if (item.idx == 0) View.VISIBLE else View.GONE
                del.setOnClickListener { confirmDelete(l) }
                v.findViewById<TextView>(R.id.title).text = l.subject
                val room = if (l.room.isNotBlank()) " • ${l.room}" else ""
                val split = item.segs.size > 1
                val rng = if (split) fromMin(item.segs[item.idx].first) + "–" + fromMin(item.segs[item.idx].second) else "${l.start}–${l.end}"
                val info = if (split) lessonSegInfo(cfg, l, item.segs, item.idx) else lessonInfo(cfg, l)
                v.findViewById<TextView>(R.id.sub).text = rng + room + info
            }
        }
    }

    private fun confirmDelete(l: Lesson) {
        if (blocked()) return
        AlertDialog.Builder(requireContext())
            .setTitle("Hapus jadwal?")
            .setMessage("“${l.subject}” akan dihapus dari jadwal.")
            .setPositiveButton("Hapus") { _, _ ->
                data.removeAll { it.id == l.id }
                Store.saveLessons(requireContext(), data)
                Store.addTomb(requireContext(), "lessons", l.id)
                Sync.scheduleSync(requireContext())
                refresh()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun pickTime(current: String, onPicked: (String) -> Unit) {
        TimePickerDialog(requireContext(), { _, hh, mm -> onPicked("%02d:%02d".format(hh, mm)) },
            current.substringBefore(":").toInt(), current.substringAfter(":").toInt(), true).show()
    }

    private class GRow(val v: View, var start: String, var end: String, val lessonId: Long?, var removed: Boolean = false)
    private class BRow(val v: View, val name: EditText, val brkId: Long?, var s: String, var e: String, var removed: Boolean = false)

    /** Ubah semua jadwal dan istirahat pada satu hari sekaligus dalam satu dialog. */
    private fun showGroup(day0: Int) {
        if (blocked()) return
        val ctx = requireContext()
        val v = LayoutInflater.from(ctx).inflate(R.layout.dialog_lesson, null)
        val spDay = v.findViewById<Spinner>(R.id.spDay)
        val rowsBox = v.findViewById<LinearLayout>(R.id.rows)
        val btnAdd = v.findViewById<Button>(R.id.btnAddRow)
        val brBox = v.findViewById<LinearLayout>(R.id.breaks)
        val btnAddBr = v.findViewById<Button>(R.id.btnAddBreak)
        val cfg = SchedStore.get(ctx)
        val day0Name = dayName(day0)
        val rows = mutableListOf<GRow>()
        val brs = mutableListOf<BRow>()
        spDay.setSelection(DAY_ORDER.indexOf(day0).coerceAtLeast(0))
        fun curDay() = DAY_ORDER[spDay.selectedItemPosition]
        v.findViewById<View>(R.id.tvBrHead).visibility = View.VISIBLE
        brBox.visibility = View.VISIBLE
        btnAddBr.visibility = View.VISIBLE

        fun addRow(init: Lesson?, defStart: String) {
            val rv = LayoutInflater.from(ctx).inflate(R.layout.item_lesson_row, rowsBox, false)
            val r = GRow(rv, init?.start ?: defStart, init?.end ?: endAfterJp(cfg, curDay(), defStart, 2), init?.id)
            val etJp = rv.findViewById<EditText>(R.id.etJp)
            val btnStart = rv.findViewById<Button>(R.id.btnStart)
            val btnEnd = rv.findViewById<Button>(R.id.btnEnd)
            rv.findViewById<TextView>(R.id.tvNo).text = "Mapel ${rows.size + 1}"
            rv.findViewById<TextView>(R.id.tvDel).apply {
                visibility = View.VISIBLE
                setOnClickListener { r.removed = true; rv.visibility = View.GONE }
            }
            init?.let {
                rv.findViewById<EditText>(R.id.etSubject).setText(it.subject)
                rv.findViewById<EditText>(R.id.etRoom).setText(it.room)
                if (it.jp > 0) etJp.setText(it.jp.toString())
            }
            fun show() { btnStart.text = "Mulai ${r.start}"; btnEnd.text = "Selesai ${r.end}" }
            fun jp() = etJp.text.toString().toIntOrNull() ?: 0
            fun autoEnd() { val n = jp(); if (n > 0) { r.end = endAfterJp(cfg, curDay(), r.start, n); show() } }
            show()
            btnStart.setOnClickListener { pickTime(r.start) { r.start = it; autoEnd(); show() } }
            btnEnd.setOnClickListener { pickTime(r.end) { r.end = it; show() } }
            // jam selesai hanya dihitung ulang bila JP DIUBAH pengguna (bukan saat mengisi data awal)
            etJp.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { if (etJp.hasFocus()) autoEnd() }
            })
            rows.add(r)
            rowsBox.addView(rv)
        }

        fun addBreak(b: Brk?) {
            val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(8)) }
            val name = EditText(ctx).apply { hint = "Nama istirahat"; setText(b?.n ?: "Istirahat"); setSingleLine(true) }
            val r = BRow(box, name, b?.id, b?.s ?: "09:30", b?.e ?: "10:00")
            val bs = Button(ctx); val be = Button(ctx)
            fun show() { bs.text = "Mulai ${r.s}"; be.text = "Selesai ${r.e}" }
            show()
            bs.setOnClickListener { pickTime(r.s) { r.s = it; show() } }
            be.setOnClickListener { pickTime(r.e) { r.e = it; show() } }
            val times = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            times.addView(bs, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            times.addView(be, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val foot = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            val note = TextView(ctx).apply {
                textSize = 12f; alpha = 0.7f
                text = if (b == null) "Khusus hari ini" else "Berlaku: " + (if (b.days.isEmpty()) "semua hari" else b.days.joinToString(", ") { it.take(3) }) + " (perubahan ikut semua hari itu)"
            }
            val del = TextView(ctx).apply {
                text = "Hapus dari hari ini"; textSize = 12f; setPadding(dp(6), dp(6), dp(6), dp(6))
                setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.danger)); setTypeface(typeface, android.graphics.Typeface.BOLD)
                setOnClickListener { r.removed = true; box.visibility = View.GONE }
            }
            foot.addView(note, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            foot.addView(del)
            box.addView(name); box.addView(times); box.addView(foot)
            brs.add(r)
            brBox.addView(box)
        }

        v.findViewById<TextView>(R.id.tvJpInfo).text = "1 JP = " + DAY_ORDER.joinToString(", ") { dayName(it).take(3) + " " + jpLen(cfg, it) } + " menit. Atur di menu ⋮ → Pengaturan jadwal. Istirahat tidak dihitung JP."
        data.filter { it.day == day0 }.sortedBy { toMin(it.start) }.forEach { addRow(it, it.start) }
        cfg.br.filter { it.days.isEmpty() || day0Name in it.days }.sortedBy { toMin(it.s) }.forEach { addBreak(it) }
        btnAdd.setOnClickListener {
            addRow(null, rows.lastOrNull { !it.removed }?.end ?: "07:00")
            rows.last().v.findViewById<EditText>(R.id.etSubject).requestFocus()
        }
        btnAddBr.setOnClickListener { addBreak(null) }
        var firstSel = true
        spDay.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (firstSel) { firstSel = false; return }
                rows.filter { !it.removed }.forEach { r ->
                    val n = r.v.findViewById<EditText>(R.id.etJp).text.toString().toIntOrNull() ?: 0
                    if (n > 0) {
                        r.end = endAfterJp(cfg, curDay(), r.start, n)
                        r.v.findViewById<Button>(R.id.btnEnd).text = "Selesai ${r.end}"
                    }
                }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        AlertDialog.Builder(ctx)
            .setTitle("Jadwal hari $day0Name")
            .setView(v)
            .setPositiveButton("Simpan") { _, _ ->
                val now = System.currentTimeMillis()
                val nd = curDay()
                val list = Store.lessons(ctx)   // muat ulang agar tidak menimpa perubahan sinkron yang masuk saat dialog terbuka
                var changed = false
                rows.forEachIndexed { idx, r ->
                    val subject = r.v.findViewById<EditText>(R.id.etSubject).text.toString().trim()
                    val ex = r.lessonId?.let { id -> list.firstOrNull { it.id == id } }
                    if (r.removed) {
                        if (ex != null) { list.removeAll { it.id == ex.id }; Store.addTomb(ctx, "lessons", ex.id); changed = true }
                        return@forEachIndexed
                    }
                    if (subject.isEmpty()) return@forEachIndexed
                    val l = ex ?: Lesson(now + idx, 0, "", r.start, r.end, "")
                    l.day = nd
                    l.subject = subject
                    l.room = r.v.findViewById<EditText>(R.id.etRoom).text.toString().trim()
                    l.jp = (r.v.findViewById<EditText>(R.id.etJp).text.toString().toIntOrNull() ?: 0).coerceIn(0, 20)
                    l.start = r.start
                    l.end = r.end
                    l.u = now
                    if (ex == null) list.add(l)
                    changed = true
                }
                var cfgChanged = false
                var bad = false
                val cfg2 = SchedStore.get(ctx)
                brs.forEachIndexed { idx, br ->
                    val nm = br.name.text.toString().trim().ifEmpty { "Istirahat" }
                    val b = br.brkId?.let { id -> cfg2.br.firstOrNull { it.id == id } }
                    if (br.removed) {
                        if (b != null) {
                            if (b.days.isEmpty()) b.days = DAY_NAMES.filter { it != day0Name }.toMutableList() else b.days.remove(day0Name)
                            if (b.days.isEmpty()) cfg2.br.remove(b)
                            cfgChanged = true
                        }
                        return@forEachIndexed
                    }
                    if (toMin(br.s) >= toMin(br.e)) { bad = true; return@forEachIndexed }
                    if (b == null) {
                        if (br.brkId == null) { cfg2.br.add(Brk(now + 1000L + idx, br.s, br.e, nm, mutableListOf(dayName(nd)))); cfgChanged = true }
                    } else if (b.s != br.s || b.e != br.e || b.n != nm) {
                        b.s = br.s; b.e = br.e; b.n = nm; cfgChanged = true
                    }
                }
                if (cfgChanged) { cfg2.u = now; SchedStore.save(ctx, cfg2) }
                if (changed) Store.saveLessons(ctx, list)
                if (changed || cfgChanged) { Sync.scheduleSync(ctx); refresh() }
                if (bad) Toast.makeText(ctx, "Istirahat dengan jam selesai sebelum jam mulai tidak disimpan.", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private class RowUi(val v: View, var start: String, var end: String)

    private fun showDialog(existing: Lesson?) {
        if (blocked()) return
        val ctx = requireContext()
        val v = LayoutInflater.from(ctx).inflate(R.layout.dialog_lesson, null)
        val spDay = v.findViewById<Spinner>(R.id.spDay)
        val rowsBox = v.findViewById<LinearLayout>(R.id.rows)
        val btnAdd = v.findViewById<Button>(R.id.btnAddRow)
        val rows = mutableListOf<RowUi>()
        val cfg = SchedStore.get(ctx)
        existing?.let { spDay.setSelection(DAY_ORDER.indexOf(it.day).coerceAtLeast(0)) }
        fun curDay() = DAY_ORDER[spDay.selectedItemPosition]

        fun pick(current: String, onPicked: (String) -> Unit) {
            TimePickerDialog(ctx, { _, hh, mm -> onPicked("%02d:%02d".format(hh, mm)) },
                current.substringBefore(":").toInt(), current.substringAfter(":").toInt(), true).show()
        }

        fun addRow(init: Lesson?, defStart: String) {
            val rv = LayoutInflater.from(ctx).inflate(R.layout.item_lesson_row, rowsBox, false)
            val r = RowUi(rv, init?.start ?: defStart, init?.end ?: endAfterJp(cfg, curDay(), defStart, 2))
            val etJp = rv.findViewById<EditText>(R.id.etJp)
            val btnStart = rv.findViewById<Button>(R.id.btnStart)
            val btnEnd = rv.findViewById<Button>(R.id.btnEnd)
            rv.findViewById<TextView>(R.id.tvNo).apply {
                text = "Mapel ${rows.size + 1}"
                visibility = if (existing == null) View.VISIBLE else View.GONE
            }
            init?.let {
                rv.findViewById<EditText>(R.id.etSubject).setText(it.subject)
                rv.findViewById<EditText>(R.id.etRoom).setText(it.room)
                if (it.jp > 0) etJp.setText(it.jp.toString())
            }
            fun show() { btnStart.text = "Mulai ${r.start}"; btnEnd.text = "Selesai ${r.end}" }
            fun jp() = etJp.text.toString().toIntOrNull() ?: 0
            fun autoEnd() { val n = jp(); if (n > 0) { r.end = endAfterJp(cfg, curDay(), r.start, n); show() } }
            show()
            btnStart.setOnClickListener { pick(r.start) { r.start = it; autoEnd(); show() } }
            btnEnd.setOnClickListener { pick(r.end) { r.end = it; show() } }
            etJp.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { autoEnd() }
            })
            rows.add(r)
            rowsBox.addView(rv)
        }

        v.findViewById<TextView>(R.id.tvJpInfo).text = "1 JP = " + DAY_ORDER.joinToString(", ") { dayName(it).take(3) + " " + jpLen(cfg, it) } + " menit. Atur di menu ⋮ → Pengaturan jadwal. Istirahat tidak dihitung JP."
        addRow(existing, "07:00")
        if (existing != null) btnAdd.visibility = View.GONE
        btnAdd.setOnClickListener {
            addRow(null, rows.lastOrNull()?.end ?: "07:00")
            rows.last().v.findViewById<EditText>(R.id.etSubject).requestFocus()
        }
        // ganti hari: durasi jam pelajaran ikut menyesuaikan (Jumat 30 menit)
        var firstSel = true
        spDay.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (firstSel) { firstSel = false; return }
                rows.forEach { r ->
                    val n = r.v.findViewById<EditText>(R.id.etJp).text.toString().toIntOrNull() ?: 0
                    if (n > 0) {
                        r.end = endAfterJp(cfg, curDay(), r.start, n)
                        r.v.findViewById<Button>(R.id.btnEnd).text = "Selesai ${r.end}"
                    }
                }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        AlertDialog.Builder(ctx)
            .setTitle(if (existing == null) "Jadwal baru" else "Ubah jadwal")
            .setView(v)
            .setPositiveButton("Simpan") { _, _ ->
                val now = System.currentTimeMillis()
                var made = 0
                rows.forEachIndexed { idx, r ->
                    val subject = r.v.findViewById<EditText>(R.id.etSubject).text.toString().trim()
                    if (subject.isEmpty()) return@forEachIndexed
                    val l = existing ?: Lesson(now + idx, 0, "", r.start, r.end, "")
                    l.day = curDay()
                    l.subject = subject
                    l.room = r.v.findViewById<EditText>(R.id.etRoom).text.toString().trim()
                    l.jp = (r.v.findViewById<EditText>(R.id.etJp).text.toString().toIntOrNull() ?: 0).coerceIn(0, 20)
                    l.start = r.start
                    l.end = r.end
                    l.u = now
                    if (existing == null) data.add(l)
                    made++
                }
                if (made == 0) return@setPositiveButton
                Store.saveLessons(ctx, data)
                Sync.scheduleSync(ctx)
                refresh()
                if (existing == null && made > 1) Toast.makeText(ctx, "$made mapel ditambahkan", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}
