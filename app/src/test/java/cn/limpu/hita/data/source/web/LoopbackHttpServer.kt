package cn.limpu.hita.data.source.web

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class LoopbackRequest(
    val method: String,
    val path: String,
    val query: String,
    val headers: Map<String, String>,
    val body: String,
)

data class LoopbackResponse(
    val status: Int = 200,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
    val extraHeaders: List<Pair<String, String>> = emptyList(),
    val delayMillis: Long = 0L,
)

/**
 * 仅用于本地 JVM 单测的回环 HTTP 服务器。
 *
 * AGP 本地单元测试编译受 Android bootclasspath 限制，不包含 `com.sun.net.httpserver`；
 * 本类只用 Android SDK 同样包含的 `java.net.Socket` / `ServerSocket` 实现最小 HTTP/1.1 收发。
 * 仅在 `127.0.0.1` 监听，每个响应携带 `Connection: close`，响应头支持重复键（如多个 `Set-Cookie`）。
 */
class LoopbackHttpServer(
    private val handler: (LoopbackRequest) -> LoopbackResponse,
) : AutoCloseable {
    private val serverSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val executor: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "loopback-http-test").apply { isDaemon = true }
    }
    private val failure = AtomicReference<Throwable?>()

    @Volatile
    private var running = true

    val port: Int get() = serverSocket.localPort
    val baseUrl: String get() = "http://127.0.0.1:$port"

    init {
        executor.execute {
            while (running) {
                try {
                    val socket = serverSocket.accept()
                    executor.execute { serveConnection(socket) }
                } catch (e: SocketException) {
                    if (running) failure.compareAndSet(null, e)
                    return@execute
                } catch (e: IOException) {
                    if (running) failure.compareAndSet(null, e)
                }
            }
        }
    }

    private fun serveConnection(socket: Socket) {
        try {
            socket.use { s ->
                s.soTimeout = 15_000
                val input = s.getInputStream()
                val request = try {
                    readRequest(input)
                } catch (_: IOException) {
                    null
                }
                if (request != null) {
                    val response = try {
                        handler(request)
                    } catch (t: Throwable) {
                        failure.compareAndSet(null, t)
                        LoopbackResponse(
                            status = 500,
                            body = """{"Code":500,"Message":"loopback handler threw exception"}""",
                        )
                    }
                    if (response.delayMillis > 0L) Thread.sleep(response.delayMillis)
                    writeResponse(s.getOutputStream(), response)
                }
            }
        } catch (_: IOException) {
            // 客户端超时主动断开（如 UNKNOWN 结果测试）属于预期，不计作服务端失败。
        } catch (t: Throwable) {
            failure.compareAndSet(null, t)
        }
    }

    private fun readRequest(input: InputStream): LoopbackRequest? {
        val head = ByteArrayOutputStream()
        val marker = byteArrayOf(13, 10, 13, 10)
        var matched = 0
        while (matched < 4) {
            val b = input.read()
            if (b < 0) {
                if (head.size() == 0) return null
                throw EOFException("Unexpected EOF in HTTP headers")
            }
            head.write(b)
            matched = when {
                b.toByte() == marker[matched] -> matched + 1
                b == 13 -> 1
                else -> 0
            }
            if (head.size() > 64 * 1024) throw IOException("HTTP headers too large")
        }

        val lines = String(head.toByteArray(), Charsets.ISO_8859_1).dropLast(4).split("\r\n")
        val requestLine = lines.firstOrNull().orEmpty().split(' ')
        val method = requestLine.getOrElse(0) { "GET" }
        val target = requestLine.getOrElse(1) { "/" }
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "")
        val headers = LinkedHashMap<String, String>()
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] = line.substring(colon + 1).trim()
            }
        }

        val bodyBytes: ByteArray = when {
            headers["transfer-encoding"]?.lowercase(Locale.ROOT)?.contains("chunked") == true -> {
                val out = ByteArrayOutputStream()
                while (true) {
                    val sizeLine = readAsciiLine(input)
                    val size = sizeLine.substringBefore(';').trim().toInt(16)
                    if (size == 0) {
                        readAsciiLine(input)
                        break
                    }
                    out.write(readFully(input, size))
                    input.read()
                    input.read()
                }
                out.toByteArray()
            }
            else -> {
                val length = headers["content-length"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                if (length == 0) ByteArray(0) else readFully(input, length)
            }
        }
        return LoopbackRequest(method, path, query, headers, String(bodyBytes, Charsets.UTF_8))
    }

    private fun readAsciiLine(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) throw EOFException("EOF reading HTTP line")
            if (b == 10) break
            if (b != 13) out.write(b)
        }
        return String(out.toByteArray(), Charsets.US_ASCII)
    }

    private fun readFully(input: InputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buf, offset, length - offset)
            if (read < 0) throw EOFException("EOF reading HTTP body")
            offset += read
        }
        return buf
    }

    private fun writeResponse(output: OutputStream, response: LoopbackResponse) {
        val body = response.body.toByteArray(Charsets.UTF_8)
        val reason = when (response.status) {
            200 -> "OK"
            201 -> "Created"
            302 -> "Found"
            303 -> "See Other"
            307 -> "Temporary Redirect"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            500 -> "Internal Server Error"
            503 -> "Service Unavailable"
            else -> "Status"
        }
        output.write("HTTP/1.1 ${response.status} $reason\r\n".toByteArray(Charsets.ISO_8859_1))
        val hasContentType = response.headers.keys.any { it.equals("Content-Type", ignoreCase = true) }
        if (!hasContentType) {
            output.write("Content-Type: application/json; charset=UTF-8\r\n".toByteArray(Charsets.ISO_8859_1))
        }
        response.headers.forEach { (name, value) ->
            output.write("$name: $value\r\n".toByteArray(Charsets.UTF_8))
        }
        response.extraHeaders.forEach { (name, value) ->
            output.write("$name: $value\r\n".toByteArray(Charsets.UTF_8))
        }
        output.write("Content-Length: ${body.size}\r\n".toByteArray(Charsets.ISO_8859_1))
        output.write("Connection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
        output.write(body)
        output.flush()
    }

    override fun close() {
        running = false
        runCatching { serverSocket.close() }
        executor.shutdownNow()
        executor.awaitTermination(3, TimeUnit.SECONDS)
        failure.get()?.let { throw AssertionError("Loopback test server handler failed", it) }
    }
}
