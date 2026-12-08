package io.fulmo.analytics

import android.content.Context

/** Builds the `app` object and the User-Agent (contract sections 1 and 2.2). */
internal object AppMetadata {
    private const val MAX_VERSION = 32
    private const val TABLET_MIN_WIDTH_DP = 600
    private val NAME = Regex("^[A-Za-z0-9._-]{1,64}$")
    private val NOT_VERSION_CHAR = Regex("[^0-9A-Za-z.+_-]")
    private val NOT_BUILD_CHAR = Regex("[^0-9A-Za-z._-]")
    private val OS_VERSION = Regex("^[0-9]{1,3}(\\.[0-9]{1,3}){0,2}")

    fun isValidName(name: String): Boolean = NAME.matches(name)

    fun cleanVersion(raw: String?): String =
        raw.orEmpty().replace(NOT_VERSION_CHAR, "").take(MAX_VERSION).ifEmpty { "0" }

    fun cleanBuild(raw: String): String =
        raw.replace(NOT_BUILD_CHAR, "").take(MAX_VERSION).ifEmpty { "0" }

    /** `Build.VERSION.RELEASE` reduced to `16`, `15.1` and the like. */
    fun osVersion(release: String?): String = OS_VERSION.find(release.orEmpty())?.value ?: "0"

    fun userAgent(name: String, version: String, osVersion: String, tablet: Boolean): String =
        "$name/$version (Android $osVersion; ${if (tablet) "Tablet" else "Phone"})"

    fun appInfo(
        name: String,
        version: String,
        build: String,
        osVersion: String,
        tablet: Boolean,
    ): AppInfo =
        AppInfo(
            name = name,
            version = version,
            build = build,
            os = "Android $osVersion",
            device = if (tablet) "tablet" else "mobile",
        )

    /** Reads version, build, OS release and device class from the running app. */
    fun from(context: Context, name: String): Pair<AppInfo, String> {
        @Suppress("DEPRECATION") // the flags overload needs API 33; minSdk is 31
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val version = cleanVersion(info.versionName)
        val build = cleanBuild(info.longVersionCode.toString())
        val os = osVersion(android.os.Build.VERSION.RELEASE)
        val tablet = context.resources.configuration.smallestScreenWidthDp >= TABLET_MIN_WIDTH_DP
        return appInfo(name, version, build, os, tablet) to userAgent(name, version, os, tablet)
    }
}
