package com.bluebank.blueangel.ui.data

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.TextView
import androidx.appcompat.widget.ListPopupWindow
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.bluebank.blueangel.R
import com.bluebank.blueangel.live.LiveStreamKind

/** Styled dropdown list for the live sensor type selector. */
class LiveKindPopup(
    anchor: View,
    private val selected: LiveStreamKind,
    private val onDismissed: () -> Unit,
    private val onSelected: (LiveStreamKind) -> Unit,
) {
    private val context = anchor.context
    private val popup = ListPopupWindow(context)
    private val kinds = LiveStreamKind.values()

    init {
        val density = context.resources.displayMetrics.density
        popup.anchorView = anchor
        popup.width = anchor.width.takeIf { it > 0 } ?: (280 * density).toInt()
        popup.height = ListPopupWindow.WRAP_CONTENT
        popup.isModal = true
        popup.inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        popup.setBackgroundDrawable(ContextCompat.getDrawable(context, R.drawable.bg_popup))
        popup.verticalOffset = (4 * density).toInt()
        popup.setAdapter(KindAdapter())
        popup.setOnItemClickListener { _, _, position, _ ->
            onSelected(kinds[position])
            popup.dismiss()
        }
        popup.setOnDismissListener { onDismissed() }
    }

    fun show() {
        popup.show()
    }

    fun dismiss() = popup.dismiss()

    private inner class KindAdapter : BaseAdapter() {
        override fun getCount(): Int = kinds.size
        override fun getItem(position: Int): LiveStreamKind = kinds[position]
        override fun getItemId(position: Int): Long = kinds[position].ordinal.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val view = convertView ?: LayoutInflater.from(context)
                .inflate(R.layout.item_live_kind, parent, false)
            val kind = kinds[position]
            view.findViewById<TextView>(R.id.kind_title).text = kind.label
            view.findViewById<TextView>(R.id.kind_subtitle).text = subtitle(kind)
            view.findViewById<ImageView>(R.id.kind_check).isVisible = kind == selected
            return view
        }
    }

    private fun subtitle(kind: LiveStreamKind): String = when (kind) {
        LiveStreamKind.CAP -> "接近感应原始数据"
        LiveStreamKind.ACC -> "三轴加速度 · mg"
        LiveStreamKind.GYR -> "三轴角速度 · mdps"
        LiveStreamKind.SLS1 -> "SLS 1 · 14 通道光谱"
        LiveStreamKind.SLS2 -> "SLS 2 · 14 通道光谱"
        LiveStreamKind.UV -> "UVA / UVB / 温度"
    }
}
