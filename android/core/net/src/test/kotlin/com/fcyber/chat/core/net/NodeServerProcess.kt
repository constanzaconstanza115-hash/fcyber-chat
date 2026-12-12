package com.fcyber.chat.core.net

import java.io.File
import java.net.ServerSocket
import java.net.Socket

/** TEST ONLY: spawns the real A7 server (packages/server/src/main.ts) as a subprocess, plain ws:// (no TLS locally). */
class NodeServerProcess(val port: Int, private val extraEnv: Map<String, String> = emptyMap()) {
    private var process: Process? = null

    companion object {
        fun freePort(): Int {
            ServerSocket(0).use { return it.localPort }
        }

        private val mainTs: String by lazy {
            System.getProperty("chat.serverMainTs") ?: error("chat.serverMainTs system property not set")
        }

        fun start(port: Int = freePort(), extraEnv: Map<String, String> = emptyMap()): NodeServerProcess {
            val p = NodeServerProcess(port, extraEnv)
            p.launch()
            return p
        }
    }

    fun launch() {
        val pb = ProcessBuilder("node", mainTs)
        pb.environment()["PORT"] = port.toString()
        pb.environment().remove("CHAT_TEST_MODE")
        pb.environment().putAll(extraEnv)
        pb.directory(File(mainTs).parentFile)
        // No explicit redirect: the real server never prints anything (that is the whole point
        // of the A7 no-logs design), so the default pipe is never written to and needs no drain.
        process = pb.start()
        waitReady()
    }

    private fun waitReady(timeoutMs: Long = 15_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                Socket("127.0.0.1", port).use { return }
            } catch (_: Exception) {
                Thread.sleep(100)
            }
        }
        error("server did not start on port $port")
    }

    fun stop() {
        process?.destroy()
        process?.waitFor()
        process = null
    }

    /** Stops then restarts on the SAME port (simulates a server restart for the reconnect test). */
    fun restart() {
        stop()
        Thread.sleep(300) // let the OS release the port
        launch()
    }

    val wsUrl: String get() = "ws://127.0.0.1:$port"
}
