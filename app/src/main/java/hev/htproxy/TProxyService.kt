package hev.htproxy

object TProxyService {
    var isLoaded: Boolean = false
        private set
    var loadError: String? = null
        private set

    init {
        try {
            System.loadLibrary("hev-socks5-tunnel")
            isLoaded = true
        } catch (e: UnsatisfiedLinkError) {
            isLoaded = false
            loadError = e.message ?: "libhev-socks5-tunnel.so not found"
        }
    }

    external fun TProxyStartService(config_path: String, fd: Int): Boolean
    external fun TProxyStopService(): Boolean
    external fun TProxyIsRunning(): Boolean
    external fun TProxyGetStats(): LongArray
}
