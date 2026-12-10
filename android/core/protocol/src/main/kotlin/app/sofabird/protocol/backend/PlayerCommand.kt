package app.sofabird.protocol.backend

import app.sofabird.protocol.model.ResumeChoice
import app.sofabird.protocol.model.TrackKind

/** Player commands, transport-agnostic. See protocol/README.md "Player commands: `cmd`". */
sealed class PlayerCommand {
    /** Resume, or start the given playlist item. */
    data class Play(val plId: Int? = null) : PlayerCommand()
    data object Pause : PlayerCommand()
    data object TogglePause : PlayerCommand()
    data object Stop : PlayerCommand()
    data object Next : PlayerCommand()
    data object Prev : PlayerCommand()

    /** Absolute seek, seconds. */
    data class SeekTo(val seconds: Long) : PlayerCommand()

    /** Relative seek, seconds (negative = backwards). */
    data class SeekBy(val delta: Long) : PlayerCommand()

    /** VLC volume 0..512. */
    data class SetVolume(val value: Int) : PlayerCommand()
    data class VolumeBy(val delta: Int) : PlayerCommand()
    data class Mute(val on: Boolean) : PlayerCommand()

    data class Rate(val value: Double) : PlayerCommand()

    /** `id = -1` disables the track. */
    data class SelectTrack(val kind: TrackKind, val id: Int) : PlayerCommand()

    data class Chapter(val index: Int) : PlayerCommand()
    data class ChapterBy(val delta: Int) : PlayerCommand()
    data class Title(val index: Int) : PlayerCommand()

    /** Audio/subtitle delay in seconds. */
    data class Delay(val kind: TrackKind, val seconds: Double) : PlayerCommand()

    /** `on = null` toggles. */
    data class Fullscreen(val on: Boolean? = null) : PlayerCommand()
    data class Aspect(val value: String) : PlayerCommand()

    data class Open(
        val uri: String,
        val enqueue: Boolean = false,
        val subtitle: String? = null,
        val audioTrack: Int? = null,
        val subtitleTrack: Int? = null,
    ) : PlayerCommand()

    data class PlaylistRemove(val plId: Int) : PlayerCommand()
    data object PlaylistClear : PlayerCommand()

    data class Random(val on: Boolean) : PlayerCommand()
    data class Loop(val on: Boolean) : PlayerCommand()
    data class Repeat(val on: Boolean) : PlayerCommand()

    /** Start VLC (optionally with a file) on the preferred monitor. */
    data class Launch(val uri: String? = null) : PlayerCommand()
    data object Quit : PlayerCommand()

    /** Companion `history`: answer the resume prompt (`state.resume`). */
    data class Resume(val choice: ResumeChoice) : PlayerCommand()

    /** Companion `history`: hide the next-episode offer (`state.next`). */
    data object DismissNext : PlayerCommand()
}

/** System-level commands; each needs the corresponding capability. */
sealed class SystemCommand {
    /**
     * Move the VLC window to a monitor and remember it as the preferred one (when VLC is closed the
     * companion only remembers it). [displayId] is the stable `id` from `listDisplays`.
     */
    data class MoveToDisplay(val displayId: String) : SystemCommand()

    /** Only remember the monitor VLC opens on; `null` = the companion does not manage the VLC window. */
    data class PreferredDisplay(val displayId: String?) : SystemCommand()
    data object ListDisplays : SystemCommand()
    data class KeepAwake(val on: Boolean) : SystemCommand()
    data class DisplayPower(val on: Boolean) : SystemCommand()
    data object Sleep : SystemCommand()

    /**
     * The sleep timer: in [minutes], or at the end of what plays ([endOfItem]); then pause, and with [sleepPc] put the PC
     * to sleep. Neither — off.
     */
    data class SleepTimer(val minutes: Int? = null, val endOfItem: Boolean = false, val sleepPc: Boolean = false) : SystemCommand()
    data object Shutdown : SystemCommand()

    /** Read every media folder of the library again now, network folders too (`libraryRescan` capability). */
    data object LibraryRescan : SystemCommand()

    /** `""` = default device. */
    data class AudioDevice(val id: String) : SystemCommand()
    data class SystemVolume(
        val value: Int? = null,
        val delta: Int? = null,
        val mute: Boolean? = null,
    ) : SystemCommand()

    /**
     * Stream another computer's screen to the TV with Moonlight: [app] (default "Desktop") from [host] (default the
     * first computer paired in Moonlight). VLC is paused first.
     */
    data class MoonlightStart(val host: String? = null, val app: String? = null) : SystemCommand()

    /** End the Moonlight stream on the TV. */
    data object MoonlightStop : SystemCommand()

    /**
     * The computers paired in Moonlight on the PC and their apps (answered with data: [PlayerBackend.moonlightHosts]);
     * with [refresh] the companion asks each computer for its apps first (up to ~15 s for one that is off).
     */
    data class MoonlightHosts(val refresh: Boolean = false) : SystemCommand()

    /**
     * Show a YouTube video on the TV: [url] is a link or the text the YouTube app shares; the companion keeps only the
     * video id, playlist and start time. VLC is paused first.
     */
    data class YouTubeOpen(val url: String) : SystemCommand()

    /** Block ads on YouTube with uBlock Origin in the TV browser (an open one restarts where it was). */
    data class YouTubeAdBlock(val on: Boolean) : SystemCommand()

    /** Skip sponsor segments with SponsorBlock in the TV browser (an open one restarts where it was). */
    data class YouTubeSponsorBlock(val on: Boolean) : SystemCommand()

    /** Control YouTube on the TV; [time] (seconds) only for [YouTubeAction.SEEK]. */
    /** [value]: the subtitle code for [YouTubeAction.CAPTIONS] (`""` — off), the level for [YouTubeAction.QUALITY]. */
    data class YouTube(val action: YouTubeAction, val time: Double? = null, val value: String? = null) : SystemCommand()
}

enum class YouTubeAction(val wire: String) {
    PLAY("play"),
    PAUSE("pause"),
    TOGGLE("toggle"),
    SEEK("seek"),
    NEXT("next"),
    PREVIOUS("previous"),

    /** YouTube's fullscreen player key, should the automatic one not have happened. */
    FULLSCREEN("fullscreen"),

    /** The ad's "Skip" button (only while [app.sofabird.protocol.model.YouTubeState.adSkippable]). */
    SKIP_AD("skipAd"),
    CLOSE("close"),

    /** Show the subtitles with this code, or none (`""`): needs the TV extension 1.1. */
    CAPTIONS("captions"),

    /** Play in this quality (one of [app.sofabird.protocol.model.YouTubeState.qualities]). */
    QUALITY("quality"),
}
