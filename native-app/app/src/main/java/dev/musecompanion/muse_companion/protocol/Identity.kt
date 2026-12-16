package dev.musecompanion.muse_companion.protocol

import java.security.SecureRandom

/** Stable device identity — port of identity.dart. */

const val NODE_ID_PREFIX = "homelink-"
const val BLE_NAME_PREFIX = "MuseGadget"

private val MAC_RE = Regex("^[0-9a-f]{2}(:[0-9a-f]{2}){5}$")

class Identity(val mac: String) {
    /** Last six hex digits, shared by the node id and BLE name. */
    val suffix: String get() = mac.replace(":", "").substring(6)

    val nodeId: String get() = "$NODE_ID_PREFIX$suffix"

    val deviceId: String get() = "hatch-link:$mac"

    val bleName: String get() = "$BLE_NAME_PREFIX${suffix.uppercase()}"
}

fun isValidIdentityMac(mac: String): Boolean = MAC_RE.matches(mac)

/** Generate a random unicast, locally administered MAC-shaped value. */
fun generateMac(): String {
    val random = SecureRandom()
    val octets = IntArray(6) { random.nextInt(256) }
    octets[0] = (octets[0] and 0xfc) or 0x02
    return octets.joinToString(":") { it.toString(16).padStart(2, '0') }
}
