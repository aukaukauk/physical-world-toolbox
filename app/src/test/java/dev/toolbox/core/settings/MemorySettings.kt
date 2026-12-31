package dev.toolbox.core.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 只放在内存里的应用设置。 */
class MemoryAppSettings(
    onboarded: Boolean = true,
    preferences: AppPreferences = AppPreferences(),
) : AppSettings {
    override var onboarded: Boolean = onboarded
        private set

    private val state = MutableStateFlow(preferences)
    override val preferences: StateFlow<AppPreferences> = state.asStateFlow()

    override fun markOnboarded() {
        onboarded = true
    }

    override fun update(change: (AppPreferences) -> AppPreferences) {
        state.value = change(state.value)
    }
}

/** 只放在内存里的工具选项。 */
class MemoryToolOptions(private val values: MutableMap<String, String> = mutableMapOf()) : ToolOptions {
    override fun read(key: String): String? = values[key]

    override fun write(key: String, value: String) {
        values[key] = value
    }
}
