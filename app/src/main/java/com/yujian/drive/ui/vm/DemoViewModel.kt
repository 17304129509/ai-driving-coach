package com.yujian.drive.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.drive.data.AppContainer

class DemoViewModel(private val container: AppContainer) : ViewModel() {
    fun start(scenarioId: String): Boolean = container.demoRunner.start(scenarioId)

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { DemoViewModel(container) }
        }
    }
}
