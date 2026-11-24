package com.bluebank.blueangel.ui.data

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bluebank.blueangel.ble.proto.FcbRecord
import com.bluebank.blueangel.data.db.FcbRecordEntity
import com.bluebank.blueangel.databinding.ItemRecordBinding
import com.bluebank.blueangel.ui.Formats

class RecordAdapter(
    private val onClick: (FcbRecordEntity) -> Unit,
) : ListAdapter<FcbRecordEntity, RecordAdapter.Holder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemRecordBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

    inner class Holder(private val binding: ItemRecordBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: FcbRecordEntity) {
            val record = FcbRecord(item.data)
            binding.recordTime.text = recordTitle(record)
            binding.recordSummary.text = buildString {
                append("时长 ${record.sessionDur}s")
                append(" · 佩戴 ${record.wornDuration}s")
                append(" · 步数 ${record.imuSteps}")
                append("\nUVA ${record.uvUvaRaw} · UVB ${record.uvUvbRaw} · ${record.uvTempC}℃")
                if (!record.isValid) append(" · 格式异常")
            }
            binding.root.setOnClickListener { onClick(item) }
        }
    }

    companion object {
        /** Local time, or uptime when the device clock was not set at record time. */
        fun recordTitle(record: FcbRecord): String =
            if (record.isTimeSynced) Formats.dateTime(record.timestamp)
            else "未校时 · 开机 ${Formats.duration(record.timestamp)}"

        private val DIFF = object : DiffUtil.ItemCallback<FcbRecordEntity>() {
            override fun areItemsTheSame(a: FcbRecordEntity, b: FcbRecordEntity) = a.id == b.id

            // Rows are immutable once stored.
            override fun areContentsTheSame(a: FcbRecordEntity, b: FcbRecordEntity) = true
        }
    }
}
