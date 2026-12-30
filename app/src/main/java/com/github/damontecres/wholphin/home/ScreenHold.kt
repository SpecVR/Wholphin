package com.github.damontecres.wholphin.home

/**
 * Who is keeping the screen on.
 *
 * When one film replaces another, the old page closes a moment after the new one has started. Its goodbye must not let
 * the screen go to sleep under the new film, so only whoever asked last can let go.
 */
class ScreenHold {
    private var holder: Any? = null

    @get:Synchronized
    val held: Boolean get() = holder != null

    /** @return false if this changes nothing, as someone else has the screen by now. */
    @Synchronized
    fun ask(
        who: Any,
        keep: Boolean,
    ): Boolean {
        if (keep) {
            holder = who
        } else {
            if (holder != null && holder !== who) return false
            holder = null
        }
        return true
    }
}
