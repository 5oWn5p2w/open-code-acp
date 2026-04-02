package cn.sarom.opencode.acp

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage

@Service
@State(
    name = "OpenCodeAcpSettings",
    storages = [Storage("OpenCodeAcp.xml")]
)
class SettingsState : PersistentStateComponent<SettingsState> {
    var openCodePath: String = ""
    var filterFreeModelsOnly: Boolean = false

    override fun getState(): SettingsState = this

    override fun loadState(state: SettingsState) {
        openCodePath = state.openCodePath
        filterFreeModelsOnly = state.filterFreeModelsOnly
    }

    fun getExecutableCommand(): List<String> {
        return if (openCodePath.isBlank()) {
            listOf("opencode")
        } else {
            listOf(openCodePath)
        }
    }

    companion object {
        fun getInstance(): SettingsState {
            return com.intellij.openapi.application.ApplicationManager.getApplication().getService(SettingsState::class.java)
        }
    }
}
