package cn.sarom.opencode.acp.ui

import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.content.ContentFactory

class OpenCodeToolWindowFactory : ToolWindowFactory {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = OpenCodeToolWindowPanel(project)
        val content = ContentFactory.getInstance().createContent(panel, "", false)
        toolWindow.contentManager.addContent(content)
        
        // Add settings action to title bar
        val actionManager = com.intellij.openapi.actionSystem.ActionManager.getInstance()
        val settingsAction = actionManager.getAction("cn.sarom.opencode.acp.Settings")
        if (settingsAction != null) {
            val group = DefaultActionGroup()
            group.add(settingsAction)
            toolWindow.setAdditionalGearActions(group)
        }
    }
}
