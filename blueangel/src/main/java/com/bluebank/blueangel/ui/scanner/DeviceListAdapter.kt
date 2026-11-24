package com.bluebank.blueangel.ui.scanner

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bluebank.blueangel.ble.DiscoveredDevice
import com.bluebank.blueangel.databinding.ItemDeviceBinding

class DeviceListAdapter(
    private val onClick: (DiscoveredDevice) -> Unit,
) : ListAdapter<DiscoveredDevice, DeviceListAdapter.VH>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemDeviceBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(getItem(position))

    inner class VH(private val binding: ItemDeviceBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(item: DiscoveredDevice) {
            binding.deviceName.text = item.name ?: "未知设备"
            binding.deviceAddress.text = item.device.address
            binding.deviceRssi.text = "${signalLabel(item.rssi)}\n${item.rssi} dBm"
            binding.root.setOnClickListener { onClick(item) }
        }
    }

    companion object {
        fun signalLabel(rssi: Int): String = when {
            rssi >= -60 -> "信号强"
            rssi >= -80 -> "信号中"
            else -> "信号弱"
        }

        private val DIFF = object : DiffUtil.ItemCallback<DiscoveredDevice>() {
            override fun areItemsTheSame(a: DiscoveredDevice, b: DiscoveredDevice) =
                a.device.address == b.device.address
            override fun areContentsTheSame(a: DiscoveredDevice, b: DiscoveredDevice) = a == b
        }
    }
}
