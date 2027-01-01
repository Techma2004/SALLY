package app.sally.station

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import app.sally.core.Installer
import java.io.File

/** Checks an update against the installed app, then lets Android ask you. */
class AndroidInstaller(private val context: Context) : Installer {
    private val packages = context.packageManager

    override fun problem(file: File, code: Int): String? {
        val next = packages.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: return "That file isn't an app Android can read, so it was thrown away."
        val mine = packages.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        return when {
            next.packageName != mine.packageName -> "That file is another app, so it was thrown away."
            signers(next).isEmpty() || signers(next) != signers(mine) ->
                "That file isn't signed with Sally's own key, so it was thrown away. Don't install it another way."
            next.longVersionCode != code.toLong() || next.longVersionCode <= mine.longVersionCode ->
                "That file isn't the newer version it says it is, so it was thrown away."
            else -> null
        }
    }

    private fun signers(app: PackageInfo): Set<String> =
        app.signingInfo?.apkContentsSigners.orEmpty().map { it.toCharsString() }.toSet()

    override fun open(file: File): String {
        if (!packages.canRequestPackageInstalls()) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return "Allow installing from Sally on Android's screen, come back here, and tap Install again."
        }
        val installer = packages.packageInstaller
        val wanted = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            // Android always asks you. Nothing installs behind your back.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        installer.openSession(installer.createSession(wanted)).use { session ->
            session.openWrite("sally", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val back = Intent(context, InstallAnswer::class.java)
            // Android writes its answer into this one, so it has to be mutable.
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            session.commit(PendingIntent.getBroadcast(context, 0, back, flags).intentSender)
        }
        return "Android asks you next. Sally closes while it installs, so open her again afterwards."
    }
}

/** Gets Android's answer about an install: its question for you, or why it didn't work. */
class InstallAnswer : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as SallyApp
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val question = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                app.screen?.startActivity(question)
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> app.updates.ended("It wasn't installed. The update waits here until you want it.")
            PackageInstaller.STATUS_FAILURE_STORAGE -> app.updates.ended("There isn't enough free space for the update.")
            else -> app.updates.ended("Android didn't install it. Your version and your data are unchanged.")
        }
    }
}
