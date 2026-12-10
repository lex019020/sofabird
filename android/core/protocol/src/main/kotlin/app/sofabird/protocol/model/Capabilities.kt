package app.sofabird.protocol.model

/** Capability flags as exchanged on the wire (`caps` in `welcome`). */
enum class Capability(val wire: String) {
    CURRENT_TRACK("currentTrack"),
    CHAPTER_NAMES("chapterNames"),
    AUDIO_DEVICES("audioDevices"),
    PUSH_EVENTS("pushEvents"),
    LAUNCH_VLC("launchVlc"),
    WINDOW_CONTROL("windowControl"),
    POWER("power"),
    SYSTEM_VOLUME("systemVolume"),
    METADATA("metadata"),
    BLUETOOTH("bluetooth"),

    /** Watch history, resume prompt and next-episode offer (companion). */
    HISTORY("history"),

    /** Movies and series of the PC's media folders with TMDB metadata (companion). */
    LIBRARY("library"),

    /** The phone can ask the PC to read every media folder again now (`sys libraryRescan`). */
    LIBRARY_RESCAN("libraryRescan"),

    /** The phone can play VLC's sound in its own headphones (WebSocket `/audio`; the PC mutes the TV meanwhile). */
    PHONE_AUDIO("phoneAudio"),

    /** Moonlight is installed on the PC: list its computers and apps, start/stop streaming one to the TV. */
    MOONLIGHT("moonlight"),

    /** A browser for YouTube on the PC: open a shared link on the TV and control it. */
    YOUTUBE("youtube"),

    /** The sleep timer: pause the TV (and maybe put the PC to sleep) after a while or at the end of what plays. */
    SLEEP_TIMER("sleepTimer"),

    /** The phone as a touchpad and keyboard for the PC (`input` messages). */
    INPUT("input");

    companion object {
        private val byWire = entries.associateBy { it.wire }
        fun fromWire(value: String): Capability? = byWire[value]
    }
}

/** Typed view over the set of capability strings. UI shows controls only when the flag is set. */
data class Capabilities(val flags: Set<Capability> = emptySet()) {
    val currentTrack: Boolean get() = Capability.CURRENT_TRACK in flags
    val chapterNames: Boolean get() = Capability.CHAPTER_NAMES in flags
    val audioDevices: Boolean get() = Capability.AUDIO_DEVICES in flags
    val pushEvents: Boolean get() = Capability.PUSH_EVENTS in flags
    val launchVlc: Boolean get() = Capability.LAUNCH_VLC in flags
    val windowControl: Boolean get() = Capability.WINDOW_CONTROL in flags
    val power: Boolean get() = Capability.POWER in flags
    val systemVolume: Boolean get() = Capability.SYSTEM_VOLUME in flags
    val metadata: Boolean get() = Capability.METADATA in flags
    val bluetooth: Boolean get() = Capability.BLUETOOTH in flags
    val history: Boolean get() = Capability.HISTORY in flags
    val library: Boolean get() = Capability.LIBRARY in flags
    val libraryRescan: Boolean get() = Capability.LIBRARY_RESCAN in flags
    val phoneAudio: Boolean get() = Capability.PHONE_AUDIO in flags
    val moonlight: Boolean get() = Capability.MOONLIGHT in flags
    val youtube: Boolean get() = Capability.YOUTUBE in flags
    val sleepTimer: Boolean get() = Capability.SLEEP_TIMER in flags
    val input: Boolean get() = Capability.INPUT in flags

    operator fun contains(capability: Capability): Boolean = capability in flags

    fun toWire(): List<String> = flags.map { it.wire }

    companion object {
        val NONE = Capabilities()

        fun fromWire(values: Collection<String>): Capabilities =
            Capabilities(values.mapNotNull { Capability.fromWire(it) }.toSet())

        fun of(vararg flags: Capability) = Capabilities(flags.toSet())
    }
}
