package dev.musecompanion.muse_companion.data

/** Friendly tool labels — port of agent_status.dart's toolLabel. */

val LABELED_TOOL_NAMES = setOf(
    "take_photo", "speak_text", "get_device_health", "get_location",
    "list_notifications", "set_alarm", "set_timer", "show_notification",
    "open_url", "launch_app", "vibrate", "get_clipboard", "set_clipboard",
    "toggle_flashlight", "usb_list_devices", "usb_list_volumes",
    "usb_list_files", "usb_serial_list",
)

fun hasToolLabel(toolName: String): Boolean = toolName in LABELED_TOOL_NAMES

private fun shortText(value: String, max: Int = 60): String {
    if (value.length <= max) return value
    return value.substring(0, max - 1).trimEnd() + "…"
}

fun toolLabel(toolName: String, args: Map<String, Any?> = emptyMap()): String? {
    if (!hasToolLabel(toolName) && args.isEmpty()) {
        // captions.dart only calls toolLabel when hasToolLabel is true.
        if (!hasToolLabel(toolName)) return null
    }
    val first = listOf(
        "command", "path", "query", "text", "url", "package", "name",
        "instruction",
    ).firstNotNullOfOrNull { key ->
        args[key]?.toString()?.ifEmpty { null }
    } ?: ""
    return when (toolName) {
        "take_photo" -> if (args["facing"]?.toString() == "front") {
            "Taking a selfie…"
        } else {
            "Taking a photo…"
        }
        "speak_text" -> "Speaking…"
        "get_device_health" -> "Checking device health…"
        "get_location" -> "Getting location…"
        "list_notifications" -> "Listing notifications…"
        "set_alarm" -> "Setting an alarm…"
        "set_timer" -> "Setting a timer…"
        "show_notification" -> "Showing a notification…"
        "open_url" -> "Opening ${shortText(first, 40)}…"
        "launch_app" -> "Opening ${shortText(first, 40)}…"
        "vibrate" -> "Vibrating…"
        "get_clipboard" -> "Reading the clipboard…"
        "set_clipboard" -> "Copying to the clipboard…"
        "toggle_flashlight" -> "Toggling the flashlight…"
        "usb_list_devices" -> "Listing USB devices…"
        "usb_list_volumes" -> "Browsing USB storage…"
        "usb_list_files" -> "Browsing ${shortText(first, 40)}…"
        "usb_serial_list" -> "Listing serial ports…"
        else -> if (first.isNotEmpty()) {
            "$toolName: ${shortText(first)}"
        } else {
            "Using $toolName…"
        }
    }
}

/** One-word category for a tool, for compact UI surfaces. */
fun toolShort(toolName: String): String {
    return when (toolName) {
        "take_photo" -> "Camera"
        "speak_text" -> "Voice"
        "get_device_health" -> "Device"
        "get_location" -> "Location"
        "list_notifications", "show_notification" -> "Notify"
        "set_alarm", "set_timer" -> "Clock"
        "open_url", "launch_app" -> "Open"
        "get_clipboard", "set_clipboard" -> "Paste"
        "usb_list_devices", "usb_list_volumes", "usb_list_files",
        "usb_serial_list" -> "USB"
        else -> if (toolName.length <= 8) {
            toolName.replaceFirstChar { it.uppercase() }
        } else {
            toolName.substring(0, 8).replaceFirstChar { it.uppercase() }
        }
    }
}
