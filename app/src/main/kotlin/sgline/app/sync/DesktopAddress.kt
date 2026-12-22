package sgline.app.sync

import java.net.URI
import java.net.URISyntaxException

/** Accept only a numeric private IPv4 origin, without resolving a hostname. */
internal fun desktopAddress(input: String): URI {
    val address = try {
        URI(input.trim())
    } catch (_: URISyntaxException) {
        throw IllegalArgumentException("請輸入電腦顯示的區網網址")
    }
    val host = address.host.orEmpty()
    require(address.scheme == "http" && address.rawUserInfo == null &&
        address.rawPath in listOf("", "/") && address.rawQuery == null && address.rawFragment == null &&
        (address.rawAuthority == host ||
            (address.port in 1..65535 && address.rawAuthority == "$host:${address.port}"))) {
        "請輸入電腦顯示的區網網址"
    }
    val octets = host.split('.').map { part ->
        val number = part.toIntOrNull()
        require(number != null && number in 0..255 && number.toString() == part) { "請使用電腦的區網 IPv4 位址" }
        number
    }
    require(octets.size == 4 && (octets[0] == 10 ||
        octets[0] == 172 && octets[1] in 16..31 || octets[0] == 192 && octets[1] == 168)) {
        "請使用電腦的區網 IPv4 位址"
    }
    val port = if (address.port == -1) 47823 else address.port
    return URI("http", null, host, port, "/", null, null)
}
