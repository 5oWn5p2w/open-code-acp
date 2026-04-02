package cn.sarom.opencode.acp

import com.google.gson.JsonObject
import java.util.function.Consumer

class Session(private val client: AcpClient) {
    var sessionId: String? = null
        private set
    var currentModelId: String? = null
        private set
    var availableModels: List<ModelInfo> = emptyList()
        private set
    var availableCommands: List<CommandInfo> = emptyList()
        private set
    var availableModes: List<ModeInfo> = emptyList()
        private set
    var currentModeId: String? = null
        private set
    
    private val messageListeners = mutableListOf<MessageListener>()
    
    val isActive: Boolean
        get() = sessionId != null
    
    init {
        client.addEventListener { event ->
            handleEvent(event)
        }
    }
    
    fun addMessageListener(listener: MessageListener) {
        messageListeners.add(listener)
    }
    
    fun removeMessageListener(listener: MessageListener) {
        messageListeners.remove(listener)
    }
    
    fun create(workDir: String, callback: Consumer<CreateSessionResult>? = null) {
        client.createSession(workDir) { response ->
            if (response.has("result")) {
                val result = response.getAsJsonObject("result")
                sessionId = result.get("sessionId").asString
                
                if (result.has("models")) {
                    val models = result.getAsJsonObject("models")
                    currentModelId = models.get("currentModelId")?.asString
                    
                    if (models.has("availableModels")) {
                        availableModels = models.getAsJsonArray("availableModels").map { model ->
                            ModelInfo(
                                modelId = model.asJsonObject.get("modelId").asString,
                                name = model.asJsonObject.get("name").asString
                            )
                        }
                    }
                }
                
                if (result.has("modes")) {
                    val modes = result.getAsJsonObject("modes")
                    currentModeId = modes.get("currentModeId")?.asString
                    
                    if (modes.has("availableModes")) {
                        availableModes = modes.getAsJsonArray("availableModes").map { mode ->
                            ModeInfo(
                                id = mode.asJsonObject.get("id").asString,
                                name = mode.asJsonObject.get("name").asString,
                                description = mode.asJsonObject.get("description")?.asString
                            )
                        }
                    }
                }
                
                callback?.accept(CreateSessionResult(true, sessionId!!, null))
            } else if (response.has("error")) {
                val error = response.getAsJsonObject("error")
                val message = error.get("message")?.asString ?: "Unknown error"
                callback?.accept(CreateSessionResult(false, null, message))
            } else {
                callback?.accept(CreateSessionResult(false, null, "Invalid response"))
            }
        }
    }
    
    fun setModel(modelId: String, callback: Consumer<Boolean>? = null) {
        val sid = sessionId ?: return
        
        client.setModel(sid, modelId) { response ->
            if (response.has("result")) {
                currentModelId = modelId
                callback?.accept(true)
            } else {
                callback?.accept(false)
            }
        }
    }
    
    fun setMode(modeId: String, callback: Consumer<Boolean>? = null) {
        val sid = sessionId ?: return
        
        client.setMode(sid, modeId) { response ->
            if (response.has("result")) {
                currentModeId = modeId
                callback?.accept(true)
            } else {
                callback?.accept(false)
            }
        }
    }
    
    fun sendPrompt(prompt: String, callback: Consumer<Boolean>? = null) {
        val sid = sessionId ?: run {
            callback?.accept(false)
            return
        }
        
        client.sendPrompt(sid, prompt) { response ->
            if (response.has("result")) {
                callback?.accept(true)
            } else {
                callback?.accept(false)
            }
        }
    }
    
    private fun handleEvent(event: JsonObject) {
        try {
            val params = event.getAsJsonObject("params")
            val sessionIdParam = params.get("sessionId")?.asString
            
            if (sessionIdParam != sessionId) return
            
            val update = params.getAsJsonObject("update")
            val updateType = update.get("sessionUpdate").asString
            
            when (updateType) {
                "agent_thought_chunk" -> {
                    val content = update.getAsJsonObject("content")
                    val text = content.get("text").asString
                    messageListeners.forEach { it.onThoughtChunk(text) }
                }
                "agent_message_chunk" -> {
                    val content = update.getAsJsonObject("content")
                    val text = content.get("text").asString
                    messageListeners.forEach { it.onMessageChunk(text) }
                }
                "usage_update" -> {
                    val used = update.get("used")?.asInt ?: 0
                    val size = update.get("size")?.asInt ?: 0
                    messageListeners.forEach { it.onUsageUpdate(used, size) }
                }
                "available_commands_update" -> {
                    if (update.has("availableCommands")) {
                        availableCommands = update.getAsJsonArray("availableCommands").map { cmd ->
                            CommandInfo(
                                name = cmd.asJsonObject.get("name").asString,
                                description = cmd.asJsonObject.get("description").asString
                            )
                        }
                        messageListeners.forEach { it.onCommandsUpdate(availableCommands) }
                    }
                }
                "current_mode_update" -> {
                    val modeId = update.get("modeId")?.asString
                    if (modeId != null) {
                        currentModeId = modeId
                        messageListeners.forEach { it.onModeUpdate(modeId) }
                    }
                }
            }
        } catch (_: Exception) {
            // Failed to handle event
        }
    }
    
    data class ModelInfo(val modelId: String, val name: String)
    
    data class ModeInfo(val id: String, val name: String, val description: String?)
    
    data class CommandInfo(val name: String, val description: String)
    
    data class CreateSessionResult(val success: Boolean, val sessionId: String?, val error: String?)
    
    enum class MessageType {
        USER, ASSISTANT, THOUGHT, SYSTEM
    }
    
    data class Message(val type: MessageType, val content: String)
    
    interface MessageListener {
        fun onMessage(message: Message) {}
        fun onThoughtChunk(chunk: String) {}
        fun onMessageChunk(chunk: String) {}
        fun onUsageUpdate(used: Int, size: Int) {}
        fun onCommandsUpdate(commands: List<CommandInfo>) {}
        fun onModeUpdate(modeId: String) {}
    }
}
