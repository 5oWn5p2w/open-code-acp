package cn.sarom.opencodeacp

import com.intellij.openapi.options.Configurable
import javax.swing.*
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import java.awt.*

class OpenCodeSettingsConfigurable : Configurable {
    private var openCodePathField: TextFieldWithBrowseButton? = null
    
    override fun getDisplayName(): String = "OpenCode ACP"
    
    override fun createComponent(): JComponent {
        val panel = JPanel(GridBagLayout())
        val gbc = GridBagConstraints().apply {
            insets = Insets(5, 5, 5, 5)
            anchor = GridBagConstraints.WEST
        }
        
        // OpenCode Path
        gbc.gridx = 0
        gbc.gridy = 0
        panel.add(JLabel("OpenCode Binary Path:"), gbc)
        
        gbc.gridx = 1
        gbc.fill = GridBagConstraints.HORIZONTAL
        gbc.weightx = 1.0
        openCodePathField = TextFieldWithBrowseButton()
        openCodePathField?.text = OpenCodeSettings.getOpenCodePath()
        panel.add(openCodePathField, gbc)
        
        // Description
        gbc.gridx = 0
        gbc.gridy = 1
        gbc.gridwidth = 2
        panel.add(JLabel("<html><i>The path to the opencode binary. Leave empty to auto-detect.</i></html>").apply {
            foreground = Color.GRAY
        }, gbc)
        
        return panel
    }
    
    override fun isModified(): Boolean {
        return openCodePathField?.text != OpenCodeSettings.getOpenCodePath()
    }
    
    override fun apply() {
        OpenCodeSettings.setOpenCodePath(openCodePathField?.text ?: "")
    }
    
    override fun reset() {
        openCodePathField?.text = OpenCodeSettings.getOpenCodePath()
    }
}

class OpenCodeSettingsState {
    var openCodePath: String = detectDefaultPath()
    
    private fun detectDefaultPath(): String {
        val home = System.getProperty("user.home")
        val candidates = listOf(
            "$home/.opencode/bin/opencode",
            "/usr/local/bin/opencode",
            "opencode"
        )
        return candidates.firstOrNull { path ->
            try {
                val pb = ProcessBuilder(path, "--version")
                pb.redirectError(ProcessBuilder.Redirect.DISCARD)
                pb.redirectOutput(ProcessBuilder.Redirect.DISCARD)
                pb.start().waitFor() == 0
            } catch (e: Exception) {
                false
            }
        } ?: "opencode"
    }
}

object OpenCodeSettings {
    private var state = OpenCodeSettingsState()
    
    fun getOpenCodePath(): String = state.openCodePath
    fun setOpenCodePath(path: String) { state.openCodePath = path }
}
