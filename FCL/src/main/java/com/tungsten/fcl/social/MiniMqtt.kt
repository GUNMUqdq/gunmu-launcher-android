package com.tungsten.fcl.social

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocketFactory

/**
 * 极简 MQTT 3.1.1 客户端（纯 Java Socket/SSLSocket 实现，无第三方库）：
 * - 默认 TLS 8883，失败自动切换 TCP 1883，自动重连（退避 + 端点轮换）；
 * - cleanSession=true + onConnected 回调里重放订阅，支持 LWT 遗嘱离线消息；
 * - 单写锁保证数据包不交叉损坏，支持 QoS0/1 发布与订阅（收到 QoS1 自动回 PUBACK）。
 */
class MiniMqtt(
    private val clientId: String,
    private val willTopic: String,
    private val willPayload: ByteArray,
    private val listener: Listener
) {
    interface Listener {
        fun onConnected(client: MiniMqtt)
        fun onDisconnected()
        fun onMessage(topic: String, payload: ByteArray, retained: Boolean)
    }

    private data class Endpoint(val host: String, val port: Int, val ssl: Boolean)

    private val endpoints = listOf(
        Endpoint("broker.emqx.io", 8883, true),
        Endpoint("broker.emqx.io", 1883, false)
    )
    private val endpointIndex = AtomicInteger(0)
    private val packetIds = AtomicInteger(1)
    private val writeQueue = ArrayBlockingQueue<ByteArray>(512)
    private val writeLock = Object()
    private val desiredFilters = java.util.concurrent.CopyOnWriteArraySet<String>()

    @Volatile
    private var running = true

    @Volatile
    private var socket: Socket? = null

    @Volatile
    var connected: Boolean = false
        private set

    private val pingExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "GunMuMQTT-Ping").apply { isDaemon = true }
    }

    init {
        val t = Thread({ runLoop() }, "GunMuMQTT-Net")
        t.isDaemon = true
        t.start()

        pingExecutor.scheduleWithFixedDelay({
            try {
                if (connected && System.currentTimeMillis() - lastWriteAt > 12_000) {
                    offerPacket(byteArrayOf(0xC0.toByte(), 0x00))
                }
            } catch (_: Throwable) {
            }
        }, 15, 15, TimeUnit.SECONDS)
    }

    private var lastWriteAt = System.currentTimeMillis()

    private fun nextPacketId(): Int =
        packetIds.updateAndGet { if (it >= 65535) 1 else it + 1 }

    fun publish(topic: String, payload: ByteArray, qos: Int = 1, retain: Boolean = false) {
        if (!running) return
        try {
            val body = ByteArrayOutputStream()
            val tb = topic.toByteArray(StandardCharsets.UTF_8)
            body.write(tb.size shr 8)
            body.write(tb.size and 0xFF)
            body.write(tb)
            if (qos > 0) {
                val id = nextPacketId()
                body.write(id shr 8)
                body.write(id and 0xFF)
            }
            body.write(payload)
            val header = (0x30 or (qos shl 1) or (if (retain) 1 else 0)).toByte()
            offerPacket(fixedPacket(header.toInt() and 0xFF, body.toByteArray()))
        } catch (_: Throwable) {
        }
    }

    fun subscribe(filter: String) {
        desiredFilters.add(filter)
        try {
            sendSubscribeFrame(filter)
        } catch (_: Throwable) {
        }
    }

    fun unsubscribe(filter: String) {
        desiredFilters.remove(filter)
        if (connected) {
            try {
                val body = ByteArrayOutputStream()
                val id = nextPacketId()
                body.write(id shr 8)
                body.write(id and 0xFF)
                writeUtf(body, filter)
                offerPacket(fixedPacket(0xA2, body.toByteArray()))
            } catch (_: Throwable) {
            }
        }
    }

    private fun sendSubscribeFrame(filter: String) {
        if (!connected) return
        val body = ByteArrayOutputStream()
        val id = nextPacketId()
        body.write(id shr 8)
        body.write(id and 0xFF)
        writeUtf(body, filter)
        body.write(1) // requested QoS 1
        offerPacket(fixedPacket(0x82, body.toByteArray()))
    }

    private fun writeUtf(out: ByteArrayOutputStream, s: String) {
        val b = s.toByteArray(StandardCharsets.UTF_8)
        out.write(b.size shr 8)
        out.write(b.size and 0xFF)
        out.write(b)
    }

    private fun fixedPacket(typeAndFlags: Int, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(typeAndFlags)
        var rem = body.size
        do {
            var digit = rem % 128
            rem /= 128
            if (rem > 0) digit = digit or 0x80
            out.write(digit)
        } while (rem > 0)
        out.write(body)
        return out.toByteArray()
    }

    private fun offerPacket(bytes: ByteArray) {
        // 队列满时丢弃最早的包防内存膨胀（MQTT 重连后订阅与 retained 状态会重建）
        if (!writeQueue.offer(bytes)) {
            writeQueue.poll()
            writeQueue.offer(bytes)
        }
    }

    fun stop() {
        running = false
        pingExecutor.shutdownNow()
        closeQuietly(socket)
    }

    private fun closeQuietly(s: Socket?) {
        try {
            s?.close()
        } catch (_: Throwable) {
        }
    }

    private fun runLoop() {
        var backoffMs = 2000L
        while (running) {
            var s: Socket? = null
            try {
                val ep = endpoints[endpointIndex.getAndIncrement() % endpoints.size]
                val raw = Socket()
                s = raw
                raw.tcpNoDelay = true
                raw.keepAlive = true
                raw.connect(InetSocketAddress(ep.host, ep.port), 10_000)
                raw.soTimeout = 70_000
                val connectedSocket: Socket = if (ep.ssl) {
                    val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                        .createSocket(raw, ep.host, ep.port, true) as javax.net.ssl.SSLSocket
                    ssl
                } else raw
                s = connectedSocket
                socket = connectedSocket

                val input = DataInputStream(connectedSocket.getInputStream())
                val output = DataOutputStream(connectedSocket.getOutputStream())

                // CONNECT（同步直连写出，尚未标记 connected）
                val vh = ByteArrayOutputStream()
                writeUtf(vh, "MQTT")
                vh.write(4)
                vh.write(0x2E) // cleanSession=1, willFlag=1, willQoS=1, willRetain=1
                vh.write(0)
                vh.write(45) // keepalive 45s
                val pl = ByteArrayOutputStream()
                writeUtf(pl, clientId)
                writeUtf(pl, willTopic)
                writeUtf(pl, String(willPayload, StandardCharsets.UTF_8))
                val connectPacket = fixedPacket(0x10, vh.toByteArray() + pl.toByteArray())
                synchronized(writeLock) {
                    output.write(connectPacket)
                    output.flush()
                }

                // CONNACK
                val b1 = input.read()
                if (b1 != 0x20) throw IOException("Bad CONNACK header: $b1")
                val ackLen = readRemainingLength(input)
                if (ackLen < 2) throw IOException("Bad CONNACK len")
                val ackBody = ByteArray(ackLen)
                input.readFully(ackBody)
                if (ackBody[1].toInt() != 0) throw IOException("CONNACK refused: ${ackBody[1]}")

                connected = true
                backoffMs = 2000L
                // 保留断线期间排队的消息（好友申请/私聊均为 retained 发布，重连后自动补发）
                // 重放订阅
                for (filter in desiredFilters) {
                    sendSubscribeFrame(filter)
                }
                try {
                    listener.onConnected(this)
                } catch (_: Throwable) {
                }

                // 当前连接的写线程
                val writerThread = Thread({
                    try {
                        while (running && connected && socket === connectedSocket) {
                            val packet = writeQueue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                            synchronized(writeLock) {
                                output.write(packet)
                                output.flush()
                                lastWriteAt = System.currentTimeMillis()
                            }
                        }
                    } catch (_: Throwable) {
                        closeQuietly(connectedSocket)
                    }
                }, "GunMuMQTT-Writer")
                writerThread.isDaemon = true
                writerThread.start()

                var lastMsgAt = System.currentTimeMillis()
                // 读循环（本线程）
                while (running && socket === connectedSocket) {
                    val header = input.read()
                    if (header < 0) throw EOFException("MQTT EOF")
                    val remLen = readRemainingLength(input)
                    if (remLen < 0 || remLen > 2 * 1024 * 1024) throw IOException("Bad remLen: $remLen")
                    val body = ByteArray(remLen)
                    if (remLen > 0) input.readFully(body)
                    lastMsgAt = System.currentTimeMillis()

                    val type = header shr 4
                    when (type) {
                        3 -> { // PUBLISH
                            if (remLen < 2) continue
                            val tLen = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
                            if (tLen <= 0 || 2 + tLen > remLen) continue
                            val topic = String(body, 2, tLen, StandardCharsets.UTF_8)
                            val qos = (header shr 1) and 0x03
                            var offset = 2 + tLen
                            if (qos > 0) {
                                if (offset + 2 > remLen) continue
                                val pid = ((body[offset].toInt() and 0xFF) shl 8) or (body[offset + 1].toInt() and 0xFF)
                                offset += 2
                                if (qos == 1) {
                                    try {
                                        synchronized(writeLock) {
                                            output.write(byteArrayOf(0x40, 0x02, (pid shr 8).toByte(), (pid and 0xFF).toByte()))
                                            output.flush()
                                        }
                                    } catch (_: Throwable) {
                                    }
                                }
                            }
                            val payload = if (offset < remLen) body.copyOfRange(offset, remLen) else ByteArray(0)
                            try {
                                listener.onMessage(topic, payload, (header and 0x01) != 0)
                            } catch (_: Throwable) {
                            }
                        }
                        14 -> throw IOException("Server DISCONNECT") // DISCONNECT
                        else -> {
                            // PINGRESP / SUBACK / PUBACK / UNSUBACK 忽略即可
                        }
                    }
                }
            } catch (_: Throwable) {
                // 断线或异常：进入重连流程
            } finally {
                connected = false
                closeQuietly(s)
                socket = null
                try {
                    listener.onDisconnected()
                } catch (_: Throwable) {
                }
            }
            if (!running) break
            try {
                Thread.sleep(backoffMs)
            } catch (_: InterruptedException) {
            }
            backoffMs = (backoffMs * 3 / 2).coerceAtMost(20_000L)
        }
    }

    private fun readRemainingLength(input: DataInputStream): Int {
        var multiplier = 1
        var value = 0
        var count = 0
        while (true) {
            val digit = input.read()
            if (digit < 0) throw EOFException("EOF in remaining length")
            value += (digit and 127) * multiplier
            if ((digit and 128) == 0) break
            multiplier *= 128
            count++
            if (count > 3) throw IOException("Malformed remaining length")
        }
        return value
    }
}
