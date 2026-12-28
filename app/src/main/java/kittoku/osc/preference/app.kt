package kittoku.osc.preference

import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import kittoku.osc.preference.accessor.getSetPrefValue


internal data class AppString(val packageName: String, val label: String)

internal fun getValidSelectedAppInfos(prefs: SharedPreferences, pm: PackageManager): List<ApplicationInfo> {
    // return currently-installed selected apps
    return getSetPrefValue(OscPrefKey.ROUTE_SELECTED_APPS, prefs).mapNotNull {
        try {
            pm.getApplicationInfo(it, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }
}
