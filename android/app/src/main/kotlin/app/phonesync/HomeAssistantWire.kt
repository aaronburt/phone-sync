package app.phonesync

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode

enum class Sensor(
    val key: String,
    val title: Int,
    val english: String,
    val icon: String,
    val platform: String = "sensor",
    val deviceClass: String? = null,
    val unit: String? = null,
    val options: List<String>? = null,
) {
    BATTERY("battery", R.string.ha_battery, "Battery", "mdi:battery", deviceClass = "battery", unit = "%"),
    CHARGING("charging", R.string.ha_charging, "Charging", "mdi:battery-charging", platform = "binary_sensor", deviceClass = "battery_charging"),
    CHARGER(
        "charger_type", R.string.ha_charger, "Charger type", "mdi:power-plug",
        deviceClass = "enum", options = listOf("none", "ac", "usb", "wireless", "dock"),
    ),
    TEMPERATURE("battery_temperature", R.string.ha_temperature, "Battery temperature", "mdi:thermometer", deviceClass = "temperature", unit = "°C"),
    POWER_SAVE("power_save", R.string.ha_power_save, "Power save", "mdi:leaf", platform = "binary_sensor", deviceClass = "power"),
    DOZE("doze", R.string.ha_doze, "Doze", "mdi:sleep", platform = "binary_sensor"),
    INTERACTIVE("interactive", R.string.ha_interactive, "Interactive", "mdi:cellphone", platform = "binary_sensor"),
    APP_VERSION("app_version", R.string.ha_app_version, "App version", "mdi:cellphone-arrow-down"),
    ANDROID_VERSION("android_version", R.string.ha_android_version, "Android version", "mdi:android"),
    LAST_BOOT("last_boot", R.string.ha_last_boot, "Last boot", "mdi:restart", deviceClass = "timestamp"),
    NETWORK(
        "network_transport", R.string.ha_network, "Network transport", "mdi:network",
        deviceClass = "enum", options = listOf("wifi", "cellular", "ethernet", "vpn", "none"),
    ),
    STORAGE("storage_free", R.string.ha_storage, "Storage free", "mdi:harddisk", deviceClass = "data_size", unit = "GB"),
    RINGER(
        "ringer_mode", R.string.ha_ringer, "Ringer mode", "mdi:volume-high",
        deviceClass = "enum", options = listOf("normal", "vibrate", "silent"),
    ),
}

enum class Control(
    val key: String,
    val title: Int,
    val english: String,
    val icon: String,
    val platform: String,
    val action: String,
) {
    FIND_PHONE("find_phone", R.string.ha_find_phone, "Find my phone", "mdi:phone-ring", "switch", "ring"),
    VOLUME("volume_media", R.string.ha_volume, "Media volume", "mdi:volume-high", "number", "volume"),
    MIC_MUTE("mic_muted", R.string.ha_mic, "Microphone muted", "mdi:microphone-off", "switch", "mute"),
    REFRESH("refresh_discovery", R.string.ha_refresh, "Refresh discovery", "mdi:refresh", "button", "refresh"),
}

const val REFRESH_RESULT = "refresh_result"

sealed class HaCommand(val control: Control) {
    class Ring(val on: Boolean) : HaCommand(Control.FIND_PHONE)

    class Volume(val percent: Int) : HaCommand(Control.VOLUME)

    class Mute(val on: Boolean) : HaCommand(Control.MIC_MUTE)

    object Refresh : HaCommand(Control.REFRESH)
}

fun parseCommand(action: String, payload: String): HaCommand? {
    val value = payload.trim()
    val on = when (value.uppercase()) {
        "ON" -> true
        "OFF" -> false
        else -> null
    }
    return when (action) {
        "ring" -> on?.let { HaCommand.Ring(it) }
        "mute" -> on?.let { HaCommand.Mute(it) }
        "volume" -> value.toIntOrNull()?.takeIf { it in 0..100 }?.let { HaCommand.Volume(it) }
        "refresh" -> HaCommand.Refresh.takeIf { value.uppercase() == "PRESS" }
        else -> null
    }
}

class HaTopics(private val id: String) {
    val config = "homeassistant/device/satellite_$id/config"
    val availability = "satellite/$id/availability"
    val notifications = "satellite/$id/event/notification"

    val commands = "satellite/$id/cmd/"

    fun state(sensor: Sensor) = state(sensor.key)

    fun state(key: String) = "satellite/$id/state/$key"

    fun command(control: Control) = commands + control.action
}

class HaPhone(val name: String, val manufacturer: String, val model: String, val version: String, val android: String)

class HaDevice(val id: String, val name: String, val controls: Set<Control> = emptySet())

fun discovery(
    id: String,
    phone: HaPhone,
    sensors: Set<Sensor>,
    controls: Set<Control> = emptySet(),
    removed: Set<Control> = emptySet(),
): JSONObject {
    val topics = HaTopics(id)
    val components = JSONObject()
    for (sensor in Sensor.entries) {
        if (sensor !in sensors) {
            components.put(sensor.key, JSONObject().put("platform", sensor.platform))
            continue
        }
        val component = JSONObject()
            .put("platform", sensor.platform)
            .put("unique_id", "${id}_${sensor.key}")
            .put("name", sensor.english)
            .put("state_topic", topics.state(sensor))
            .put("entity_category", "diagnostic")
            .put("icon", sensor.icon)
        sensor.deviceClass?.let { component.put("device_class", it) }
        sensor.unit?.let { component.put("unit_of_measurement", it) }
        if (sensor == Sensor.BATTERY || sensor == Sensor.TEMPERATURE || sensor == Sensor.STORAGE) {
            component.put("state_class", "measurement")
        }
        sensor.options?.let { component.put("options", JSONArray(it)) }
        components.put(sensor.key, component)
    }
    for (control in Control.entries) {
        if (control in controls) {
            components.put(control.key, component(id, topics, control))
        } else if (control in removed) {
            components.put(control.key, JSONObject().put("platform", control.platform))
            if (control == Control.REFRESH) components.put(REFRESH_RESULT, JSONObject().put("platform", "sensor"))
        }
    }
    if (Control.REFRESH in controls) {
        components.put(
            REFRESH_RESULT,
            JSONObject()
                .put("platform", "sensor").put("unique_id", "${id}_$REFRESH_RESULT").put("name", "Refresh result")
                .put("state_topic", topics.state(REFRESH_RESULT)).put("entity_category", "diagnostic")
                .put("device_class", "enum").put("icon", "mdi:refresh-circle")
                .put("options", JSONArray(listOf("ok", "partial", "failed"))),
        )
    }
    return JSONObject()
        .put(
            "device",
            JSONObject()
                .put("identifiers", JSONArray().put("satellite_android_$id"))
                .put("name", phone.name)
                .put("manufacturer", phone.manufacturer)
                .put("model", phone.model)
                .put("sw_version", phone.version)
                .put("hw_version", phone.android),
        )
        .put("origin", JSONObject().put("name", "PhoneSync").put("sw_version", phone.version))
        .put("availability_topic", topics.availability)
        .put("qos", 1)
        .put("components", components)
}

private fun component(id: String, topics: HaTopics, control: Control): JSONObject {
    val component = JSONObject()
        .put("platform", control.platform)
        .put("unique_id", "${id}_${control.key}")
        .put("name", control.english)
        .put("command_topic", topics.command(control))
        .put("icon", control.icon)
    if (control.platform != "button") component.put("state_topic", topics.state(control.key))
    if (control == Control.REFRESH) component.put("entity_category", "config")
    if (control == Control.VOLUME) component.put("unit_of_measurement", "%").put("min", 0).put("max", 100).put("step", 5)
    return component
}

fun satelliteDevice(config: String): HaDevice? = runCatching {
    val device = JSONObject(config).getJSONObject("device")
    val identifier = device.getJSONArray("identifiers").getString(0)
    if (!identifier.startsWith("satellite_android_")) return null
    val components = JSONObject(config).optJSONObject("components")
    val controls = Control.entries.filter { components?.optJSONObject(it.key)?.has("command_topic") == true }
    HaDevice(identifier.removePrefix("satellite_android_"), device.getString("name"), controls.toSet())
}.getOrNull()

fun gigabytes(bytes: Long): String =
    BigDecimal(bytes.coerceAtLeast(0)).divide(BigDecimal(1_000_000_000L), 2, RoundingMode.HALF_UP).toPlainString()

fun updateDue(changed: Boolean, sinceSentMs: Long?, sinceTriedMs: Long?): Boolean = when {
    sinceTriedMs != null && sinceTriedMs < 30_000 -> false
    sinceSentMs == null -> true
    else -> changed || sinceSentMs >= 300_000
}
