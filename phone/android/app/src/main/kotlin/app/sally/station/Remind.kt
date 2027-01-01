package app.sally.station

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Wakes Sally for a reminder, and sets her alarm again after a restart or an update. */
class Remind : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val waiting = goAsync()
        (context.applicationContext as SallyApp).remind { waiting.finish() }
    }
}
