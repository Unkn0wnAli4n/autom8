package dev.autom8

/**
 * Which edition this build is. Both come from the same code: "github" has everything and updates itself from the GitHub
 * releases; "play" is what Google Play allows and is updated by Play. Features Play doesn't allow ask here, so they are
 * left out of the Play build instead of failing in it.
 */
object Edition {
    val play: Boolean get() = BuildConfig.STORE == "play"
    /** Downloads and installs its own updates (Play updates the Play build). */
    val selfUpdate: Boolean get() = !play && BuildConfig.UPDATE_REPO.isNotEmpty()
    /** Puts the watch app on a watch over wireless debugging (on Play the watch app comes from Play). */
    val watchInstall: Boolean get() = !play
    /** Sends and reads text messages (Play only allows that for default SMS apps). */
    val sms: Boolean get() = !play
    /** Reads the call log for who called (Play only allows that for default phone apps). */
    val callLog: Boolean get() = !play
    /** An AI choosing taps through the accessibility service (Play's accessibility policy forbids autonomous agents). */
    val aiScreenAgent: Boolean get() = !play
    /** Shown when an add-on or automation asks for something this edition leaves out. */
    const val MISSING = "This isn't available in this version of Autom8"
    /** Functions that reach into other apps' internals (their services, and writing to their shared data): not in the Play build. */
    val PLAY_OFF = setOf("android.service", "android.insert", "android.update", "android.delete", "android.call")
    fun allows(path: String) = !play || path !in PLAY_OFF
}
