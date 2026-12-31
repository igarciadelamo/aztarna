package es.igarciadelamo.aztarna.core.update

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import com.google.android.play.core.ktx.requestAppUpdateInfo
import com.google.android.gms.tasks.Task
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Play In-App Updates (PRODUCT.md §5). Play owns the flow's UI; the app only picks the type and
 * completes a flexible download once it has arrived.
 *
 * Every Play call can fail outside a Play install (debug builds, sideloaded APKs, emulators without
 * Play). That is not an error to show: the listing is opened instead, so "update" always does
 * something.
 */
@Singleton
class PlayAppUpdateLauncher @Inject constructor(
    @ApplicationContext private val context: Context,
) : AppUpdateLauncher {

    private val manager: AppUpdateManager by lazy { AppUpdateManagerFactory.create(context) }

    private val installListener = InstallStateUpdatedListener { state ->
        if (state.installStatus() == InstallStatus.DOWNLOADED) {
            // A flexible update downloads silently; completing it installs and restarts the app.
            manager.completeUpdate()
        }
    }

    private var listening = false

    override suspend fun start(activity: Activity, immediate: Boolean): UpdateLaunch {
        val info = try {
            manager.requestAppUpdateInfo()
        } catch (_: Exception) {
            // No Play, no network, a sideloaded build: there is still a listing to open.
            return openListing()
        }
        if (info.updateAvailability() != UpdateAvailability.UPDATE_AVAILABLE) return openListing()

        val type = if (immediate) AppUpdateType.IMMEDIATE else AppUpdateType.FLEXIBLE
        if (!info.isUpdateTypeAllowed(type)) return openListing()

        listenForDownload()
        val options = AppUpdateOptions.newBuilder(type).build()
        val started = manager.startUpdateFlow(info, activity, options).awaitOrNull()
        return if (started == null) openListing() else UpdateLaunch.STARTED
    }

    private fun listenForDownload() {
        if (listening) return
        listening = true
        manager.registerListener(installListener)
    }

    private fun openListing(): UpdateLaunch {
        val market = Intent(
            Intent.ACTION_VIEW,
            "market://details?id=${context.packageName}".toUri(),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val web = Intent(
            Intent.ACTION_VIEW,
            "https://play.google.com/store/apps/details?id=${context.packageName}".toUri(),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(market)
            UpdateLaunch.STARTED
        } catch (_: ActivityNotFoundException) {
            try {
                context.startActivity(web)
                UpdateLaunch.STARTED
            } catch (_: ActivityNotFoundException) {
                UpdateLaunch.FAILED
            }
        }
    }
}

/** Play's tasks are not coroutines: this waits for one without leaking a thread. Null on failure. */
private suspend fun <T> Task<T>.awaitOrNull(): T? = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { task ->
        val value = if (task.isSuccessful) task.result else null
        if (continuation.isActive) continuation.resume(value)
    }
}
