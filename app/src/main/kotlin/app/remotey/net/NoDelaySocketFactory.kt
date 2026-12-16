package app.remotey.net

import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory

/**
 * Plain sockets with TCP_NODELAY. Key presses are tiny messages, and Nagle's algorithm would hold
 * each one back to see whether more data follows.
 */
object NoDelaySocketFactory : SocketFactory() {
    private val system: SocketFactory = getDefault()

    override fun createSocket(): Socket = system.createSocket().noDelay()

    override fun createSocket(host: String, port: Int): Socket = system.createSocket(host, port).noDelay()

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        system.createSocket(host, port, localHost, localPort).noDelay()

    override fun createSocket(host: InetAddress, port: Int): Socket = system.createSocket(host, port).noDelay()

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        system.createSocket(address, port, localAddress, localPort).noDelay()

    private fun Socket.noDelay() = apply { tcpNoDelay = true }
}
