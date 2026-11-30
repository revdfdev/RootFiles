package com.rootfiles.app

import android.content.Context

object BuildInfo {
    fun version(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
}
