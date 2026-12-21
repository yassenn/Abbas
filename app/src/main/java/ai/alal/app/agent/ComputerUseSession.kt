package ai.alal.app.agent

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import ai.alal.app.MainActivity
import ai.alal.app.data.SecurityUtils
import ai.alal.app.mcp.ComputerUseGate
import ai.alal.app.mcp.ComputerUsePolicy

/** Which apps the agent may operate. Both lists are empty until the user ticks an app. */
class ComputerUsePrefs(context: Context) {
    private val prefs = SecurityUtils.getEncryptedPrefs(context.applicationContext)

    var allowed: Set<String>
        get() = prefs.getStringSet(KEY_ALLOWED, emptySet()).orEmpty().filterNot { ComputerUsePolicy.blocked(it) }.toSet()
        set(v) = prefs.edit().putStringSet(KEY_ALLOWED, v.filterNot { ComputerUsePolicy.blocked(it) }.toSet()).apply()

    /** Always a subset of [allowed]. */
    var trusted: Set<String>
        get() = prefs.getStringSet(KEY_TRUSTED, emptySet()).orEmpty().toSet().intersect(allowed)
        set(v) = prefs.edit().putStringSet(KEY_TRUSTED, v).apply()

    private companion object {
        const val KEY_ALLOWED = "agent_computer_allowed"
        const val KEY_TRUSTED = "agent_computer_trusted"
    }
}

/**
 * One visible computer-use session per agent task: an ongoing notification with a Stop button
 * for as long as the agent may act on the screen, and Approve/Reject buttons when it asks while
 * the user is in another app.
 */
object ComputerUseSession {
    private const val CHANNEL = "agent_computer_use"
    private const val NOTIFICATION_ID = 7350
    const val ACTION_STOP = "ai.alal.app.agent.COMPUTER_STOP"
    const val ACTION_APPROVE = "ai.alal.app.agent.COMPUTER_APPROVE"
    const val ACTION_REJECT = "ai.alal.app.agent.COMPUTER_REJECT"

    @Volatile var active = false
        private set
    @Volatile var stopped = false
        private set

    /** Set by the running task: stops it. */
    @Volatile var onStop: (() -> Unit)? = null
    /** Set by the running task while it waits for a decision. */
    @Volatile var onDecision: ((Boolean) -> Unit)? = null

    /** A new task starts with a clean slate. */
    fun reset(context: Context) {
        stopped = false
        end(context)
    }

    /** Shows the session notification. Returns why the session cannot run, or null. */
    fun begin(context: Context): String? {
        if (stopped) return "the user stopped computer use for this task. Do not try again; finish with what you have."
        val app = context.applicationContext
        if (!NotificationManagerCompat.from(app).areNotificationsEnabled()) {
            return "computer use needs Alal's notifications on, so its Stop button can be shown. The user can allow them in the phone's settings."
        }
        if (!active) {
            active = true
            show(app, null)
        }
        return null
    }

    /** Puts a pending action on the notification so it can be decided from inside the other app. */
    fun ask(context: Context, text: String) {
        if (active && !stopped) show(context.applicationContext, text)
    }

    fun asked(context: Context) {
        if (active && !stopped) show(context.applicationContext, null)
    }

    fun end(context: Context) {
        active = false
        onDecision = null
        try {
            NotificationManagerCompat.from(context.applicationContext).cancel(NOTIFICATION_ID)
        } catch (e: Exception) {
            // Nothing to clear.
        }
    }

    internal fun handle(context: Context, action: String?) {
        when (action) {
            ACTION_STOP -> {
                stopped = true
                end(context)
                onStop?.invoke()
            }
            ACTION_APPROVE -> onDecision?.invoke(true)
            ACTION_REJECT -> onDecision?.invoke(false)
        }
    }

    private fun show(app: Context, pending: String?) {
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Computer use", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(
            app, 7351,
            Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(AgentNotifications.EXTRA_OPEN_TASK, -1L),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(if (pending == null) "Alal's agent can use the screen" else "Allow this action?")
            .setContentText(pending?.lineSequence()?.firstOrNull() ?: "Tap Stop to end it at once.")
            .setOngoing(true)
            .setOnlyAlertOnce(pending == null)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open)
        if (pending != null) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(pending.take(400)))
            builder.addAction(0, "Approve", broadcast(app, ACTION_APPROVE, 1))
            builder.addAction(0, "Reject", broadcast(app, ACTION_REJECT, 2))
        }
        builder.addAction(0, "Stop", broadcast(app, ACTION_STOP, 3))
        try {
            NotificationManagerCompat.from(app).notify(NOTIFICATION_ID, builder.build())
        } catch (e: SecurityException) {
            // Notifications were switched off mid-task; begin() refuses the next action.
        }
    }

    private fun broadcast(app: Context, action: String, code: Int): PendingIntent = PendingIntent.getBroadcast(
        app, 7360 + code, Intent(app, ComputerUseReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}

/** The notification's Stop, Approve and Reject buttons. Not exported. */
class ComputerUseReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        ComputerUseSession.handle(context, intent?.action)
    }
}

/** [ComputerUseGate] over the user's saved choices and the live session. */
class SessionGate(context: Context) : ComputerUseGate {
    private val app = context.applicationContext
    private val prefs = ComputerUsePrefs(app)
    override val allowed: Set<String> get() = prefs.allowed
    override val trusted: Set<String> get() = prefs.trusted
    override fun begin(): String? = ComputerUseSession.begin(app)
}
