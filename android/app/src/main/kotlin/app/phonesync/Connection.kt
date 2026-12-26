package app.phonesync

private val HOST = Regex("[A-Za-z0-9.-]+")
private const val DEFAULT_RELAY_PORT = 8883
const val DEFAULT_PREFIX = "phonesync"

fun parsePort(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 1..65535 }

fun parseHost(text: String): String? = text.trim().takeIf { HOST.matches(it) }

fun parseRelayAddress(text: String): Pair<String, Int>? {
    val address = text.trim().removePrefix("mqtts://").trimEnd('/')
    val colon = address.lastIndexOf(':')
    val host = parseHost(if (colon < 0) address else address.substring(0, colon)) ?: return null
    val port = if (colon < 0) DEFAULT_RELAY_PORT else parsePort(address.substring(colon + 1)) ?: return null
    return host to port
}

fun parseRelayPrefix(text: String): String? {
    val prefix = text.trim().trim('/')
    if (prefix.any { it == '+' || it == '#' || it == '\n' || it == '\r' }) return null
    return prefix.ifEmpty { DEFAULT_PREFIX }
}
