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

    private lateinit var adapter: RowAdapter<Lesson>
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
        adapter = RowAdapter(emptyList(), ::bindRow, { if (it.id < 0) openSettings() else showDialog(it) }, { if (it.id >= 0) confirmDelete(it) })
        rv.adapter = adapter
        view.findViewById<FloatingActionButton>(R.id.fab).setOnClickListener { showDialog(null) }
        refresh()
    }

    private fun refresh() {
        data = Store.lessons(requireContext())
        val prevCount = adapter.itemCount
        val cfg = SchedStore.get(requireContext())
        val rows = data.toMutableList()
        // baris istirahat (id negatif) disisipkan di hari yang punya pelajaran
        for (d in DAY_ORDER) {
            if (data.none { it.day == d }) continue
            for (b in cfg.br) {
                if (b.days.isNotEmpty() && dayName(d) !in b.days) continue
                rows.add(Lesson(-(b.id % 1_000_000_000L) - d, d, b.n.ifEmpty { "Istirahat" }, b.s, b.e, "", 0, 0))
            }
        }
        adapter.items = rows.sortedWith(compareBy({ DAY_ORDER.indexOf(it.day) }, { it.start }))
        val wasEmpty = prevCount == 0
        adapter.notifyDataSetChanged()
        if (wasEmpty && data.isNotEmpty()) {
            view?.findViewById<RecyclerView>(R.id.list)?.scheduleLayoutAnimation()
        }
        empty.visibility = if (data.isEmpty()) View.VISIBLE else View.GONE
        view?.findViewById<FloatingActionButton>(R.id.fab)?.let {
            if (Sync.readOnly(requireContext())) it.hide() else it.show()
        }
    }

    private fun bindRow(v: View, l: Lesson) {
        v.findViewById<View>(R.id.check).visibility = View.GONE
        if (l.id < 0) {   // baris istirahat: ketuk untuk membuka pengaturan
            v.findViewById<View>(R.id.delete).visibility = View.GONE
            v.findViewById<TextView>(R.id.title).text = "☕ ${l.subject}"
            v.findViewById<TextView>(R.id.sub).text = "${dayName(l.day)} • ${l.start}–${l.end} • tidak dihitung JP"
            return
        }
        v.findViewById<View>(R.id.delete).visibility = View.VISIBLE
        v.findViewById<View>(R.id.delete).setOnClickListener { confirmDelete(l) }
        v.findViewById<TextView>(R.id.title).text = l.subject
        val room = if (l.room.isNotBlank()) " • ${l.room}" else ""
        v.findViewById<TextView>(R.id.sub).text =
            "${dayName(l.day)} • ${l.start}–${l.end}$room" + lessonInfo(SchedStore.get(requireContext()), l)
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
