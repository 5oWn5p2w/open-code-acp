package cn.sarom.opencode.acp.ui

import cn.sarom.opencode.acp.AcpClient
import cn.sarom.opencode.acp.Session
import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import java.awt.*
import javax.swing.*

class OpenCodeToolWindowPanel(private val project: Project) : JPanel(BorderLayout()) {
    private val client = AcpClient()
    private var session: Session? = null

    private val customFont: Font = loadCustomFont()

    private fun loadCustomFont(): Font {
        return try {
            val fontStream = javaClass.getResourceAsStream("/fonts/MapleMono-NF-CN-Regular.ttf")
            if (fontStream != null) {
                val font = Font.createFont(Font.TRUETYPE_FONT, fontStream)
                font.deriveFont(Font.PLAIN, 13f)
            } else {
                Font("Microsoft YaHei", Font.PLAIN, 13)
            }
        } catch (e: Exception) {
            Font("Microsoft YaHei", Font.PLAIN, 13)
        }
    }

    private val messageContainer = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        background = UIManager.getColor("Panel.background")
    }
    private val chatScroll = JBScrollPane(messageContainer).apply {
        verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
        horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
        border = JBUI.Borders.empty(8)
    }
    private val inputField = JTextArea().apply {
        lineWrap = true
        wrapStyleWord = true
        rows = 3
        font = customFont.deriveFont(14f)
    }
    private val modelComboBox = JComboBox<String>()
    private val modeComboBox = JComboBox<String>()
    private val statusLabel = JLabel("Not connected")
    private val sendButton = JButton("Send")
    private val connectButton = JButton("New Session")
    private var isInitialized = false

    private var currentThought = StringBuilder()
    private var currentMessage = StringBuilder()
    private var isUpdatingModelComboBox = false
    private var streamingPanel: JPanel? = null
    private var streamingLabel: JLabel? = null
    private var streamingArea: JTextArea? = null

    init {
        setupUI()
        setupListeners()
        connect()
    }

    private fun setupUI() {
        val toolbarPanel = JPanel(BorderLayout()).apply {
            add(connectButton, BorderLayout.WEST)
            add(statusLabel, BorderLayout.EAST)
            border = JBUI.Borders.empty(4)
        }

        val modelPanel = JPanel(BorderLayout()).apply {
            add(JLabel("Model: "), BorderLayout.WEST)
            add(modelComboBox, BorderLayout.CENTER)
            border = JBUI.Borders.empty(4, 8)
        }

        val inputScroll = JBScrollPane(inputField).apply {
            verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
            horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
        }

        val inputPanel = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(0, 8, 8, 8)
            add(inputScroll, BorderLayout.CENTER)
        }

        // Initialize mode combo box - will be populated from opencode response
        modeComboBox.apply {
            // Add a placeholder item that will be replaced when modes are loaded
            addItem("Loading...")
        }

        val modeFilterPanel = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(0, 8, 8, 8)
            add(JLabel("Mode: "), BorderLayout.WEST)
            add(modeComboBox, BorderLayout.CENTER)
            add(sendButton.apply {
                preferredSize = Dimension(80, 30)
            }, BorderLayout.EAST)
        }

        val bottomPanel = JPanel(BorderLayout()).apply {
            add(modelPanel, BorderLayout.NORTH)
            add(inputPanel, BorderLayout.CENTER)
            add(modeFilterPanel, BorderLayout.SOUTH)
        }

        add(toolbarPanel, BorderLayout.NORTH)
        add(chatScroll, BorderLayout.CENTER)
        add(bottomPanel, BorderLayout.SOUTH)
    }

    private fun setupListeners() {
        connectButton.addActionListener {
            if (isInitialized) {
                createNewSession()
            } else {
                connect()
            }
        }

        sendButton.addActionListener {
            sendMessage()
        }

        inputField.addKeyListener(object : java.awt.event.KeyAdapter() {
            override fun keyPressed(e: java.awt.event.KeyEvent) {
                if (e.keyCode == java.awt.event.KeyEvent.VK_ENTER && e.isControlDown) {
                    sendMessage()
                }
            }
        })

        modelComboBox.addActionListener {
            if (!isUpdatingModelComboBox && modelComboBox.itemCount > 0 && modelComboBox.selectedIndex >= 0) {
                val selectedModel = modelComboBox.selectedItem as? String ?: return@addActionListener
                val session = this.session ?: return@addActionListener
                if (session.isActive && selectedModel != session.currentModelId) {
                    session.setModel(selectedModel) { success ->
                        SwingUtilities.invokeLater {
                            if (success) {
                                appendSystemMessage("Model changed to: $selectedModel")
                            }
                        }
                    }
                }
            }
        }

        modeComboBox.addActionListener {
            if (modeComboBox.itemCount > 0 && modeComboBox.selectedIndex >= 0) {
                val selectedModeName = modeComboBox.selectedItem as? String ?: return@addActionListener
                val session = this.session ?: return@addActionListener
                
                // Find the mode ID by name
                val selectedMode = session.availableModes.find { it.name == selectedModeName }
                if (selectedMode != null && selectedMode.id != session.currentModeId) {
                    session.setMode(selectedMode.id) { success ->
                        SwingUtilities.invokeLater {
                            if (success) {
                                appendSystemMessage("Mode changed to: $selectedModeName")
                            }
                        }
                    }
                }
            }
        }
    }

    private fun connect() {
        statusLabel.text = "Connecting..."
        connectButton.isEnabled = false

        try {
            client.start(project.basePath)

            client.addErrorListener { error ->
                SwingUtilities.invokeLater {
                    appendSystemMessage("[Error] $error")
                }
            }

            session = Session(client).apply {
                addMessageListener(object : Session.MessageListener {
                    override fun onThoughtChunk(chunk: String) {
                        SwingUtilities.invokeLater {
                            currentThought.append(chunk)
                            updateStreamingContent()
                        }
                    }

                    override fun onMessageChunk(chunk: String) {
                        SwingUtilities.invokeLater {
                            currentMessage.append(chunk)
                            updateStreamingContent()
                        }
                    }

                    override fun onUsageUpdate(used: Int, size: Int) {
                        SwingUtilities.invokeLater {
                            statusLabel.text = "Tokens: $used / $size"
                        }
                    }

                    override fun onCommandsUpdate(commands: List<Session.CommandInfo>) {
                        SwingUtilities.invokeLater {
                            appendSystemMessage("Available commands: ${commands.joinToString(", ") { "/${it.name}" }}")
                        }
                    }
                    
                    override fun onModeUpdate(modeId: String) {
                        SwingUtilities.invokeLater {
                            // Update the mode combo box selection
                            val session = this@apply
                            val mode = session.availableModes.find { it.id == modeId }
                            if (mode != null) {
                                modeComboBox.selectedItem = mode.name
                                appendSystemMessage("Mode changed to: ${mode.name}")
                            }
                        }
                    }
                })
            }

            session?.create(project.basePath ?: ".") { result ->
                SwingUtilities.invokeLater {
                    if (result.success) {
                        statusLabel.text = "Connected"
                        isInitialized = true
                        connectButton.isEnabled = true
                        updateModelComboBox()
                        updateModeComboBox()
                        appendSystemMessage("Connected to OpenCode ACP")
                    } else {
                        statusLabel.text = "Failed: ${result.error}"
                        connectButton.isEnabled = true
                    }
                }
            }
        } catch (e: Exception) {
            statusLabel.text = "Error: ${e.message}"
            connectButton.isEnabled = true
        }
    }

    private fun createNewSession() {
        messageContainer.removeAll()
        messageContainer.revalidate()
        messageContainer.repaint()
        currentThought.clear()
        currentMessage.clear()
        streamingPanel = null
        streamingLabel = null
        streamingArea = null

        session = Session(client).apply {
            addMessageListener(object : Session.MessageListener {
                override fun onThoughtChunk(chunk: String) {
                    SwingUtilities.invokeLater {
                        currentThought.append(chunk)
                        updateStreamingContent()
                    }
                }

                override fun onMessageChunk(chunk: String) {
                    SwingUtilities.invokeLater {
                        currentMessage.append(chunk)
                        updateStreamingContent()
                    }
                }

                override fun onUsageUpdate(used: Int, size: Int) {
                    SwingUtilities.invokeLater {
                        statusLabel.text = "Tokens: $used / $size"
                    }
                }

                override fun onCommandsUpdate(commands: List<Session.CommandInfo>) {
                    SwingUtilities.invokeLater {
                        appendSystemMessage("Available commands: ${commands.joinToString(", ") { "/${it.name}" }}")
                    }
                }
                
                override fun onModeUpdate(modeId: String) {
                    SwingUtilities.invokeLater {
                        // Update the mode combo box selection
                        val session = this@apply
                        val mode = session.availableModes.find { it.id == modeId }
                        if (mode != null) {
                            modeComboBox.selectedItem = mode.name
                            appendSystemMessage("Mode changed to: ${mode.name}")
                        }
                    }
                }
            })
        }

        connectButton.isEnabled = false
        statusLabel.text = "Creating new session..."

        session?.create(project.basePath ?: ".") { result ->
            SwingUtilities.invokeLater {
                if (result.success) {
                    statusLabel.text = "Connected"
                    connectButton.isEnabled = true
                    updateModelComboBox()
                    updateModeComboBox()
                    appendSystemMessage("New session created")
                } else {
                    statusLabel.text = "Failed: ${result.error}"
                    connectButton.isEnabled = true
                }
            }
        }
    }

    private fun sendMessage() {
        val text = inputField.text.trim()
        if (text.isEmpty()) return

        val session = this.session
        if (session == null || !session.isActive) {
            appendSystemMessage("Please connect first")
            return
        }

        inputField.text = ""
        currentThought.clear()
        currentMessage.clear()
        streamingPanel = null
        streamingLabel = null
        streamingArea = null

        appendUserMessage(text)

        session.sendPrompt(text) { success ->
            SwingUtilities.invokeLater {
                if (!success) {
                    appendSystemMessage("Failed to send message")
                } else {
                    finalizeStreaming()
                }
            }
        }
    }

    private fun updateModelComboBox() {
        val session = this.session ?: return
        val settings = cn.sarom.opencode.acp.SettingsState.getInstance()

        isUpdatingModelComboBox = true
        try {
            modelComboBox.removeAllItems()

            val filteredModels = if (settings.filterFreeModelsOnly) {
                session.availableModels.filter { model ->
                    val isOpenCode = model.modelId.contains("opencode", ignoreCase = true)
                    if (isOpenCode) {
                        model.modelId.contains("free", ignoreCase = true) || model.name.contains("free", ignoreCase = true)
                    } else {
                        true
                    }
                }
            } else {
                session.availableModels
            }

            filteredModels.forEach { model ->
                modelComboBox.addItem(model.modelId)
            }

            val currentModelId = session.currentModelId
            if (currentModelId != null && filteredModels.any { it.modelId == currentModelId }) {
                modelComboBox.selectedItem = currentModelId
            } else if (filteredModels.isNotEmpty()) {
                val firstModelId = filteredModels.first().modelId
                modelComboBox.selectedItem = firstModelId
                if (firstModelId != currentModelId) {
                    SwingUtilities.invokeLater {
                        session.setModel(firstModelId)
                    }
                }
            }
        } finally {
            isUpdatingModelComboBox = false
        }
    }

    fun refreshModelList() {
        if (session != null && session!!.isActive) {
            updateModelComboBox()
        }
    }
    
    fun refreshModeList() {
        if (session != null && session!!.isActive) {
            updateModeComboBox()
        }
    }
    
    private fun updateModeComboBox() {
        val session = this.session ?: return
        
        modeComboBox.removeAllItems()
        
        val availableModes = session.availableModes
        if (availableModes.isEmpty()) {
            // If no modes are available, add a default mode
            modeComboBox.addItem("default")
            return
        }
        
        availableModes.forEach { mode ->
            modeComboBox.addItem(mode.name)
        }
        
        // Select the current mode
        val currentModeId = session.currentModeId
        if (currentModeId != null) {
            val currentMode = availableModes.find { it.id == currentModeId }
            if (currentMode != null) {
                modeComboBox.selectedItem = currentMode.name
            }
        } else if (availableModes.isNotEmpty()) {
            modeComboBox.selectedIndex = 0
        }
    }

    private fun addMessageBox(label: String, labelColor: Color, content: String): JPanel {
        val panel = object : JPanel(BorderLayout()) {
            override fun getMaximumSize(): Dimension {
                val pref = preferredSize
                return Dimension(super.getMaximumSize().width, pref.height)
            }
        }.apply {
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(labelColor, 1),
                BorderFactory.createEmptyBorder(6, 10, 6, 10)
            )
            background = UIManager.getColor("Panel.background")
        }

        val header = JLabel(label).apply {
            foreground = labelColor
            font = customFont.deriveFont(Font.BOLD, 12f)
            border = BorderFactory.createEmptyBorder(0, 0, 4, 0)
        }

        val body = JTextArea(content).apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            font = customFont
            background = UIManager.getColor("Panel.background")
            border = null
        }

        panel.add(header, BorderLayout.NORTH)
        panel.add(body, BorderLayout.CENTER)

        messageContainer.add(panel)
        messageContainer.add(Box.createRigidArea(Dimension(0, 6)))
        messageContainer.revalidate()

        return panel
    }

    private fun appendUserMessage(message: String) {
        addMessageBox("You", Color(0, 100, 200), message)
        scrollToBottom()
    }

    private fun appendAssistantMessage(message: String) {
        finalizeStreaming()
        addMessageBox("Assistant", Color(0, 140, 0), message)
        scrollToBottom()
    }

    private fun appendSystemMessage(message: String) {
        addMessageBox("System", Color(130, 130, 130), message)
        scrollToBottom()
    }

    private fun updateStreamingContent() {
        if (streamingPanel == null) {
            streamingPanel = object : JPanel(BorderLayout()) {
                override fun getMaximumSize(): Dimension {
                    val pref = preferredSize
                    return Dimension(super.getMaximumSize().width, pref.height)
                }
            }.apply {
                border = BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(Color(0, 140, 0), 1),
                    BorderFactory.createEmptyBorder(6, 10, 6, 10)
                )
                background = UIManager.getColor("Panel.background")
            }

            streamingLabel = JLabel("Assistant").apply {
                foreground = Color(0, 140, 0)
                font = customFont.deriveFont(Font.BOLD, 12f)
                border = BorderFactory.createEmptyBorder(0, 0, 4, 0)
            }

            streamingArea = JTextArea().apply {
                isEditable = false
                lineWrap = true
                wrapStyleWord = true
                font = customFont
                background = UIManager.getColor("Panel.background")
                border = null
            }

            streamingPanel!!.add(streamingLabel!!, BorderLayout.NORTH)
            streamingPanel!!.add(streamingArea!!, BorderLayout.CENTER)

            messageContainer.add(streamingPanel!!)
            messageContainer.add(Box.createRigidArea(Dimension(0, 6)))
        }

        streamingArea?.text = buildStreamingText()
        streamingPanel?.revalidate()
        messageContainer.revalidate()
        scrollToBottom()
    }

    private fun finalizeStreaming() {
        if (streamingPanel != null) {
            messageContainer.remove(streamingPanel!!)
            if (messageContainer.componentCount > 0) {
                messageContainer.remove(messageContainer.componentCount - 1)
            }

            val finalText = buildFinalText()
            addMessageBox("Assistant", Color(0, 140, 0), finalText)

            streamingPanel = null
            streamingLabel = null
            streamingArea = null
        }
    }

    private fun buildStreamingText(): String {
        val sb = StringBuilder()
        if (currentThought.isNotEmpty()) {
            sb.append("[Thinking]\n${currentThought}\n\n")
        }
        if (currentMessage.isNotEmpty()) {
            sb.append(currentMessage)
        }
        if (sb.isEmpty()) {
            sb.append("...")
        }
        return sb.toString()
    }

    private fun buildFinalText(): String {
        val sb = StringBuilder()
        if (currentThought.isNotEmpty()) {
            sb.append("[Thinking]\n${currentThought}\n\n")
        }
        if (currentMessage.isNotEmpty()) {
            sb.append(currentMessage)
        } else if (currentThought.isEmpty()) {
            sb.append("(empty response)")
        }
        return sb.toString()
    }

    private fun scrollToBottom() {
        SwingUtilities.invokeLater {
            chatScroll.verticalScrollBar.value = chatScroll.verticalScrollBar.maximum
        }
    }
}
