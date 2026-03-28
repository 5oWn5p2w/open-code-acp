package cn.sarom.opencodeacp

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import java.io.*
import java.util.concurrent.ConcurrentHashMap
import java.util.UUID

class AcpAgent(
    private val input: Reader = BufferedReader(InputStreamReader(System.`in`)),
    private val output: Writer = BufferedWriter(OutputStreamWriter(System.out))
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }
    
    private val sessions = ConcurrentHashMap<String, Session>()
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var clientCapabilities: ClientCapabilitiesParams? = null
    
    private val partSeen = ConcurrentHashMap<String, Int>()
    
    data class Session(
        val id: String,
        val cwd: String,
        val openCodeClient: OpenCodeClient? = null,
        var activeMessageId: String? = null,
        var model: String = "",
        var agent: String = ""
    )
    
    suspend fun run() {
        val lineChannel = Channel<String>()
        
        scope.launch {
            try {
                val reader = BufferedReader(input)
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    line?.let { 
                        if (it.isNotBlank()) {
                            lineChannel.send(it)
                        }
                    }
                }
            } catch (e: Exception) {
                System.err.println("Reader error: $e")
            }
        }
        
        for (line in lineChannel) {
            try {
                handleMessage(line)
            } catch (e: Exception) {
                System.err.println("Error handling message: $e")
                sendError(null, -32603, "Internal error: ${e.message}")
            }
        }
    }
    
    private fun handleMessage(line: String) {
        val element = json.parseToJsonElement(line)
        val root = element.jsonObject
        val id = root["id"]
        val method = root["method"]?.jsonPrimitive?.content
        
        when {
            method == "initialize" -> handleInitialize(id, root["params"]?.jsonObject)
            method == "session/new" -> handleNewSession(id, root["params"]?.jsonObject)
            method == "session/prompt" -> handlePrompt(id, root["params"]?.jsonObject)
            method == "session/cancel" -> handleCancel(root["params"]?.jsonObject)
            method == "session/set_config_option" -> handleSetConfigOption(id, root["params"]?.jsonObject)
            method == "fs/read_text_file" -> handleReadTextFile(id, root["params"]?.jsonObject)
            method == "fs/write_text_file" -> handleWriteTextFile(id, root["params"]?.jsonObject)
            else -> sendError(id, -32601, "Method not found: $method")
        }
    }
    
    private fun handleInitialize(id: JsonElement?, params: JsonObject?) {
        if (params != null) {
            try {
                clientCapabilities = json.decodeFromJsonElement<ClientCapabilitiesParams>(params)
            } catch (e: Exception) {
                System.err.println("Failed to parse capabilities: $e")
            }
        }
        
        val result = buildJsonObject {
            put("protocolVersion", JsonPrimitive(1))
            putJsonObject("agentCapabilities") {
                put("loadSession", JsonPrimitive(false))
                putJsonObject("promptCapabilities") {
                    put("image", JsonPrimitive(true))
                    put("audio", JsonPrimitive(false))
                    put("embeddedContext", JsonPrimitive(true))
                }
                putJsonObject("mcpCapabilities") {
                    put("http", JsonPrimitive(false))
                    put("sse", JsonPrimitive(false))
                }
            }
            putJsonObject("agentInfo") {
                put("name", JsonPrimitive("opencode-acp"))
                put("title", JsonPrimitive("OpenCode ACP Agent"))
                put("version", JsonPrimitive("1.0.0"))
            }
            put("authMethods", JsonArray(emptyList()))
        }
        
        sendResponse(id, result)
    }
    
    private fun handleNewSession(id: JsonElement?, params: JsonObject?) {
        val cwd = params?.get("cwd")?.jsonPrimitive?.content ?: System.getProperty("user.dir")
        val model = params?.get("model")?.jsonPrimitive?.content
        val agent = params?.get("agent")?.jsonPrimitive?.content
        val sessionId = UUID.randomUUID().toString()
        
        val openCodeClient = OpenCodeClient(cwd = cwd)
        
        if (model != null) {
            openCodeClient.setModel(model)
        }
        if (agent != null) {
            openCodeClient.setAgent(agent)
        }
        
        scope.launch {
            val started = openCodeClient.start()
            if (!started) {
                System.err.println("Failed to start OpenCode server for session $sessionId")
            }
        }
        
        val session = Session(
            id = sessionId,
            cwd = cwd,
            openCodeClient = openCodeClient,
            model = model ?: "",
            agent = agent ?: ""
        )
        
        sessions[sessionId] = session
        
        scope.launch {
            openCodeClient.events.collect { event ->
                handleOpenCodeEvent(sessionId, event)
            }
        }
        
        val result = buildJsonObject {
            put("sessionId", JsonPrimitive(sessionId))
        }
        
        sendResponse(id, result)
    }
    
    private suspend fun handleOpenCodeEvent(sessionId: String, event: OpenCodeEvent) {
        val session = sessions[sessionId] ?: return
        
        when (event.type) {
            "message.part.updated" -> {
                val part = event.properties?.get("part")?.jsonObject ?: return
                val partType = part["type"]?.jsonPrimitive?.content
                val partId = part["id"]?.jsonPrimitive?.content ?: return
                
                if (session.activeMessageId != null && 
                    part["messageID"]?.jsonPrimitive?.content != session.activeMessageId) {
                    return
                }
                
                val notification = buildSessionNotification(sessionId, part, partType, partId)
                if (notification != null) {
                    sendJson(notification)
                }
            }
            "message.updated" -> {
                val info = event.properties?.get("info")?.jsonObject ?: return
                if (info["id"]?.jsonPrimitive?.content == session.activeMessageId) {
                    if (info["time"]?.jsonObject?.get("completed")?.jsonPrimitive?.boolean == true) {
                        val response = buildJsonObject {
                            put("jsonrpc", JsonPrimitive("2.0"))
                            put("id", JsonPrimitive("1"))
                            putJsonObject("result") {
                                put("stopReason", JsonPrimitive("end_turn"))
                            }
                        }
                        sendJson(response)
                        session.activeMessageId = null
                    }
                }
            }
        }
    }
    
    private fun buildSessionNotification(sessionId: String, part: JsonObject, partType: String?, partId: String): JsonObject? {
        val prev = partSeen[partId] ?: 0
        val text = part["text"]?.jsonPrimitive?.content ?: ""
        val chunk = text.substring(prev)
        partSeen[partId] = text.length
        
        if (chunk.isEmpty()) return null
        
        return buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("method", JsonPrimitive("session/update"))
            putJsonObject("params") {
                put("sessionId", JsonPrimitive(sessionId))
                putJsonObject("update") {
                    when (partType) {
                        "text" -> {
                            put("sessionUpdate", JsonPrimitive("agent_message_chunk"))
                            putJsonObject("content") {
                                put("type", JsonPrimitive("text"))
                                put("text", JsonPrimitive(chunk))
                            }
                        }
                        "reasoning" -> {
                            put("sessionUpdate", JsonPrimitive("agent_thought_chunk"))
                            putJsonObject("content") {
                                put("type", JsonPrimitive("text"))
                                put("text", JsonPrimitive(chunk))
                            }
                        }
                        "tool" -> {
                            val state = part["state"]?.jsonObject?.get("status")?.jsonPrimitive?.content
                            val toolCallId = part["callID"]?.jsonPrimitive?.content ?: part["id"]?.jsonPrimitive?.content
                            val toolName = part["tool"]?.jsonPrimitive?.content
                            val toolOutput = part["state"]?.jsonObject?.get("output")?.jsonPrimitive?.content
                            
                            when (state) {
                                "running" -> {
                                    put("sessionUpdate", JsonPrimitive("tool_call"))
                                    put("toolCallId", JsonPrimitive(toolCallId ?: ""))
                                    put("status", JsonPrimitive("pending"))
                                    put("title", JsonPrimitive(toolName ?: ""))
                                    put("kind", JsonPrimitive("other"))
                                    put("content", JsonArray(emptyList()))
                                    put("locations", JsonArray(emptyList()))
                                }
                                "completed", "error" -> {
                                    put("sessionUpdate", JsonPrimitive("tool_call_update"))
                                    put("toolCallId", JsonPrimitive(toolCallId ?: ""))
                                    put("status", JsonPrimitive(if (state == "completed") "completed" else "failed"))
                                    if (toolOutput != null) {
                                        putJsonArray("content") {
                                            add(buildJsonObject {
                                                put("type", JsonPrimitive("content"))
                                                putJsonObject("content") {
                                                    put("type", JsonPrimitive("text"))
                                                    put("text", JsonPrimitive(toolOutput))
                                                }
                                            })
                                        }
                                    } else {
                                        put("content", JsonArray(emptyList()))
                                    }
                                    put("locations", JsonArray(emptyList()))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    
    private fun handlePrompt(id: JsonElement?, params: JsonObject?) {
        if (params == null) {
            sendError(id, -32602, "Invalid params")
            return
        }
        
        val sessionId = params["sessionId"]?.jsonPrimitive?.content
        val prompt = params["prompt"]?.jsonArray
        
        if (sessionId == null || prompt == null) {
            sendError(id, -32602, "Missing sessionId or prompt")
            return
        }
        
        val session = sessions[sessionId]
        if (session == null) {
            sendError(id, -32000, "Session not found")
            return
        }
        
        val promptParts = parsePrompt(prompt)
        
        scope.launch {
            session.openCodeClient?.sendPrompt(sessionId, promptParts)
        }
    }
    
    private fun parsePrompt(prompt: JsonArray): List<PromptPart> {
        val parts = mutableListOf<PromptPart>()
        for (element in prompt) {
            val obj = element.jsonObject
            when (obj["type"]?.jsonPrimitive?.content) {
                "text" -> {
                    parts.add(PromptPart.Text(obj["text"]?.jsonPrimitive?.content ?: ""))
                }
                "resource_link" -> {
                    parts.add(PromptPart.Text(obj["uri"]?.jsonPrimitive?.content ?: ""))
                }
                "resource" -> {
                    val resource = obj["resource"]?.jsonObject
                    if (resource != null) {
                        val text = resource["text"]?.jsonPrimitive?.content
                        if (text != null) {
                            parts.add(PromptPart.Text(text))
                        }
                    }
                }
                "image" -> {
                    val data = obj["data"]?.jsonPrimitive?.content
                    val mimeType = obj["mimeType"]?.jsonPrimitive?.content
                    val uri = obj["uri"]?.jsonPrimitive?.content
                    if (data != null && mimeType != null) {
                        parts.add(PromptPart.File("data:$mimeType;base64,$data", mimeType))
                    } else if (uri != null) {
                        parts.add(PromptPart.File(uri, mimeType ?: "application/octet-stream"))
                    }
                }
            }
        }
        return parts
    }
    
    private fun handleCancel(params: JsonObject?) {
        val sessionId = params?.get("sessionId")?.jsonPrimitive?.content
        if (sessionId != null) {
            scope.launch {
                sessions[sessionId]?.openCodeClient?.cancel(sessionId)
            }
        }
    }
    
    private fun handleSetConfigOption(id: JsonElement?, params: JsonObject?) {
        if (params == null) {
            sendError(id, -32602, "Invalid params")
            return
        }
        
        val sessionId = params["sessionId"]?.jsonPrimitive?.content
        val configId = params["configId"]?.jsonPrimitive?.content
        val value = params["value"]?.jsonPrimitive?.content
        
        if (sessionId == null || configId == null || value == null) {
            sendError(id, -32602, "Missing sessionId, configId, or value")
            return
        }
        
        val session = sessions[sessionId]
        if (session == null) {
            sendError(id, -32000, "Session not found")
            return
        }
        
        when (configId) {
            "model" -> {
                session.model = value
                session.openCodeClient?.setModel(value)
            }
            "agent" -> {
                session.agent = value
                session.openCodeClient?.setAgent(value)
            }
        }
        
        val result = buildJsonObject {
            put("success", JsonPrimitive(true))
        }
        
        sendResponse(id, result)
    }
    
    private fun handleReadTextFile(id: JsonElement?, params: JsonObject?) {
        val path = params?.get("path")?.jsonPrimitive?.content
        if (path == null) {
            sendError(id, -32602, "Missing path")
            return
        }
        
        try {
            val content = File(path).readText()
            sendResponse(id, buildJsonObject { put("content", JsonPrimitive(content)) })
        } catch (e: Exception) {
            sendError(id, -32000, "Failed to read file: ${e.message}")
        }
    }
    
    private fun handleWriteTextFile(id: JsonElement?, params: JsonObject?) {
        val path = params?.get("path")?.jsonPrimitive?.content
        val content = params?.get("content")?.jsonPrimitive?.content
        
        if (path == null || content == null) {
            sendError(id, -32602, "Missing path or content")
            return
        }
        
        try {
            File(path).writeText(content)
            sendResponse(id, buildJsonObject { put("wroteBytes", JsonPrimitive(content.length)) })
        } catch (e: Exception) {
            sendError(id, -32000, "Failed to write file: ${e.message}")
        }
    }
    
    private fun sendResponse(id: JsonElement?, result: JsonObject) {
        val response = buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            when (id) {
                is JsonPrimitive -> put("id", id)
                null -> put("id", JsonNull)
                else -> putJsonObject("id") { }
            }
            putJsonObject("result") {
                result.forEach { (k, v) -> put(k, v) }
            }
        }
        sendJson(response)
    }
    
    private fun sendError(id: JsonElement?, code: Int, message: String) {
        val response = buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            when (id) {
                is JsonPrimitive -> put("id", id)
                null, is JsonNull -> put("id", JsonNull)
                else -> putJsonObject("id") { }
            }
            putJsonObject("error") {
                put("code", JsonPrimitive(code))
                put("message", JsonPrimitive(message))
            }
        }
        sendJson(response)
    }
    
    private fun sendJson(obj: JsonObject) {
        synchronized(output) {
            output.write(json.encodeToString(JsonObject.serializer(), obj))
            output.write("\n")
            output.flush()
        }
    }
}

fun main() {
    val agent = AcpAgent()
    runBlocking {
        agent.run()
    }
}
