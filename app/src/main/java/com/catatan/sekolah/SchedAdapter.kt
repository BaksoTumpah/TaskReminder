package com.catatan.sekolah

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView

/** Isi daftar jadwal yang dikelompokkan per hari: judul hari, potongan pelajaran, dan baris istirahat. */
sealed class SItem {
    class Head(val day: Int, val n: Int) : SItem()
    class Seg(val l: Lesson, val idx: Int, val segs: List<Pair<Int, Int>>) : SItem()
    class Rest(val b: Brk, val day: Int) : SItem()
}

class SchedAdapter(
    var items: List<SItem>,
    private val bind: (View, SItem) -> Unit,
    private val onClick: (SItem) -> Unit,
    private val onLong: (SItem) -> Unit
) : RecyclerView.Adapter<SchedAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v)

    override fun getItemViewType(position: Int) = if (items[position] is SItem.Head) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val layout = if (viewType == 0) R.layout.item_day_header else R.layout.item_row
        return VH(LayoutInflater.from(parent.context).inflate(layout, parent, false))
    }

    override fun getItemCount() = items.size

    @SuppressLint("ClickableViewAccessibility")
    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        bind(holder.itemView, item)
        holder.itemView.setOnClickListener { onClick(item) }
        if (item is SItem.Head) {
            holder.itemView.setOnLongClickListener(null)
            holder.itemView.setOnTouchListener(null)
            return
        }
        holder.itemView.setOnLongClickListener { onLong(item); true }
        // efek tekan ala iOS: mengecil sebentar lalu memantul kembali
        holder.itemView.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(110).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(320)
                        .setInterpolator(android.view.animation.OvershootInterpolator(2.2f)).start()
            }
            false
        }
    }
}
