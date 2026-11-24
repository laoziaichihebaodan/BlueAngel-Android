package com.bluebank.blueangel.ui.data

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.core.widget.TextViewCompat
import androidx.lifecycle.lifecycleScope
import com.bluebank.blueangel.R
import com.bluebank.blueangel.ble.proto.FcbRecord
import com.bluebank.blueangel.ble.proto.toHex
import com.bluebank.blueangel.databinding.SheetRecordDetailBinding
import com.bluebank.blueangel.databinding.ViewInfoRowBinding
import com.bluebank.blueangel.dump.FcbDumpManager
import com.bluebank.blueangel.ui.Formats
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Every decoded field of one FCB record, grouped by sensor. */
@AndroidEntryPoint
class RecordDetailSheet : BottomSheetDialogFragment() {

    @Inject lateinit var dumpManager: FcbDumpManager

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = inflater.inflate(R.layout.sheet_record_detail, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = SheetRecordDetailBinding.bind(view)
        val id = requireArguments().getLong(ARG_ID)
        viewLifecycleOwner.lifecycleScope.launch {
            val entity = dumpManager.record(id)
            if (entity == null) {
                dismissAllowingStateLoss()
                return@launch
            }
            val record = FcbRecord(entity.data)
            binding.detailTitle.text = RecordAdapter.recordTitle(record)
            binding.detailSubtitle.text =
                "获取于 ${Formats.dateTime(entity.collectedAt / 1000)}" +
                    (entity.deviceAddress?.let { " · $it" } ?: "")

            val box = binding.detailContainer
            section(box, "概览")
            row(box, "记录时长", "${record.sessionDur} s")
            row(box, "佩戴时长", "${record.wornDuration} s")
            row(box, "佩戴次数", record.wornSessionCtr.toString())
            row(box, "时间戳", record.timestamp.toString())
            row(box, "格式校验", if (record.isValid) "通过" else "异常")

            section(box, "IMU")
            record.imuFields().forEach { (name, value) -> row(box, name, value) }
            section(box, "SLS 1")
            record.slsFields("sls1", record.sls1).forEach { (name, value) -> row(box, name, value) }
            section(box, "SLS 2")
            record.slsFields("sls2", record.sls2).forEach { (name, value) -> row(box, name, value) }
            section(box, "UV")
            record.uvFields().forEach { (name, value) -> row(box, name, value) }

            section(box, "原始数据（${entity.data.size} 字节）")
            box.addView(TextView(requireContext()).apply {
                TextViewCompat.setTextAppearance(
                    this, com.google.android.material.R.style.TextAppearance_Material3_BodySmall,
                )
                typeface = android.graphics.Typeface.MONOSPACE
                text = entity.data.toHex(" ")
                setTextIsSelectable(true)
                val pad = (20 * resources.displayMetrics.density).toInt()
                setPadding(pad, 0, pad, 0)
            })
        }
    }

    private fun section(container: ViewGroup, title: String) {
        container.addView(TextView(requireContext()).apply {
            TextViewCompat.setTextAppearance(this, R.style.TextAppearance_BlueAngel_Section)
            text = title
            val density = resources.displayMetrics.density
            setPadding((20 * density).toInt(), (20 * density).toInt(), (20 * density).toInt(), (4 * density).toInt())
        })
    }

    private fun row(container: ViewGroup, label: String, value: String) {
        val row = ViewInfoRowBinding.inflate(layoutInflater, container, false)
        row.root.minimumHeight = (36 * resources.displayMetrics.density).toInt()
        row.label.text = label
        row.value.text = value.ifEmpty { "—" }
        container.addView(row.root)
    }

    companion object {
        private const val ARG_ID = "record_id"

        fun newInstance(recordId: Long) = RecordDetailSheet().apply {
            arguments = bundleOf(ARG_ID to recordId)
        }
    }
}
