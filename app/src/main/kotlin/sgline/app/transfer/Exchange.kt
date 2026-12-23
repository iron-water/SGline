package sgline.app.transfer

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import sgline.app.i18n.UiLanguage
import java.io.Closeable
import java.net.Inet4Address

internal fun transferAssets(language: UiLanguage, read: (String) -> ByteArray) =
    TRANSFER_ASSETS.mapValues { (_, asset) ->
        read(if (asset.file == "index.html" && language == UiLanguage.English) "index-en.html" else asset.file)
    }

class Exchange(
    context: Context,
    private val receive: (ByteArray, String, Boolean) -> Unit,
    private val send: (String) -> ByteArray,
    private val language: UiLanguage = UiLanguage.Chinese,
) : Closeable {
    private val appContext = context.applicationContext
    private var server: TransferServer? = null

    @get:Synchronized
    val code: String get() = server?.code.orEmpty()

    @Synchronized
    fun start(): String {
        server?.let {
            if (it.code.isNotEmpty()) return it.url
            it.close()
        }
        val assets = transferAssets(language) { file -> appContext.assets.open("transfer/$file").use { it.readBytes() } }
        return TransferServer(findLan(), assets, receive, send).also { server = it }.url
    }

    @Synchronized
    override fun close() {
        server?.close()
        server = null
    }

    @Suppress("DEPRECATION") // Snapshot on explicit open, including an offline Wi-Fi connection.
    private fun findLan(): LanAddress? {
        val manager = appContext.getSystemService(ConnectivityManager::class.java) ?: return null
        val networks = listOfNotNull(manager.activeNetwork) + manager.allNetworks
        for (network in networks.distinct()) {
            val caps = manager.getNetworkCapabilities(network) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            ) continue
            val links = manager.getLinkProperties(network)?.linkAddresses.orEmpty()
            for (link in links) {
                val address = link.address as? Inet4Address ?: continue
                if (address.isSiteLocalAddress && link.prefixLength in 1..32) {
                    return LanAddress(address, link.prefixLength)
                }
            }
        }
        return null
    }
}
