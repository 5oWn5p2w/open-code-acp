package cn.sarom.opencode.acp.actions

import cn.sarom.opencode.acp.ui.OpenCodeToolWindowPanel
import cn.sarom.opencode.acp.ui.SettingsDialog
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import javax.swing.SwingUtilities

class SettingsAction : AnAction() {
    init {
        templatePresentation.text = "Settings"
        templatePresentation.description = "OpenCode ACP Settings"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val window = com.intellij.openapi.wm.ToolWindowManager.getInstance(project).getToolWindow("OpenCode ACP")
        val component = window?.component ?: return

        val panel = findToolWindowPanel(component)
        SettingsDialog.show(component) {
            panel?.refreshModelList()
        }
    }

    private fun findToolWindowPanel(component: java.awt.Component): OpenCodeToolWindowPanel? {
        if (component is OpenCodeToolWindowPanel) return component
        if (component is java.awt.Container) {
            for (child in component.components) {
                val found = findToolWindowPanel(child)
                if (found != null) return found
            }
        }
        return null
    }
}
