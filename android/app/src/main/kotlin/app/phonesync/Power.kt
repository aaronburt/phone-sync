package app.phonesync

enum class Mode { AUTO, TRIGGER, ALWAYS }

enum class Level { SLEEP, LIVE, HELD }

const val LOW_BATTERY_PERCENT = 20

fun powerLevel(mode: Mode, plugged: Boolean, percent: Int?, saver: Boolean, screenOn: Boolean): Level = when {
    mode == Mode.ALWAYS -> Level.HELD
    mode == Mode.TRIGGER -> Level.SLEEP
    plugged -> Level.HELD
    saver || (percent != null && percent <= LOW_BATTERY_PERCENT) -> Level.SLEEP
    screenOn -> Level.LIVE
    else -> Level.SLEEP
}
