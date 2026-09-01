package com.bluebank.blueangel.ui.log

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bluebank.blueangel.data.db.LogEntryEntity
import com.bluebank.blueangel.databinding.ItemLogBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LogAdapter : ListAdapter<LogEntryEntity, LogAdapter.VH>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemLogBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(getItem(position))

    class VH(private val binding: ItemLogBinding) : RecyclerView.ViewHolder(binding.root) {
        private val dateFormat = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())

        fun bind(item: LogEntryEntity) {
            binding.logTime.text = dateFormat.format(Date(item.timestamp))
            binding.logCategory.text = "${item.category}/${item.level}"
            binding.logMessage.text = item.message
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<LogEntryEntity>() {
            override fun areItemsTheSame(oldItem: LogEntryEntity, newItem: LogEntryEntity) =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: LogEntryEntity, newItem: LogEntryEntity) =
                oldItem == newItem
        }
    }
}
