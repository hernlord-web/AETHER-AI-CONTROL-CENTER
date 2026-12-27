package com.aether.controlcenter

import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import org.robolectric.Shadows

/**
 * Flushes pending global snapshot writes before a Robolectric test returns.
 *
 * Compose delivers state writes through `Snapshot.sendApplyNotifications()`. On a device that
 * happens from `GlobalSnapshotManager` on the next Choreographer frame, but a Robolectric test
 * runs with a paused main looper and no frames are produced after the test body ends. A write
 * made while the Activity was alive (IME / window state touched by `MainActivity`'s composition)
 * then stays in the global snapshot's modified set, and the next Compose UI test in the same JVM
 * sees `Snapshot.current.hasPendingChanges() == true` inside `waitForIdle()` forever, failing
 * with `AppNotIdleException: Compose did not get idle`.
 *
 * Call this from the main thread after the Activity has been created and destroyed.
 */
fun flushPendingSnapshotApplyNotifications() {
    val mainLooper = Looper.getMainLooper()
    check(Looper.myLooper() == mainLooper) {
        "flushPendingSnapshotApplyNotifications() must run on the main thread"
    }
    // Let any main-looper work queued by the test body (destroy callbacks, recomposer effects)
    // run first, then apply whatever snapshot writes it left behind and drain the follow-ups.
    Shadows.shadowOf(mainLooper).idle()
    Snapshot.sendApplyNotifications()
    Shadows.shadowOf(mainLooper).idle()
}
