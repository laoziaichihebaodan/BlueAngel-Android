package com.bluebank.blueangel.ui.data

import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bluebank.blueangel.live.LiveColumn
import com.bluebank.blueangel.live.LiveSample
import com.bluebank.blueangel.live.LiveStreamKind
import com.google.android.material.color.MaterialColors

/**
 * Fixed-width live stream table. Header cells and row cells use the same
 * column widths so they stay aligned inside the shared horizontal scroll.
 * Rows are keyed by their session-unique [LiveSample.seq], so appending one
 * sample at the 2000-row cap only removes the first row and inserts the last.
 */
class LiveRowAdapter : ListAdapter<LiveSample, LiveRowAdapter.Holder>(DIFF) {

    private var kind: LiveStreamKind = LiveStreamKind.CAP
    private var columns: List<LiveColumn> = kind.columns

    fun setKind(newKind: LiveStreamKind) {
        if (kind == newKind) return
        kind = newKind
        columns = newKind.columns
        notifyDataSetChanged()
    }

    /** Build the header row cells matching the current kind. */
    fun buildHeader(container: LinearLayout, density: Float) {
        container.removeAllViews()
        val color = MaterialColors.getColor(
            container, com.google.android.material.R.attr.colorOnSurfaceVariant,
        )
        for (column in columns) {
            container.addView(TextView(container.context).apply {
                text = column.title
                layoutParams = LinearLayout.LayoutParams(
                    dp(column.widthDp, density), ViewGroup.LayoutParams.MATCH_PARENT,
                )
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setTextColor(color)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                isSingleLine = true
            })
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val row = LinearLayout(parent.context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(ROW_HEIGHT_DP, resources.displayMetrics.density),
            )
            gravity = Gravity.CENTER_VERTICAL
            val pad = dp(8f, resources.displayMetrics.density)
            setPadding(pad, 0, pad, 0)
        }
        return Holder(row)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position), kind, columns)
    }

    class Holder(private val row: LinearLayout) : RecyclerView.ViewHolder(row) {
        private var boundColumns: List<LiveColumn> = emptyList()

        fun bind(sample: LiveSample, kind: LiveStreamKind, columns: List<LiveColumn>) {
            val cells = sample.cells(kind)
            val density = row.resources.displayMetrics.density
            if (boundColumns != columns) {
                boundColumns = columns
                row.removeAllViews()
                val color = MaterialColors.getColor(
                    row, com.google.android.material.R.attr.colorOnSurface,
                )
                for (column in columns) {
                    row.addView(TextView(row.context).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            dp(column.widthDp, density),
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        gravity = Gravity.CENTER_VERTICAL or Gravity.START
                        setTextColor(color)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        maxLines = 1
                        fontFeatureSettings = "tnum"
                        isSingleLine = true
                    })
                }
            }
            for (i in 0 until row.childCount) {
                (row.getChildAt(i) as TextView).text = cells.getOrElse(i) { "" }
            }
        }
    }

    private companion object {
        const val ROW_HEIGHT_DP = 32f

        fun dp(value: Int, density: Float): Int = (value * density + 0.5f).toInt()
        fun dp(value: Float, density: Float): Int = (value * density + 0.5f).toInt()

        val DIFF = object : DiffUtil.ItemCallback<LiveSample>() {
            override fun areItemsTheSame(a: LiveSample, b: LiveSample) = a.seq == b.seq
            override fun areContentsTheSame(a: LiveSample, b: LiveSample) = a == b
        }
    }
}
