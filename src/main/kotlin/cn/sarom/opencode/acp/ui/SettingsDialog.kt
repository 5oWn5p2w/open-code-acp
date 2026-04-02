package cn.sarom.opencode.acp.ui

import cn.sarom.opencode.acp.SettingsState
import java.awt.*
import javax.swing.*

class SettingsDialog(parent: Component, private val onSave: (() -> Unit)? = null) : JDialog(
    SwingUtilities.getWindowAncestor(parent),
    "Settings",
    Dialog.ModalityType.APPLICATION_MODAL
) {
    private val pathField = JTextField(30)
    private val filterFreeCheckBox = JCheckBox("Only show free models from OpenCode")

    init {
        val settings = SettingsState.getInstance()
        pathField.text = settings.openCodePath
        filterFreeCheckBox.isSelected = settings.filterFreeModelsOnly

        val panel = JPanel(GridBagLayout())
        val gbc = GridBagConstraints().apply {
            insets = Insets(8, 8, 8, 8)
            anchor = GridBagConstraints.WEST
        }

        // Title
        gbc.gridx = 0
        gbc.gridy = 0
        gbc.gridwidth = 2
        panel.add(JLabel("<html><b>OpenCode Executable Path</b></html>"), gbc)

        // Description
        gbc.gridy = 1
        gbc.gridwidth = 2
        panel.add(JLabel("Leave empty to use 'opencode' from PATH (environment variable)"), gbc)

        // Path field
        gbc.gridy = 2
        gbc.gridwidth = 1
        gbc.weightx = 1.0
        gbc.fill = GridBagConstraints.HORIZONTAL
        panel.add(JLabel("Path: "), gbc)

        gbc.gridx = 1
        gbc.weightx = 1.0
        panel.add(pathField, gbc)

        // Browse button
        gbc.gridx = 2
        gbc.weightx = 0.0
        gbc.fill = GridBagConstraints.NONE
        panel.add(JButton("Browse...").apply {
            addActionListener {
                val chooser = JFileChooser()
                chooser.dialogTitle = "Select OpenCode Executable"
                chooser.fileSelectionMode = JFileChooser.FILES_ONLY
                if (chooser.showOpenDialog(this@SettingsDialog) == JFileChooser.APPROVE_OPTION) {
                    pathField.text = chooser.selectedFile.absolutePath
                }
            }
        }, gbc)

        // Platform hint
        gbc.gridx = 0
        gbc.gridy = 3
        gbc.gridwidth = 3
        val platformHint = if (System.getProperty("os.name").lowercase().contains("windows")) {
            "Windows: Select opencode.exe file"
        } else {
            "Linux/Mac: Select opencode binary file"
        }
        panel.add(JLabel("<html><i>$platformHint</i></html>"), gbc)

        // Model filter section
        gbc.gridx = 0
        gbc.gridy = 4
        gbc.gridwidth = 3
        panel.add(JLabel("<html><b>Model Filtering</b></html>"), gbc)

        gbc.gridy = 5
        panel.add(filterFreeCheckBox, gbc)

        // Buttons
        val buttonPanel = JPanel(FlowLayout(FlowLayout.RIGHT))
        buttonPanel.add(JButton("Save").apply {
            addActionListener {
                settings.openCodePath = pathField.text.trim()
                settings.filterFreeModelsOnly = filterFreeCheckBox.isSelected
                dispose()
                onSave?.invoke()
            }
        })
        buttonPanel.add(JButton("Cancel").apply {
            addActionListener { dispose() }
        })

        gbc.gridy = 6
        gbc.gridwidth = 3
        gbc.fill = GridBagConstraints.HORIZONTAL
        panel.add(buttonPanel, gbc)

        contentPane = panel
        pack()
        minimumSize = Dimension(450, height)
        setLocationRelativeTo(parent)
    }

    companion object {
        fun show(parent: Component, onSave: (() -> Unit)? = null) {
            SettingsDialog(parent, onSave).isVisible = true
        }
    }
}
