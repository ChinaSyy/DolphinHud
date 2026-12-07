package com.dolphin.hud

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.UUID

/**
 * SPP 客户端：连上车机后阻塞读 NDJSON 行，一行到达就立刻回调，
 * 不做轮询等待。断开后以 1s 起步、2 倍退避封顶 10s 无限重连。
 */
class BtClient(
    private val macAddress: String,
    private val onLine: (String) -> Unit,
    private val onDisconnected: () -> Unit
) {
    @Volatile
    private var running = false

    private var thread: Thread? = null

    @Volatile
    private var socket: BluetoothSocket? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread { loop() }.apply {
            isDaemon = true
            name = "hud-bt"
            start()
        }
    }

    fun stop() {
        running = false
        closeSocket()
        thread?.interrupt()
        thread = null
    }

    private fun loop() {
        var backoffMs = FIRST_BACKOFF_MS
        while (running) {
            val connected = tryConnect()
            if (connected == null) {
                sleepInterruptibly(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
                continue
            }
            backoffMs = FIRST_BACKOFF_MS
            socket = connected
            var wasReading = false
            try {
                val reader = BufferedReader(
                    InputStreamReader(connected.inputStream, Charsets.UTF_8)
                )
                while (running) {
                    val line = reader.readLine() ?: break
                    if (line.isNotBlank()) {
                        wasReading = true
                        onLine(line)
                    }
                }
            } catch (_: Exception) {
                // 读失败按断开处理，走下面的关闭与重连。
            }
            closeSocket()
            if (wasReading || running) onDisconnected()
            if (!running) break
            sleepInterruptibly(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    @SuppressLint("MissingPermission")
    private fun tryConnect(): BluetoothSocket? {
        return try {
            @Suppress("DEPRECATION")
            val adapter = BluetoothAdapter.getDefaultAdapter() ?: return null
            @Suppress("DEPRECATION")
            val device = adapter.getRemoteDevice(macAddress)
            // 发现中连接经典蓝牙更慢也更容易失败，连之前先停掉发现。
            runCatching { adapter.cancelDiscovery() }
            val candidate = device.createRfcommSocketToServiceRecord(SPP_UUID)
            candidate.connect()
            candidate
        } catch (_: Exception) {
            null
        }
    }

    private fun closeSocket() {
        val current = socket
        socket = null
        runCatching { current?.close() }
    }

    private fun sleepInterruptibly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            // stop() 唤醒后由 running 判断退出。
        }
    }

    private companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val FIRST_BACKOFF_MS = 1_000L
        private const val MAX_BACKOFF_MS = 10_000L
    }
}
