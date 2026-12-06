package com.rootfiles.app.shell

/**
 * Root manager apps. Magisk 31.1 and later, KernelSU and APatch don't ask: Root Files has to be
 * turned on in them first, and until then "su" refuses it or isn't there at all.
 */
enum class RootManager(val label: String, val packages: List<String>, val steps: String) {
    MAGISK(
        "Magisk",
        // the official app, then the Alpha and Kitsune builds
        listOf("com.topjohnwu.magisk", "io.github.vvb2060.magisk", "io.github.huskydg.magisk"),
        "Open Magisk, go to Superuser, and turn on Root Files.",
    ),
    KERNELSU("KernelSU", listOf("me.weishu.kernelsu"), "Open KernelSU, go to Superuser, tap Root Files and turn on Superuser."),
    KERNELSU_NEXT("KernelSU Next", listOf("com.rifsxd.ksunext"), "Open KernelSU Next, go to Superuser, tap Root Files and turn on Superuser."),
    SUKISU("SukiSU Ultra", listOf("com.sukisu.ultra"), "Open SukiSU Ultra, go to Superuser, tap Root Files and turn on Superuser."),
    APATCH("APatch", listOf("me.bmax.apatch"), "Open APatch, go to Superuser, and turn on Root Files.");

    companion object {
        /** The first installed manager with the package it was found under, or null when there is none. */
        fun find(isInstalled: (String) -> Boolean): Pair<RootManager, String>? =
            entries.firstNotNullOfOrNull { manager -> manager.packages.firstOrNull(isInstalled)?.let { manager to it } }
    }
}
