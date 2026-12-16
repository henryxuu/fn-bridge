package com.yingqiao.bridge.ui

/** A Wi-Fi association alone never switches the catalogue back to online. */
internal enum class LibraryAction { STAY, SHOW_LOCAL, VERIFY_SESSION }

internal fun libraryAction(
    offline: Boolean, explicit: Boolean, connected: Boolean, browsing: Boolean,
): LibraryAction = when {
    !browsing || explicit -> LibraryAction.STAY
    !connected && !offline -> LibraryAction.SHOW_LOCAL
    connected && offline -> LibraryAction.VERIFY_SESSION
    else -> LibraryAction.STAY
}
