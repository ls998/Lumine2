package org.example.helloworld

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Small authenticated HTTP API intended for use on a trusted local network. */
internal class SidebandServer(
    private val token: String,
    private val actions: Actions,
    val port: Int = 8765,
) : Closeable {
    interface Actions {
        fun status(): JSONObject
        fun logs(after: Long): JSONObject
        fun screenshot(): ByteArray
        fun scripts(): JSONObject
        fun uploadScript(name: String, source: String)
        fun runScript(name: String): Boolean
        fun navigate(url: String)
        fun click(x: Int, y: Int)
        fun typeText(text: String)
        fun pressKey(key: String)
        fun moveMouse(dx: Int, dy: Int)
        fun mouseButton(button: String, down: Boolean)
        fun scroll(delta: Int)
        fun key(key: String, down: Boolean)
    }

    private val alive = AtomicBoolean(false)
    private val workers: ExecutorService = Executors.newFixedThreadPool(4)
    @Volatile private var server: ServerSocket? = null

    fun start(): Int {
        check(alive.compareAndSet(false, true)) { "Server already started" }
        val socket = try {
            ServerSocket(port, 16, InetAddress.getByName("0.0.0.0"))
        } catch (t: Throwable) {
            alive.set(false)
            throw t
        }
        server = socket
        Thread({
            while (alive.get()) {
                try {
                    val client = socket.accept()
                    workers.execute { handleSafely(client) }
                } catch (_: Exception) {
                    if (alive.get()) close()
                }
            }
        }, "web-python-sideband").apply { isDaemon = true; start() }
        return socket.localPort
    }

    private fun handleSafely(client: Socket) {
        client.use { socket ->
            try {
                socket.soTimeout = 30_000
                val input = BufferedInputStream(socket.getInputStream())
                val request = readRequest(input)
                val authorization = request.headers["authorization"] ?: ""
                val suppliedToken = authorization.removePrefix("Bearer ")
                if (!authorization.startsWith("Bearer ") || !constantTimeEquals(suppliedToken, token)) {
                    respond(socket, 401, "application/json; charset=utf-8", jsonError("Unauthorized").toString().toByteArray(StandardCharsets.UTF_8))
                    return
                }
                route(socket, request)
            } catch (t: Throwable) {
                try { respond(socket, 400, "application/json; charset=utf-8", jsonError(t.message ?: "Bad request").toString().toByteArray(StandardCharsets.UTF_8)) }
                catch (_: Throwable) { }
            }
        }
    }

    private fun route(socket: Socket, request: Request) {
        val uri = URI(request.target)
        val path = uri.path ?: "/"
        val query = parseQuery(uri.rawQuery ?: "")
        when {
            request.method == "GET" && path == "/v1/status" -> json(socket, 200, actions.status())
            request.method == "GET" && path == "/v1/logs" -> json(socket, 200, actions.logs(query["after"]?.toLongOrNull() ?: 0L))
            request.method == "GET" && path == "/v1/screenshot.png" -> respond(socket, 200, "image/png", actions.screenshot())
            request.method == "GET" && path == "/v1/scripts" -> json(socket, 200, actions.scripts())
            (request.method == "PUT" || request.method == "POST") && path.startsWith("/v1/scripts/") && !path.endsWith("/run") -> {
                val name = decode(path.removePrefix("/v1/scripts/"))
                validateScriptName(name)
                actions.uploadScript(name, request.body.toString(StandardCharsets.UTF_8))
                json(socket, 201, JSONObject().put("ok", true).put("name", name))
            }
            request.method == "POST" && path.startsWith("/v1/scripts/") && path.endsWith("/run") -> {
                val name = decode(path.removePrefix("/v1/scripts/").removeSuffix("/run").trimEnd('/'))
                validateScriptName(name)
                val started = actions.runScript(name)
                json(socket, if (started) 202 else 409, JSONObject().put("ok", started).put("name", name))
            }
            request.method == "POST" && path == "/v1/navigate" -> {
                actions.navigate(bodyJson(request).getString("url"))
                json(socket, 200, JSONObject().put("ok", true))
            }
            request.method == "POST" && path == "/v1/click" -> {
                val body = bodyJson(request)
                actions.click(body.getInt("x"), body.getInt("y"))
                json(socket, 200, JSONObject().put("ok", true))
            }
            request.method == "POST" && path == "/v1/type" -> {
                actions.typeText(bodyJson(request).getString("text"))
                json(socket, 200, JSONObject().put("ok", true))
            }
            request.method == "POST" && path == "/v1/key" -> {
                actions.pressKey(bodyJson(request).getString("key"))
                json(socket, 200, JSONObject().put("ok", true))
            }
            request.method == "POST" && path == "/v1/mouse/move" -> {
                val body = bodyJson(request)
                actions.moveMouse(body.getInt("dx"), body.getInt("dy"))
                json(socket, 200, JSONObject().put("ok", true))
            }
            request.method == "POST" && path == "/v1/mouse/button" -> {
                val body = bodyJson(request)
                actions.mouseButton(body.getString("button"), body.getBoolean("down"))
                json(socket, 200, JSONObject().put("ok", true))
            }
            request.method == "POST" && path == "/v1/mouse/scroll" -> {
                actions.scroll(bodyJson(request).getInt("delta"))
                json(socket, 200, JSONObject().put("ok", true))
            }
            request.method == "POST" && path == "/v1/key/state" -> {
                val body = bodyJson(request)
                actions.key(body.getString("key"), body.getBoolean("down"))
                json(socket, 200, JSONObject().put("ok", true))
            }
            else -> json(socket, 404, jsonError("Not found"))
        }
    }

    private fun readRequest(input: InputStream): Request {
        val requestLine = readLine(input, 4096).trim().split(' ', limit = 3)
        require(requestLine.size == 3 && requestLine[2].startsWith("HTTP/1.")) { "Invalid request line" }
        val headers = mutableMapOf<String, String>()
        var headerBytes = 0
        while (true) {
            val line = readLine(input, 8192)
            headerBytes += line.length
            require(headerBytes <= MAX_HEADER_BYTES) { "Headers too large" }
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            require(colon > 0) { "Invalid header" }
            headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        require(length in 0..MAX_BODY_BYTES) { "Request body too large" }
        val body = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = input.read(body, offset, length - offset)
            if (count < 0) throw IllegalArgumentException("Incomplete request body")
            offset += count
        }
        return Request(requestLine[0].uppercase(), requestLine[1], headers, body)
    }

    private fun readLine(input: InputStream, max: Int): String {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next < 0 || next == '\n'.code) break
            if (next != '\r'.code) bytes.write(next)
            require(bytes.size() <= max) { "HTTP line too long" }
        }
        return bytes.toString(StandardCharsets.ISO_8859_1)
    }

    private fun bodyJson(request: Request): JSONObject = JSONObject(request.body.toString(StandardCharsets.UTF_8))

    private fun parseQuery(raw: String): Map<String, String> = raw.split('&').filter { it.isNotEmpty() }.associate {
        val parts = it.split('=', limit = 2)
        decode(parts[0]) to decode(parts.getOrElse(1) { "" })
    }

    private fun decode(value: String): String = URLDecoder.decode(value, StandardCharsets.UTF_8.name())

    private fun validateScriptName(name: String) {
        require(name.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,79}\\.py")) && !name.contains("..")) {
            "Script name must be a simple .py filename"
        }
    }

    private fun constantTimeEquals(left: String, right: String): Boolean = MessageDigest.isEqual(
        left.toByteArray(StandardCharsets.UTF_8), right.toByteArray(StandardCharsets.UTF_8),
    )

    private fun json(socket: Socket, status: Int, value: JSONObject) =
        respond(socket, status, "application/json; charset=utf-8", value.toString().toByteArray(StandardCharsets.UTF_8))

    private fun jsonError(message: String) = JSONObject().put("ok", false).put("error", message)

    private fun respond(socket: Socket, status: Int, type: String, body: ByteArray) {
        val label = when (status) { 200 -> "OK"; 201 -> "Created"; 202 -> "Accepted"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 404 -> "Not Found"; 409 -> "Conflict"; else -> "Error" }
        val output = socket.getOutputStream()
        output.write("HTTP/1.1 $status $label\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
        output.write(body)
        output.flush()
    }

    override fun close() {
        if (!alive.getAndSet(false)) return
        try { server?.close() } catch (_: Exception) { }
        workers.shutdownNow()
    }

    private data class Request(val method: String, val target: String, val headers: Map<String, String>, val body: ByteArray)

    companion object {
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 1 * 1024 * 1024
    }
}
