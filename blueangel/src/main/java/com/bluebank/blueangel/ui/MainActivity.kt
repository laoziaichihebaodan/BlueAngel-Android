package com.bluebank.blueangel.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.ui.setupWithNavController
import com.bluebank.blueangel.R
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.databinding.ActivityMainBinding
import com.bluebank.blueangel.operation.OperationCoordinator
import com.bluebank.blueangel.operation.OperationCoordinator.Operation
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Three tabs, one per feature: 设备 (information), 数据 (FCB dump), 升级 (OTA).
 * The header always shows the live link state so every tab can stay focused
 * on its own job.
 */
@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    @Inject lateinit var connectionManager: ConnectionManager
    @Inject lateinit var operationCoordinator: OperationCoordinator

    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, 0)
            insets
        }

        val navHost = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        val navController = navHost.navController
        binding.bottomNav.setupWithNavController(navController)
        navController.addOnDestinationChangedListener { _, destination, _ ->
            binding.pageTitle.text = destination.label
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    connectionManager.state,
                    operationCoordinator.activeOperation,
                ) { state, operation -> state to operation }.collect { (state, operation) ->
                    renderPill(state, operation)
                }
            }
        }
    }

    private fun renderPill(state: ConnectionManager.State, operation: Operation) {
        val pill = binding.connectionPill
        when {
            operation == Operation.OTA -> {
                pill.text = "升级中"
                pill.applyTone(Tone.WARN)
            }
            operation == Operation.CLEAR -> {
                pill.text = "清空中"
                pill.applyTone(Tone.WARN)
            }
            operation == Operation.DUMP -> {
                pill.text = "传输中"
                pill.applyTone(Tone.WARN)
            }
            operation == Operation.LIVE -> {
                pill.text = "实时流"
                pill.applyTone(Tone.OK)
            }
            operation == Operation.FACTORY -> {
                pill.text = "恢复出厂中"
                pill.applyTone(Tone.WARN)
            }
            state == ConnectionManager.State.READY -> {
                pill.text = "已连接"
                pill.applyTone(Tone.OK)
            }
            state == ConnectionManager.State.CONNECTING -> {
                pill.text = "连接中"
                pill.applyTone(Tone.WARN)
            }
            else -> {
                pill.text = "未连接"
                pill.applyTone(Tone.OFF)
            }
        }
    }
}
