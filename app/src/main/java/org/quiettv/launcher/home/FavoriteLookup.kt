package org.quiettv.launcher.home

internal enum class ShortcutOrigin { FAVORITES, RECENT, MENU }

internal enum class FavoriteAction { OPEN, LOCATE, RESTART }

/** Each gesture creates a new request. An earlier result for the same shortcut must not match. */
internal class FavoriteRequest(
    val id: String, val action: FavoriteAction, val origin: ShortcutOrigin = ShortcutOrigin.FAVORITES,
)

internal class FavoriteJumpRequest(
    val volume: String, val entry: String, val parents: List<String>, val id: String, val folder: Boolean,
    val origin: ShortcutOrigin = ShortcutOrigin.FAVORITES,
)

/**
 * Owned by the UI thread. Cancellation invalidates both network callbacks and a jump awaiting
 * a refreshed layout, even before a cancelled effect has had a chance to run its finally block.
 */
internal class FavoriteLookup(private val changed: (State) -> Unit = {}) {
    data class State(
        val pending: FavoriteRequest? = null,
        val jump: FavoriteJumpRequest? = null,
        val loadingId: String? = null,
    ) {
        val activeId: String? get() = pending?.id ?: jump?.id
    }

    var state = State()
        private set

    private fun publish(next: State): Boolean {
        state = next
        changed(next)
        return true
    }

    fun start(request: FavoriteRequest): Boolean {
        // A second tap can land during handoff. Explicit menu commands can supersede it.
        if (request.action == FavoriteAction.OPEN && state.jump?.id == request.id && state.jump?.origin == request.origin) return false
        val current = state.pending
        if (current != null && current.id == request.id && current.action == request.action && current.origin == request.origin) return false
        return publish(State(pending = request))
    }

    fun active(request: FavoriteRequest): Boolean = state.pending === request

    /** Triggered by the UI timer, which may have outlived its original tap. */
    fun slow(request: FavoriteRequest): Boolean =
        active(request) && state.loadingId == null && publish(state.copy(loadingId = request.id))

    /** Transfer ownership in a single update. There is no idle gap for a Back event to miss. */
    fun defer(request: FavoriteRequest, jump: FavoriteJumpRequest): Boolean =
        active(request) && request.id == jump.id && publish(State(jump = jump, loadingId = state.loadingId))

    /** Call immediately before a synchronous launch, navigation or error message. */
    fun consume(request: FavoriteRequest): Boolean = active(request) && cancel()

    fun consume(jump: FavoriteJumpRequest): Boolean = state.jump === jump && cancel()

    fun cancel(): Boolean = state.activeId != null && publish(State())
}
