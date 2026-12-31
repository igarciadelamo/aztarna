package es.igarciadelamo.aztarna.core.update

import android.app.Activity

/** How the update flow ended, as far as the screen needs to know. */
enum class UpdateLaunch {
    /** Play is showing the update dialog, or the store page was opened as a fallback. */
    STARTED,

    /** Play said there is nothing to install and the store cannot be opened. */
    FAILED,
}

interface AppUpdateLauncher {
    /**
     * Starts the Google Play In-App Update flow: `IMMEDIATE` for a forced update (it blocks the app
     * until it installs), `FLEXIBLE` for a suggestion.
     *
     * The app is not distributed through Play on every install (debug builds, sideloading), where
     * the in-app flow is unavailable; in that case the listing is opened instead, so the forced
     * screen always has a way forward.
     */
    suspend fun start(activity: Activity, immediate: Boolean): UpdateLaunch
}
