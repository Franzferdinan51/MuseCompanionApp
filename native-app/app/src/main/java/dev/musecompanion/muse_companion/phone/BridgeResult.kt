package dev.musecompanion.muse_companion.phone

/**
 * Callback shape replacing Flutter's MethodChannel.Result /
 * EventChannel.EventSink in the native port. The bridge code from
 * the Flutter build reports through this interface unchanged.
 */
interface BridgeResult {
    fun success(value: Any?)
    fun error(code: String, message: String?, details: Any?)
    fun notImplemented() {
        error("not_implemented", "not implemented", null)
    }
}
