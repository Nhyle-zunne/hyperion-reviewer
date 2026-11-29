package com.nhyle.hyperionmaritime.data.sync

import android.content.SharedPreferences

/** A 426 applies to this app build's protocol, regardless of the signed-in account. */
internal class LearningProgressUpgradePause(
    private val preferences: SharedPreferences,
    private val versionCode: Int
) {
    fun isActive(): Boolean = preferences.getInt(REJECTED_BUILD, 0) == versionCode

    // Resume after an upgrade even if the last acknowledged snapshot is still recent.
    fun isRetryPending(): Boolean = preferences.getInt(REJECTED_BUILD, 0) > 0

    fun recordRejection(status: Int): Boolean {
        if (status != 426) return false
        preferences.edit().putInt(REJECTED_BUILD, versionCode).commit()
        return true
    }

    fun clearOnSuccess(editor: SharedPreferences.Editor) {
        editor.remove(REJECTED_BUILD)
    }

    private companion object {
        const val REJECTED_BUILD = "learning_progress_upgrade_rejected_build"
    }
}
