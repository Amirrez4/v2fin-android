package com.v2fin.app.data.remote

import java.io.FilterOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory

/**
 * Lightweight TLS ClientHello fragmenting [SocketFactory] for pre-VPN authentication and
 * encrypted bootstrap fetches inside Iran.
 *
 * Iranian DPI typically resets direct HTTPS connections (`Connection reset`) by inspecting
 * the plaintext SNI in the first TCP packet (TLS Handshake record `0x16 0x03 ...`).
 * Splitting only that initial ClientHello record into small TCP segments with `TCP_NODELAY`
 * prevents naive SNI inspection while keeping full TLS certificate validation intact and
 * adding zero overhead to subsequent payload traffic.
 */
class FragmentingSocketFactory(
    private val delegate: SocketFactory = getDefault(),
    private val chunkSize: Int = 16,
    private val chunkDelayMs: Long = 8L
) : SocketFactory() {

    override fun createSocket(): Socket = FragmentingSocket(chunkSize, chunkDelayMs)

    override fun createSocket(host: String, port: Int): Socket =
        wrap(delegate.createSocket(host, port))

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        wrap(delegate.createSocket(host, port, localHost, localPort))

    override fun createSocket(host: InetAddress, port: Int): Socket =
        wrap(delegate.createSocket(host, port))

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        wrap(delegate.createSocket(address, port, localAddress, localPort))

    private fun wrap(socket: Socket): Socket {
        runCatching { socket.tcpNoDelay = true }
        return socket
    }

    private class FragmentingSocket(
        private val chunkSize: Int,
        private val chunkDelayMs: Long
    ) : Socket() {
        @Volatile
        private var wrappedOut: OutputStream? = null

        override fun getOutputStream(): OutputStream {
            val existing = wrappedOut
            if (existing != null) return existing
            val base = super.getOutputStream()
            val out = ClientHelloFragmentingOutputStream(this, base, chunkSize, chunkDelayMs)
            wrappedOut = out
            return out
        }
    }

    private class ClientHelloFragmentingOutputStream(
        private val socket: Socket,
        out: OutputStream,
        private val chunkSize: Int,
        private val chunkDelayMs: Long
    ) : FilterOutputStream(out) {

        private var fragmentedFirstTlsRecord = false

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (!fragmentedFirstTlsRecord && isTlsClientHello(b, off, len)) {
                fragmentedFirstTlsRecord = true
                runCatching { socket.tcpNoDelay = true }
                var cursor = off
                val end = off + len
                while (cursor < end) {
                    val step = minOf(chunkSize, end - cursor)
                    out.write(b, cursor, step)
                    out.flush()
                    cursor += step
                    if (cursor < end && chunkDelayMs > 0L) {
                        runCatching { Thread.sleep(chunkDelayMs) }
                    }
                }
                return
            }
            out.write(b, off, len)
        }

        private fun isTlsClientHello(b: ByteArray, off: Int, len: Int): Boolean {
            if (len < 40 || off + len > b.size) return false
            // TLS Handshake record (0x16), major version 0x03 (TLS 1.0..1.3 record header)
            return b[off] == 0x16.toByte() && b[off + 1] == 0x03.toByte()
        }
    }
}
