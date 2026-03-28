package cn.sarom.opencodeacp

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import kotlinx.serialization.*
import java.io.*
import java.util.concurrent.ConcurrentHashMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

class OpenCodeClient(
    private val cwd: String = System.getProperty("user.dir")
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    
    private var process: Process? = null
    private var processInput: PrintWriter? = null
    private var processOutput: BufferedReader? = null
    
    private val eventFlow = MutableSharedFlow<OpenCodeEvent>(replay = 0)
    private val pendingRequests = ConcurrentHashMap<Long, CompletableDeferred<JsonObject>>()
    private val requestId = AtomicLong(1)
    
    private var currentModel: String = ""
    private var currentAgent: String = ""
    
    val events: SharedFlow<OpenCodeEvent> = eventFlow.asSharedFlow()
    
    fun setModel(model: String) {
        currentModel = model
    }
    
    fun setAgent(agent: String) {
        currentAgent = agent
    }
    
    fun getModel(): String = currentModel
    fun getAgent(): String = currentAgent
    
    suspend fun start(): Boolean {
        val opencodeBin = findOpenCodeBinary() ?: return false
        
        System.err.println("Starting OpenCode ACP with binary: $opencodeBin")
        
        return try {
            val builder = ProcessBuilder(
                opencodeBin, "acp",
                "--cwd", cwd
            )
            builder.directory(File(cwd))
            builder.redirectErrorStream(true)
            
            process = builder.start()
            processInput = PrintWriter(OutputStreamWriter(process!!.outputStream), true)
            processOutput = BufferedReader(InputStreamReader(process!!.inputStream))
            
            startResponseReader()
            
            System.err.println("Sending initialize request...")
            val initResult = initialize()
            System.err.println("Initialize result: $initResult")
            initResult != null
        } catch (e: Exception) {
            System.err.println("Failed to start OpenCode ACP: $e")
            e.printStackTrace()
            false
        }
    }
    
    private fun findOpenCodeBinary(): String? {
        val configuredPath = OpenCodeSettings.getOpenCodePath()
        val paths = listOf(
            configuredPath,
            System.getenv("OPENCODE_BIN"),
            "opencode"
        ).filterNotNull().filter { it.isNotBlank() }.distinct()
        
        for (path in paths) {
            try {
                val pb = ProcessBuilder(path, "--version")
                pb.redirectError(ProcessBuilder.Redirect.DISCARD)
                pb.redirectOutput(ProcessBuilder.Redirect.DISCARD)
                val p = pb.start()
                if (p.waitFor() == 0) {
                    return path
                }
            } catch (e: Exception) {
                continue
            }
        }
        return null
    }
    
    private fun startResponseReader() {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val reader = processOutput ?: return@launch
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    line?.let { handleResponse(it) }
                }
            } catch (e: Exception) {
                System.err.println("Response reader error: $e")
            }
        }
    }
    
    private suspend fun handleResponse(line: String) {
        System.err.println("Received: $line")
        try {
            val element = json.parseToJsonElement(line)
            val obj = element.jsonObject
            
            val id = obj["id"]?.jsonPrimitive?.longOrNull
            val method = obj["method"]?.jsonPrimitive?.content
            
            if (method == "session/update") {
                val params = obj["params"]?.jsonObject
                val sessionId = params?.get("sessionId")?.jsonPrimitive?.content
                val update = params?.get("update")?.jsonObject
                if (update != null) {
                    eventFlow.emit(OpenCodeEvent("session/update", buildJsonObject {
                        put("sessionId", JsonPrimitive(sessionId ?: ""))
                        put("update", update)
                    }))
                }
            } else if (id != null) {
                val deferred = pendingRequests.remove(id)
                System.err.println("Completing request $id")
                deferred?.complete(obj)
            }
        } catch (e: Exception) {
            System.err.println("Failed to parse response: $e")
        }
    }
    
    private suspend fun sendRequest(method: String, params: JsonObject? = null): JsonObject? {
        val id = requestId.getAndIncrement()
        val deferred = CompletableDeferred<JsonObject>()
        pendingRequests[id] = deferred
        
        val request = buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("id", JsonPrimitive(id))
            put("method", JsonPrimitive(method))
            if (params != null) {
                put("params", params)
            }
        }
        
        synchronized(processInput!!) {
            processInput?.println(json.encodeToString(request))
        }
        
        return withTimeoutOrNull(30000) {
            deferred.await()
        }
    }
    
    private suspend fun initialize(): JsonObject? {
        val params = buildJsonObject {
            put("protocolVersion", JsonPrimitive(1))
            putJsonObject("clientCapabilities") {
                putJsonObject("fs") {
                    put("readTextFile", JsonPrimitive(true))
                    put("writeTextFile", JsonPrimitive(true))
                }
            }
            putJsonObject("clientInfo") {
                put("name", JsonPrimitive("opencode-intellij"))
                put("title", JsonPrimitive("OpenCode IntelliJ Plugin"))
                put("version", JsonPrimitive("1.0.0"))
            }
        }
        return sendRequest("initialize", params)
    }
    
    suspend fun createSession(): SessionInfo? {
        val params = buildJsonObject {
            put("cwd", JsonPrimitive(cwd))
            putJsonArray("mcpServers") {
                // Empty array - no MCP servers
            }
        }
        
        System.err.println("Sending session/new request with cwd: $cwd")
        val response = sendRequest("session/new", params)
        System.err.println("session/new response: $response")
        
        val result = response?.get("result")?.jsonObject ?: return null
        val sessionId = result["sessionId"]?.jsonPrimitive?.content ?: return null
        
        // Parse models
        val modelsObj = result["models"]?.jsonObject
        val currentModelId = modelsObj?.get("currentModelId")?.jsonPrimitive?.content ?: ""
        val availableModels = mutableListOf<ModelInfo>()
        val modelsArray = modelsObj?.get("availableModels")?.jsonArray
        if (modelsArray != null) {
            for (model in modelsArray) {
                val modelObj = model.jsonObject
                val modelId = modelObj["modelId"]?.jsonPrimitive?.content ?: continue
                val modelName = modelObj["name"]?.jsonPrimitive?.content ?: modelId
                availableModels.add(ModelInfo(modelId, modelName))
            }
        }
        
        // Parse modes
        val modesObj = result["modes"]?.jsonObject
        val currentModeId = modesObj?.get("currentModeId")?.jsonPrimitive?.content ?: ""
        val availableModes = mutableListOf<ModeInfo>()
        val modesArray = modesObj?.get("availableModes")?.jsonArray
        if (modesArray != null) {
            for (mode in modesArray) {
                val modeObj = mode.jsonObject
                val modeId = modeObj["id"]?.jsonPrimitive?.content ?: continue
                val modeName = modeObj["name"]?.jsonPrimitive?.content ?: modeId
                availableModes.add(ModeInfo(modeId, modeName))
            }
        }
        
        System.err.println("Extracted sessionId: $sessionId")
        return SessionInfo(sessionId, currentModelId, availableModels, currentModeId, availableModes)
    }
    
    suspend fun sendPrompt(sessionId: String, prompt: List<PromptPart>): Boolean {
        val promptArray = buildJsonArray {
            for (part in prompt) {
                add(buildJsonObject {
                    when (part) {
                        is PromptPart.Text -> {
                            put("type", JsonPrimitive("text"))
                            put("text", JsonPrimitive(part.text))
                        }
                        is PromptPart.File -> {
                            put("type", JsonPrimitive("resource_link"))
                            put("uri", JsonPrimitive(part.url))
                            put("mimeType", JsonPrimitive(part.mime))
                        }
                    }
                })
            }
        }
        
        val params = buildJsonObject {
            put("sessionId", JsonPrimitive(sessionId))
            put("prompt", promptArray)
        }
        
        val response = sendRequest("session/prompt", params)
        return response?.get("error") == null
    }
    
    suspend fun cancel(sessionId: String) {
        val params = buildJsonObject {
            put("sessionId", JsonPrimitive(sessionId))
        }
        sendRequest("session/cancel", params)
    }
    
    fun stop() {
        processInput?.close()
        processOutput?.close()
        process?.destroy()
        process = null
    }
}

data class OpenCodeEvent(
    val type: String,
    val properties: JsonObject? = null
)

sealed class PromptPart {
    data class Text(val text: String) : PromptPart()
    data class File(val url: String, val mime: String) : PromptPart()
}

data class ModelInfo(
    val id: String,
    val name: String
)

data class ModeInfo(
    val id: String,
    val name: String
)

data class SessionInfo(
    val sessionId: String,
    val currentModelId: String,
    val availableModels: List<ModelInfo>,
    val currentModeId: String,
    val availableModes: List<ModeInfo>
)
