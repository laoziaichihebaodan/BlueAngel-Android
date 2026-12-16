package com.bluebank.blueangel.ui.data

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import com.bluebank.blueangel.R
import com.bluebank.blueangel.databinding.FragmentDataBinding
import com.google.android.material.tabs.TabLayout

/**
 * 数据 tab container: two sub-tabs sharing one screen, FCB records and live
 * sensor stream. Both child fragments are kept alive (show/hide) so switching
 * tabs does not lose buffered live data or the selected FCB record.
 */
class DataFragment : Fragment(R.layout.fragment_data) {

    private var selectedTab = TAB_FCB

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentDataBinding.bind(view)
        selectedTab = savedInstanceState?.getInt(KEY_TAB, TAB_FCB) ?: TAB_FCB

        binding.dataTabs.addTab(binding.dataTabs.newTab().setText("FCB 数据"), TAB_FCB == selectedTab)
        binding.dataTabs.addTab(binding.dataTabs.newTab().setText("实时数据"), TAB_LIVE == selectedTab)
        binding.dataTabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                selectedTab = tab.position
                showTab(tab.position, initial = false)
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) {
                if (tab.position == TAB_FCB) {
                    (childFragmentManager.findFragmentByTag(TAG_FCB) as? FcbDataFragment)?.refreshOnShow()
                }
            }
        })

        showTab(selectedTab, initial = true)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_TAB, selectedTab)
    }

    private fun showTab(position: Int, initial: Boolean) {
        val fm = childFragmentManager
        val tag = if (position == TAB_FCB) TAG_FCB else TAG_LIVE
        val existing = fm.findFragmentByTag(tag)
        val tx = fm.beginTransaction().setReorderingAllowed(true)
        for (other in listOf(TAG_FCB, TAG_LIVE)) {
            if (other != tag) fm.findFragmentByTag(other)?.let { tx.hide(it) }
        }
        if (existing == null) {
            val fragment = if (position == TAB_FCB) FcbDataFragment() else LiveDataFragment()
            tx.add(R.id.data_tab_content, fragment, tag)
        } else {
            tx.show(existing)
        }
        tx.commitAllowingStateLoss()
        if (!initial && position == TAB_FCB) {
            (fm.findFragmentByTag(TAG_FCB) as? FcbDataFragment)?.refreshOnShow()
        }
    }

    private companion object {
        const val TAG_FCB = "data_tab_fcb"
        const val TAG_LIVE = "data_tab_live"
        const val KEY_TAB = "selected_tab"
        const val TAB_FCB = 0
        const val TAB_LIVE = 1
    }
}
