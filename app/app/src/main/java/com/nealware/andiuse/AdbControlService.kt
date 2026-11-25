package com.nealware.andiuse

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class AdbControlService : Service() {
    private val runtime get() = (application as AdbApplication).runtime
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var id: String? = null
    private var progress: Job? = null
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Active phone task", NotificationManager.IMPORTANCE_LOW))
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val requested = intent?.getStringExtra("taskId")
        val taskName = requested ?: "task"
        val initialMessage = runtime.state.value.notification.ifBlank { "Task in progress" }
        startForeground(NOTIFICATION, notification(taskName, initialMessage))

        if (intent?.action == STOP) {
            if (requested != null) runtime.stop(expectedId = requested)
            if (runtime.taskId == null) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }
        if (intent?.action != START || requested == null || requested != runtime.taskId) {
            // A delayed intent from an old task must not shut down the newer task's service.
            if (runtime.taskId == null) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }
        id = requested
        progress?.cancel()
        progress = scope.launch {
            runtime.state.map { it.active to it.notification }.distinctUntilChanged().collect { (active, message) ->
                if (active && runtime.taskId == requested) getSystemService(NotificationManager::class.java)
                    .notify(NOTIFICATION, notification(requested, message))
            }
        }
        runtime.execute(requested)
        return START_NOT_STICKY
    }
    private fun notification(task: String, message: String): Notification {
        val stop = PendingIntent.getService(this, task.hashCode(), Intent(this, AdbControlService::class.java)
            .setAction(STOP).putExtra("taskId", task), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 0, Intent(this, AdbMainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_media_pause)
            .setContentTitle("Andiuse is controlling your phone").setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText("$message\nPress either volume button or Stop to cancel."))
            .setOnlyAlertOnce(true).setOngoing(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
    }
    override fun onDestroy() { scope.cancel(); id?.let { runtime.stop("The task service closed.", it) }; super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
    companion object {
        const val START = "com.nealware.andiuse.adb.START"
        const val STOP = "com.nealware.andiuse.adb.STOP"
        private const val CHANNEL = "adb-task"
        private const val NOTIFICATION = 71
    }
}
