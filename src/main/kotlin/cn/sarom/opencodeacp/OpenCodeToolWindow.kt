package cn.sarom.opencodeacp

import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.JBColor
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.ContentFactory
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.awt.*
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import javax.swing.*
import javax.swing.text.*
import java.time.LocalTime
import java.time.format.DateTimeFormatter

class UpwardComboBox<E> : JComboBox<E>() {
    init {
        putClientProperty("JComboBox.isPopDown", java.lang.Boolean.FALSE)
    }
}

class OpenCodeToolWindowFactory : ToolWindowFactory {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = OpenCodeChatPanel(project)
        val content = ContentFactory.getInstance().createContent(panel, "", false)
        toolWindow.contentManager.addContent(content)
    }
}

class OpenCodeChatPanel(private val project: Project) : JPanel(BorderLayout()) {
    
    private val chatPane = JTextPane().apply {
        isEditable = false
        font = Font("Monospaced", Font.PLAIN, 13)
        background = JBColor.background()
        margin = JBUI.insets(12)
    }
    
    private val scrollPane = JBScrollPane(chatPane).apply {
        border = BorderFactory.createLineBorder(JBColor.border())
    }
    
    private val inputArea = JTextArea().apply {
        lineWrap = true
        wrapStyleWord = true
        font = Font("Monospaced", Font.PLAIN, 13)
        rows = 3
        border = JBUI.Borders.empty(8)
    }
    
    private val sendButton = JButton(OpenCodeBundle.message("opencode.button.send")).apply {
        addActionListener { sendMessage() }
        preferredSize = Dimension(80, 30)
    }
    
    private val newSessionButton = JButton(OpenCodeBundle.message("opencode.button.new.session")).apply {
        addActionListener { createNewSession() }
    }
    
    private val modelCombo = UpwardComboBox<String>().apply {
        addItem(OpenCodeBundle.message("opencode.combo.select.model"))
    }
    
    private val agentCombo = UpwardComboBox<String>().apply {
        addItem("build")
        addItem("plan")
        preferredSize = Dimension(80, 30)
    }
    
    private val statusLabel = JLabel(OpenCodeBundle.message("opencode.status.not.connected")).apply {
        foreground = JBColor.GRAY
    }
    
    private var currentClient: OpenCodeClient? = null
    private var currentSessionId: String? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val availableModels = mutableListOf<String>()
    private var isAssistantStreaming = false
    private var currentStreamingType: String? = null
    private var isThinking = false
    
    // Text styles
    private val userStyle: Style
    private val assistantStyle: Style
    private val systemStyle: Style
    private val errorStyle: Style
    private val toolStyle: Style
    private val resultStyle: Style
    private val timestampStyle: Style
    private val normalStyle: Style
    
    init {
        preferredSize = Dimension(600, 500)
        
        // Setup styles
        val docStyle = chatPane.addStyle("doc", null)
        StyleConstants.setFontFamily(docStyle, "Monospaced")
        StyleConstants.setFontSize(docStyle, 13)
        
        userStyle = chatPane.addStyle("user", docStyle)
        StyleConstants.setForeground(userStyle, JBColor(0x0066CC, 0x4DA6FF))
        StyleConstants.setBold(userStyle, true)
        
        assistantStyle = chatPane.addStyle("assistant", docStyle)
        StyleConstants.setForeground(assistantStyle, JBColor.foreground())
        
        systemStyle = chatPane.addStyle("system", docStyle)
        StyleConstants.setForeground(systemStyle, JBColor(0x888888, 0x888888))
        StyleConstants.setItalic(systemStyle, true)
        
        errorStyle = chatPane.addStyle("error", docStyle)
        StyleConstants.setForeground(errorStyle, JBColor(0xCC0000, 0xFF4444))
        
        toolStyle = chatPane.addStyle("tool", docStyle)
        StyleConstants.setForeground(toolStyle, JBColor(0x996600, 0xFFAA00))
        StyleConstants.setBold(toolStyle, true)
        
        resultStyle = chatPane.addStyle("result", docStyle)
        StyleConstants.setForeground(resultStyle, JBColor(0x009900, 0x00CC00))
        StyleConstants.setFontFamily(resultStyle, "Monospaced")
        
        timestampStyle = chatPane.addStyle("timestamp", docStyle)
        StyleConstants.setForeground(timestampStyle, JBColor(0x999999, 0x666666))
        StyleConstants.setFontSize(timestampStyle, 11)
        
        normalStyle = chatPane.addStyle("normal", docStyle)
        
        // Top panel
        val topPanel = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(8)
            
            val leftPanel = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
                isOpaque = false
                add(newSessionButton)
                add(statusLabel)
            }
            
            add(leftPanel, BorderLayout.WEST)
        }
        
        // Model selector above input
        val modelPanel = JPanel(BorderLayout()).apply {
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, JBColor.border()),
                JBUI.Borders.empty(4, 8, 4, 8)
            )
            add(JLabel(OpenCodeBundle.message("opencode.label.model")), BorderLayout.WEST)
            add(modelCombo, BorderLayout.CENTER)
        }
        
        // Input area with agent and send button below
        val inputPanel = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(8)
            
            // Text area in center
            val textAreaWrapper = JPanel(BorderLayout()).apply {
                add(JScrollPane(inputArea).apply {
                    border = BorderFactory.createLineBorder(JBColor.border())
                }, BorderLayout.CENTER)
            }
            
            // Bottom row with agent combo and send button
            val bottomRow = JPanel(BorderLayout()).apply {
                border = JBUI.Borders.empty(8, 0, 0, 0)
                
                val agentWrapper = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
                    add(JLabel(OpenCodeBundle.message("opencode.label.agent")))
                    add(agentCombo)
                }
                
                add(agentWrapper, BorderLayout.WEST)
                add(sendButton, BorderLayout.EAST)
            }
            
            add(textAreaWrapper, BorderLayout.CENTER)
            add(bottomRow, BorderLayout.SOUTH)
        }
        
        // Bottom container
        val bottomContainer = JPanel(BorderLayout()).apply {
            add(modelPanel, BorderLayout.NORTH)
            add(inputPanel, BorderLayout.CENTER)
        }
        
        add(topPanel, BorderLayout.NORTH)
        add(scrollPane, BorderLayout.CENTER)
        add(bottomContainer, BorderLayout.SOUTH)
        
        inputArea.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER && !e.isShiftDown) {
                    e.consume()
                    sendMessage()
                }
            }
        })
        
        appendStyledMessage("System", OpenCodeBundle.message("opencode.welcome.title") + " " + OpenCodeBundle.message("opencode.welcome.subtitle") + ". " + OpenCodeBundle.message("opencode.welcome.click.start") + "\n")
        appendStyledMessage("System", OpenCodeBundle.message("opencode.message.hint") + "\n")
    }
    
    private fun getTimeString(): String {
        return DateTimeFormatter.ofPattern("HH:mm:ss").format(LocalTime.now())
    }
    
    private fun appendStyledMessage(role: String, text: String) {
        SwingUtilities.invokeLater {
            val time = getTimeString()
            val doc = chatPane.document
            
            try {
                doc.insertString(doc.length, "[$time] ", timestampStyle)
                when (role) {
                    "You" -> {
                        doc.insertString(doc.length, "You:\n", userStyle)
                        doc.insertString(doc.length, "$text\n\n", normalStyle)
                    }
                    "OpenCode" -> {
                        doc.insertString(doc.length, "OpenCode:\n", assistantStyle)
                        doc.insertString(doc.length, "$text\n\n", assistantStyle)
                    }
                    "System" -> {
                        doc.insertString(doc.length, "$text\n", systemStyle)
                    }
                    "Error" -> {
                        doc.insertString(doc.length, "Error: ", errorStyle)
                        doc.insertString(doc.length, "$text\n\n", errorStyle)
                    }
                    "Tool" -> {
                        doc.insertString(doc.length, "Using tool: ", toolStyle)
                        doc.insertString(doc.length, "$text\n", toolStyle)
                    }
                    "Result" -> {
                        doc.insertString(doc.length, "Result:\n", assistantStyle)
                        doc.insertString(doc.length, "$text\n", resultStyle)
                    }
                }
                chatPane.caretPosition = doc.length
            } catch (e: BadLocationException) {
                e.printStackTrace()
            }
        }
    }
    
    private fun appendStreamingText(role: String, text: String) {
        val style = when (role) {
            "Result" -> resultStyle
            else -> assistantStyle
        }
        
        SwingUtilities.invokeLater {
            val doc = chatPane.document
            
            try {
                if (!isAssistantStreaming) {
                    val time = getTimeString()
                    doc.insertString(doc.length, "[$time] ", timestampStyle)
                    doc.insertString(doc.length, "OpenCode:\n", assistantStyle)
                    isAssistantStreaming = true
                    currentStreamingType = role
                }
                
                doc.insertString(doc.length, text, style)
                chatPane.caretPosition = doc.length
            } catch (e: BadLocationException) {
                e.printStackTrace()
            }
        }
    }
    
    private fun endStreaming() {
        SwingUtilities.invokeLater {
            val doc = chatPane.document
            try {
                if (isAssistantStreaming) {
                    doc.insertString(doc.length, "\n\n", normalStyle)
                }
            } catch (e: BadLocationException) {
                e.printStackTrace()
            }
            isAssistantStreaming = false
            currentStreamingType = null
        }
    }
    
    private fun createNewSession() {
        currentClient?.stop()
        isAssistantStreaming = false
        currentStreamingType = null
        
        // 清空聊天历史
        chatPane.text = ""
        
        modelCombo.removeAllItems()
        modelCombo.addItem(OpenCodeBundle.message("opencode.combo.select.model"))
        
        appendStyledMessage("System", OpenCodeBundle.message("opencode.message.creating.session") + "\n")
        newSessionButton.isEnabled = false
        statusLabel.text = OpenCodeBundle.message("opencode.status.connecting")
        
        val client = OpenCodeClient(cwd = project.basePath ?: System.getProperty("user.dir"))
        currentClient = client
        
        scope.launch {
            val started = withContext(Dispatchers.IO) {
                client.start()
            }
            
            if (started) {
                val sessionInfo = withContext(Dispatchers.IO) {
                    client.createSession()
                }
                
                if (sessionInfo != null) {
                    currentSessionId = sessionInfo.sessionId
                    statusLabel.text = OpenCodeBundle.message("opencode.status.connected")
                    
                    SwingUtilities.invokeLater {
                        modelCombo.removeAllItems()
                        availableModels.clear()
                        for (model in sessionInfo.availableModels) {
                            modelCombo.addItem(model.name)
                            availableModels.add(model.id)
                        }
                        val currentIndex = availableModels.indexOf(sessionInfo.currentModelId)
                        if (currentIndex >= 0) {
                            modelCombo.selectedIndex = currentIndex
                        }
                    }
                    
                    SwingUtilities.invokeLater {
                        agentCombo.removeAllItems()
                        for (mode in sessionInfo.availableModes) {
                            agentCombo.addItem(mode.name)
                        }
                        val currentModeIndex = sessionInfo.availableModes.indexOfFirst { it.id == sessionInfo.currentModeId }
                        if (currentModeIndex >= 0) {
                            agentCombo.selectedIndex = currentModeIndex
                        }
                    }
                    
                    appendStyledMessage("System", OpenCodeBundle.message("opencode.message.session.started") + "\n")
                    
                    launch {
                        client.events.collect { event ->
                            handleEvent(event)
                        }
                    }
                } else {
                    appendStyledMessage("Error", OpenCodeBundle.message("opencode.message.failed.create.session"))
                    statusLabel.text = OpenCodeBundle.message("opencode.status.error")
                }
            } else {
                appendStyledMessage("Error", OpenCodeBundle.message("opencode.message.failed.connect"))
                statusLabel.text = OpenCodeBundle.message("opencode.status.disconnected")
            }
            newSessionButton.isEnabled = true
        }
    }
    
    private fun handleEvent(event: OpenCodeEvent) {
        when (event.type) {
            "session/update" -> {
                val update = event.properties?.get("update")?.jsonObject ?: return
                val sessionUpdate = update["sessionUpdate"]?.jsonPrimitive?.content
                
                when (sessionUpdate) {
                    "agent_message_chunk" -> {
                        val content = update["content"]?.jsonObject
                        val text = content?.get("text")?.jsonPrimitive?.content ?: ""
                        if (text.isNotEmpty()) {
                            // 如果正在思考，先结束思考提示
                            if (isThinking) {
                                endThinking()
                            }
                            appendStreamingText("OpenCode", text)
                        }
                    }
                    "agent_thought_chunk" -> {
                        // 只显示思考开始提示，不显示具体内容
                        if (!isThinking) {
                            startThinking()
                        }
                    }
                    "tool_call" -> {
                        val title = update["title"]?.jsonPrimitive?.content ?: "Tool"
                        if (isThinking) {
                            endThinking()
                        }
                        endStreaming()
                        appendStyledMessage("Tool", title)
                    }
                    "tool_call_update" -> {
                        val status = update["status"]?.jsonPrimitive?.content
                        val contentArray = update["content"]?.jsonArray
                        if (status == "completed" && contentArray != null) {
                            val firstItem = contentArray.firstOrNull()?.jsonObject
                            val output = firstItem?.get("content")?.jsonObject
                                ?.get("text")?.jsonPrimitive?.content
                            if (output != null && output.isNotEmpty()) {
                                appendStreamingText("Result", output)
                            }
                        }
                    }
                    "response_complete" -> {
                        if (isThinking) {
                            endThinking()
                        }
                        endStreaming()
                    }
                }
            }
        }
    }
    
    private fun startThinking() {
        isThinking = true
        SwingUtilities.invokeLater {
            val doc = chatPane.document
            try {
                val time = getTimeString()
                doc.insertString(doc.length, "[$time] ", timestampStyle)
                doc.insertString(doc.length, "OpenCode: ", assistantStyle)
                doc.insertString(doc.length, "Thinking...\n", assistantStyle)
                chatPane.caretPosition = doc.length
            } catch (e: BadLocationException) {
                e.printStackTrace()
            }
        }
    }
    
    private fun endThinking() {
        isThinking = false
        SwingUtilities.invokeLater {
            val doc = chatPane.document
            try {
                doc.insertString(doc.length, "Done.\n\n", assistantStyle)
                chatPane.caretPosition = doc.length
            } catch (e: BadLocationException) {
                e.printStackTrace()
            }
        }
    }
    
    private fun sendMessage() {
        val message = inputArea.text.trim()
        if (message.isEmpty()) return
        
        val placeholderText = OpenCodeBundle.message("opencode.message.type.placeholder")
        if (message == placeholderText) return
        
        inputArea.text = ""
        appendStyledMessage("You", message)
        
        val client = currentClient
        val sessionId = currentSessionId
        
        if (client == null || sessionId == null) {
            appendStyledMessage("Error", OpenCodeBundle.message("opencode.message.no.session"))
            return
        }
        
        isAssistantStreaming = false
        sendButton.isEnabled = false
        
        scope.launch {
            val parts = listOf(PromptPart.Text(message))
            withContext(Dispatchers.IO) {
                client.sendPrompt(sessionId, parts)
            }
            sendButton.isEnabled = true
        }
    }
}

class ShowOpenCodeToolWindow : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow("OpenCode")
        toolWindow?.show()
    }
}
