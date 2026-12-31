package com.circlelens.app.service

/** Chooses one crop path. In-place preview does not perform external export work. */
internal data class SelectionOutcome<P, C>(val preview: P?, val candidates: List<C>)

internal fun <P, C> routeSelection(
    inPlacePreview: Boolean,
    createPreview: () -> P?,
    prepareExternal: () -> List<C>
): SelectionOutcome<P, C> = if (inPlacePreview) {
    SelectionOutcome(createPreview(), emptyList())
} else {
    SelectionOutcome(null, prepareExternal())
}

/** The sheet owns its crop until a single explicit transfer or discard. UI-thread only. */
internal class PreviewOwnership<T : Any> {
    private var value: T? = null

    fun replace(next: T, dispose: (T) -> Unit) {
        take()?.let(dispose)
        value = next
    }

    fun take(): T? = value.also { value = null }

    fun discard(dispose: (T) -> Unit) {
        take()?.let(dispose)
    }
}
