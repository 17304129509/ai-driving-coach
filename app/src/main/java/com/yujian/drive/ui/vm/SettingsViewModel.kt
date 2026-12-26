package com.yujian.drive.ui.vm

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.drive.data.AppContainer

/**
 * Compatibility name for the pre-iteration settings view model.
 *
 * The old [com.yujian.drive.ui.screens.settings.SettingsScreen] page has been
 * removed; the "我的" page now uses [ProfileScreen] and [ProfileViewModel]. This
 * subclass only keeps old imports/factories compiling and shares the exact same
 * state and operations, including profile/session guards.
 */
@Deprecated("Use ProfileViewModel / ProfileScreen.")
class SettingsViewModel(container: AppContainer) : ProfileViewModel(container) {
    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { SettingsViewModel(container) }
        }
    }
}
