package cn.sarom.opencode.acp

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer

class AcpClient {
    private var process: Process? = null
    private var writer: PrintWriter? = null
    private var reader: BufferedReader? = null
    private var errorReader: BufferedReader? = null
    private val requestId = AtomicInteger(1)
    private val pendingRequests = ConcurrentHashMap<Int, Consumer<JsonObject>>()
    private val eventListeners = mutableListOf<Consumer<JsonObject>>()
    private val errorListeners = mutableListOf<Consumer<String>>()
    private var readerThread: Thread? = null
    private var errorThread: Thread? = null
    private val gson = Gson()
    
    val isRunning: Boolean
        get() = process?.isAlive == true

    fun start(workDir: String? = null) {
        if (isRunning) {
            throw IllegalStateException("ACP client is already running")
        }
        
        val command = SettingsState.getInstance().getExecutableCommand() + "acp"
        val processBuilder = ProcessBuilder(command)
        if (workDir != null) {
            processBuilder.directory(File(workDir))
        }
        
        process = processBuilder.start()
        writer = PrintWriter(OutputStreamWriter(process!!.outputStream, Charsets.UTF_8), true)
        reader = BufferedReader(InputStreamReader(process!!.inputStream, Charsets.UTF_8))
        errorReader = BufferedReader(InputStreamReader(process!!.errorStream, Charsets.UTF_8))
        
        readerThread = Thread {
            try {
                while (!Thread.currentThread().isInterrupted && process?.isAlive == true) {
                    val line = reader?.readLine() ?: break
                    if (line.isNotBlank()) {
                        handleResponse(line)
                    }
                }
            } catch (_: Exception) {
                // Reader thread interrupted or stream closed
            }
        }.apply {
            isDaemon = true
            name = "ACP-Reader"
            start()
        }
        
        errorThread = Thread {
            try {
                while (!Thread.currentThread().isInterrupted && process?.isAlive == true) {
                    val line = errorReader?.readLine() ?: break
                    if (line.isNotBlank()) {
                        errorListeners.forEach { it.accept(line) }
                    }
                }
            } catch (_: Exception) {
                // Error thread interrupted or stream closed
            }
        }.apply {
            isDaemon = true
            name = "ACP-ErrorReader"
            start()
        }
    }
    
    fun stop() {
        readerThread?.interrupt()
        errorThread?.interrupt()
        process?.destroy()
        process = null
        writer = null
        reader = null
        errorReader = null
    }
    
    fun addEventListener(listener: Consumer<JsonObject>) {
        eventListeners.add(listener)
    }
    
    fun removeEventListener(listener: Consumer<JsonObject>) {
        eventListeners.remove(listener)
    }
    
    fun addErrorListener(listener: Consumer<String>) {
        errorListeners.add(listener)
    }
    
    fun removeErrorListener(listener: Consumer<String>) {
        errorListeners.remove(listener)
    }
    
    fun createSession(workDir: String, callback: Consumer<JsonObject>? = null) {
        val id = requestId.getAndIncrement()
        val request = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("id", id)
            addProperty("method", "session/new")
            add("params", JsonObject().apply {
                addProperty("cwd", workDir)
                add("mcpServers", com.google.gson.JsonArray())
            })
        }
        
        if (callback != null) {
            pendingRequests[id] = callback
        }
        
        sendRequest(request)
    }
    
    fun setModel(sessionId: String, modelId: String, callback: Consumer<JsonObject>? = null) {
        val id = requestId.getAndIncrement()
        val request = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("id", id)
            addProperty("method", "session/set_model")
            add("params", JsonObject().apply {
                addProperty("sessionId", sessionId)
                addProperty("modelId", modelId)
            })
        }
        
        if (callback != null) {
            pendingRequests[id] = callback
        }
        
        sendRequest(request)
    }
    
    fun setMode(sessionId: String, modeId: String, callback: Consumer<JsonObject>? = null) {
        val id = requestId.getAndIncrement()
        val request = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("id", id)
            addProperty("method", "session/set_mode")
            add("params", JsonObject().apply {
                addProperty("sessionId", sessionId)
                addProperty("modeId", modeId)
            })
        }
        
        if (callback != null) {
            pendingRequests[id] = callback
        }
        
        sendRequest(request)
    }
    
    fun sendPrompt(sessionId: String, prompt: String, callback: Consumer<JsonObject>? = null) {
        val id = requestId.getAndIncrement()
        val promptArray = com.google.gson.JsonArray().apply {
            add(JsonObject().apply {
                addProperty("type", "text")
                addProperty("text", prompt)
            })
        }
        
        val request = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("id", id)
            addProperty("method", "session/prompt")
            add("params", JsonObject().apply {
                addProperty("sessionId", sessionId)
                add("prompt", promptArray)
            })
        }
        
        if (callback != null) {
            pendingRequests[id] = callback
        }
        
        sendRequest(request)
    }
    
    private fun sendRequest(request: JsonObject) {
        val json = gson.toJson(request)
        writer?.println(json)
        writer?.flush()
    }
    
    private fun handleResponse(line: String) {
        try {
            val json = JsonParser.parseString(line).asJsonObject
            
            if (json.has("method") && json.get("method").asString == "session/update") {
                // This is an event
                eventListeners.forEach { it.accept(json) }
            } else if (json.has("id")) {
                // This is a response to a request
                val id = json.get("id").asInt
                val callback = pendingRequests.remove(id)
                if (callback != null) {
                    callback.accept(json)
                } else {
                    System.err.println("No callback found for request id: $id")
                }
            } else if (json.has("error")) {
                System.err.println("ACP Error: ${json.get("error")}")
            }
        } catch (e: Exception) {
            System.err.println("Failed to parse ACP response: $line, error: ${e.message}")
        }
    }
}
