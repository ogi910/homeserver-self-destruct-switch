package kittoku.osc.remote

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import kittoku.osc.preference.OscPrefKey
import java.io.File


internal const val PREF_HOST = "REMOTE_HOST"
internal const val PREF_PORT = "REMOTE_PORT"
internal const val PREF_USER = "REMOTE_USER"
internal const val PREF_HOST_KEY = "REMOTE_HOST_KEY"
internal const val PREF_PUBLIC_KEY = "REMOTE_PUBLIC_KEY"
internal const val PREF_SKIP_CONFIRMATION = "REMOTE_SKIP_CONFIRMATION"
internal const val PREF_WIDGET_TEST_MODE = "REMOTE_WIDGET_TEST_MODE"

internal const val DEFAULT_PORT = "22"

private const val PREF_UNUSED_DISCARDED = "REMOTE_UNUSED_DISCARDED"
private const val PROFILE_KEY_HEADER = "PROFILE." // saved copies of the settings, with passwords
private val USED_VPN_SETTINGS = setOf(
    OscPrefKey.ROOT_STATE,
    OscPrefKey.HOME_HOSTNAME,
    OscPrefKey.HOME_USERNAME,
    OscPrefKey.HOME_PASSWORD,
)

internal class RemoteSettings(private val context: Context) {
    val prefs: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)

    val host: String
        get() = prefs.getString(PREF_HOST, "")!!

    val port: Int?
        get() = prefs.getString(PREF_PORT, DEFAULT_PORT)!!.toIntOrNull()?.takeIf { it in 1..65535 }

    val user: String
        get() = prefs.getString(PREF_USER, "")!!

    val hostKey: String?
        get() = prefs.getString(PREF_HOST_KEY, null)

    val isWidgetTestMode: Boolean
        get() = prefs.getBoolean(PREF_WIDGET_TEST_MODE, false)

    val privateKeyFile: File
        get() = File(context.noBackupFilesDir, "remote_ssh_key") // never goes to cloud backups

    val hasKey: Boolean
        get() = privateKeyFile.exists()

    /**
     * Versions before 2.0 had many VPN settings. They cannot be seen or changed any more,
     * so they are returned to the defaults once.
     */
    fun discardUnusedSettings() {
        if (prefs.getBoolean(PREF_UNUSED_DISCARDED, false)) return

        prefs.edit().also { editor ->
            OscPrefKey.entries.filter { it !in USED_VPN_SETTINGS }.forEach { editor.remove(it.name) }
            prefs.all.keys.filter { it.startsWith(PROFILE_KEY_HEADER) }.forEach { editor.remove(it) }
            editor.putBoolean(PREF_UNUSED_DISCARDED, true)
            editor.apply()
        }
    }
}
