package app.printjet.lock

import androidx.compose.runtime.Stable
import app.printjet.files.Library

/** The Safe: a folder behind a PIN of its own, with a false PIN that opens another one. */
@Stable
class Safe internal constructor(
    /** Shown at the top of My files; it can be hidden. */
    val visible: Boolean,
    /**
     * Asks for the PIN (the first time: has one made), then gives the folder it opens:
     * [Library.SAFE], or another one for a false PIN. Test for all of them with [Library.isSafe].
     */
    val open: (then: (folder: String) -> Unit) -> Unit,
    /** Asks for the PIN, then hides it from My files. */
    val hide: () -> Unit
)
