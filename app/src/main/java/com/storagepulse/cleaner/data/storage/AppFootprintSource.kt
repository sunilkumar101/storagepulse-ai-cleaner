package com.storagepulse.cleaner.data.storage

import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.storage.StorageManager
import android.util.Log
import com.storagepulse.cleaner.data.storage.model.AppFootprint
import com.storagepulse.cleaner.data.storage.model.AppFootprints
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Size of every installed app, as measured by Android. Needs Usage Access. */
@Singleton
class AppFootprintSource @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    /** Null without Usage Access (or when the phone refuses to answer). */
    fun read(): AppFootprints? {
        val stats = context.getSystemService(StorageStatsManager::class.java) ?: return null
        val user = Process.myUserHandle()
        val total = try {
            stats.queryStatsForUser(StorageManager.UUID_DEFAULT, user)
        } catch (e: Exception) {
            return null
        }
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
            .mapTo(LinkedHashSet()) { it.activityInfo.packageName }
            .mapNotNull { pkg ->
                runCatching {
                    val s = stats.queryStatsForPackage(StorageManager.UUID_DEFAULT, pkg, user)
                    AppFootprint(
                        packageName = pkg,
                        label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString(),
                        codeBytes = s.appBytes,
                        // Android reports the cache as part of the data.
                        dataBytes = (s.dataBytes - s.cacheBytes).coerceAtLeast(0),
                        cacheBytes = s.cacheBytes,
                    )
                }.onFailure { Log.w("AppFootprint", "No size for $pkg", it) }.getOrNull()
            }
        // Services and packages without a launcher icon only show up in the user total. That total
        // also counts the user's own files on shared storage, which are not app data.
        val ownFiles = runCatching {
            stats.queryExternalStatsForUser(StorageManager.UUID_DEFAULT, user).let { it.totalBytes - it.appBytes }
        }.getOrDefault(0L).coerceAtLeast(0)
        val other = total.appBytes + total.dataBytes - ownFiles - apps.sumOf { it.totalBytes }
        return AppFootprints(apps, other.coerceAtLeast(0))
    }
}
