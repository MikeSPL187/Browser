package dev.sk2andy.materialbrowser.browser.gecko

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import dev.sk2andy.materialbrowser.MainActivity
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.browser.permissions.PermissionOrigin
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.mozilla.geckoview.WebNotification
import org.mozilla.geckoview.WebNotificationDelegate

/** Presents Gecko's page notifications while their process-owned callbacks are still available. */
internal class GeckoWebNotificationPresenter(context: Context) : WebNotificationDelegate {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(NotificationManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val active = linkedMapOf<Int, WebNotification>()
    private var nextId = runCatching {
        manager.activeNotifications.filter { it.tag == TAG }.maxOfOrNull { it.id } ?: 0
    }.getOrDefault(0)

    init {
        current = this
        registerActivityClickObserver(appContext)
    }

    override fun onShowNotification(notification: WebNotification) {
        mainHandler.post {
            val siteOrigin = PermissionOrigin.normalize(notification.source)
            if (
                notification.privateBrowsing ||
                siteOrigin == null ||
                !PermissionOrigin.isPotentiallyTrustworthy(siteOrigin) ||
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                appContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED ||
                !manager.areNotificationsEnabled()
            ) {
                notification.dismiss()
                return@post
            }
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    appContext.getString(R.string.web_notification_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
            if (manager.getNotificationChannel(CHANNEL_ID)?.importance ==
                NotificationManager.IMPORTANCE_NONE
            ) {
                notification.dismiss()
                return@post
            }
            val id = ++nextId
            if (notification.tag.isNotEmpty()) {
                active.entries.firstOrNull { (_, shown) ->
                    shown.tag == notification.tag && shown.source == notification.source
                }?.let { (replacedId, replaced) ->
                    active.remove(replacedId)
                    manager.cancel(TAG, replacedId)
                    replaced.dismiss()
                }
            }
            if (active.size >= MAX_ACTIVE_NOTIFICATIONS) {
                val oldestId = active.keys.first()
                active.remove(oldestId)?.dismiss()
                manager.cancel(TAG, oldestId)
            }
            val title = notification.title?.take(MAX_TEXT_LENGTH)
                ?.takeIf(String::isNotBlank) ?: siteOrigin
            val body = notification.text?.take(MAX_TEXT_LENGTH).orEmpty()
            val subText = subTextForOrigin(siteOrigin)
            val nativeNotification = Notification.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_snooze)
                .setContentTitle(title)
                .setContentText(body)
                .apply { if (subText != null) setSubText(subText) }
                .setStyle(Notification.BigTextStyle().bigText(body))
                .setContentIntent(clickIntent(id))
                .setDeleteIntent(dismissIntent(id))
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .build()
            val shown = runCatching {
                manager.notify(TAG, id, nativeNotification)
            }.isSuccess
            if (shown) {
                active[id] = notification
                notification.show()
            } else {
                notification.dismiss()
            }
        }
    }

    override fun onCloseNotification(notification: WebNotification) {
        mainHandler.post {
            val id = active.entries.firstOrNull { (_, shown) -> shown === notification }?.key
            if (id != null) {
                active.remove(id)
                manager.cancel(TAG, id)
            }
            notification.dismiss()
        }
    }

    /**
     * Launches [MainActivity] directly (no BroadcastReceiver trampoline, which Android 12+ blocks).
     * [registerActivityClickObserver] delivers the notification click when [MainActivity] resumes.
     */
    private fun clickIntent(id: Int): PendingIntent =
        PendingIntent.getActivity(
            appContext,
            id,
            Intent(appContext, MainActivity::class.java)
                .setAction(ACTION_CLICK)
                .setData(Uri.parse("candy-web-notification://$id/$ACTION_CLICK"))
                .putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_CLICK_TOKEN, clickToken)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun dismissIntent(id: Int): PendingIntent =
        PendingIntent.getBroadcast(
            appContext,
            id,
            Intent(appContext, GeckoWebNotificationReceiver::class.java)
                .setAction(ACTION_DISMISS)
                .setData(Uri.parse("candy-web-notification://$id/$ACTION_DISMISS"))
                .putExtra(EXTRA_ID, id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun onAction(id: Int, clicked: Boolean): Boolean {
        val notification = active.remove(id) ?: return false
        if (clicked) notification.click()
        notification.dismiss()
        manager.cancel(TAG, id)
        return true
    }

    internal companion object {
        private const val CHANNEL_ID = "web_notifications"
        private const val TAG = "gecko_web_notification"
        private const val MAX_TEXT_LENGTH = 512
        private const val MAX_ACTIVE_NOTIFICATIONS = 64
        internal const val ACTION_CLICK = "dev.sk2andy.materialbrowser.WEB_NOTIFICATION_CLICK"
        internal const val ACTION_DISMISS = "dev.sk2andy.materialbrowser.WEB_NOTIFICATION_DISMISS"
        internal const val EXTRA_ID = "web_notification_id"
        internal const val EXTRA_CLICK_TOKEN = "web_notification_click_token"

        private val clickToken: String = UUID.randomUUID().toString()
        private var current: GeckoWebNotificationPresenter? = null
        private val activityObserverRegistered = AtomicBoolean(false)

        internal fun subTextForOrigin(siteOrigin: String?): String? =
            siteOrigin?.trim()?.takeIf(String::isNotEmpty)?.take(MAX_TEXT_LENGTH)

        internal fun isAuthorizedClickToken(
            providedToken: String?,
            expectedToken: String = clickToken,
        ): Boolean {
            if (providedToken.isNullOrEmpty() || expectedToken.isEmpty()) return false
            return MessageDigest.isEqual(
                providedToken.toByteArray(Charsets.UTF_8),
                expectedToken.toByteArray(Charsets.UTF_8),
            )
        }

        private fun registerActivityClickObserver(appContext: Context) {
            val application = appContext as? Application ?: return
            if (!activityObserverRegistered.compareAndSet(false, true)) return
            application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    handleActivityIntent(activity)
                }

                override fun onActivityResumed(activity: Activity) {
                    handleActivityIntent(activity)
                }

                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            })
        }

        private fun handleActivityIntent(activity: Activity) {
            if (activity !is MainActivity) return
            val intent = activity.intent ?: return
            if (intent.action != ACTION_CLICK) return
            val hasId = intent.hasExtra(EXTRA_ID)
            val providedToken = intent.getStringExtra(EXTRA_CLICK_TOKEN)
            val copy = if (hasId) Intent(intent) else null
            intent.removeExtra(EXTRA_ID)
            intent.removeExtra(EXTRA_CLICK_TOKEN)
            if (copy == null || !isAuthorizedClickToken(providedToken)) return
            receive(activity, copy)
        }

        fun receive(context: Context, intent: Intent) {
            val id = intent.getIntExtra(EXTRA_ID, -1)
            if (id < 0) return
            val clicked = intent.action == ACTION_CLICK
            if (clicked && !isAuthorizedClickToken(intent.getStringExtra(EXTRA_CLICK_TOKEN))) return
            if (current?.onAction(id, clicked) == true) return
            context.getSystemService(NotificationManager::class.java).cancel(TAG, id)
        }
    }
}

internal class GeckoWebNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        GeckoWebNotificationPresenter.receive(context, intent)
    }
}
