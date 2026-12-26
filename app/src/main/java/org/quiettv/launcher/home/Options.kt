package org.quiettv.launcher.home

import android.view.KeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.quiettv.launcher.data.TvApp

class Choice(
    val id: String,
    val title: String,
    val value: String = "",
    val tick: Boolean? = null,
    val app: TvApp? = null,
    val next: Boolean = false,
    val move: ((Int) -> Unit)? = null,
    val adjust: ((Int, Int) -> Unit)? = null,
    val swatch: Long? = null,
    val symbol: ImageVector? = null,
    val holdable: Boolean = false,
    val apply: () -> Unit,
)

/** A large read-only snapshot can create visible rows lazily, using their indices as stable keys. */
internal class IndexedChoices(
    override val size: Int,
    private val stableId: ((Int) -> String)? = null,
    private val choice: (Int, String) -> Choice,
) : AbstractList<Choice>() {
    override fun get(index: Int): Choice = choice(index, index.toString())

    fun position(id: String): Int? = id.toIntOrNull()?.takeIf { it in indices }

    fun storedId(index: Int): String = stableId?.invoke(index) ?: index.toString()

    // At most two lookups on return. Do not materialise thousands of choices.
    fun storedIndex(id: String, hint: Int): Int? {
        val key = stableId ?: return position(id)
        if (hint in indices && key(hint) == id) return hint
        return indices.firstOrNull { key(it) == id }
    }
}

private data class OptionOwner(val positions: OptionPositions, val menu: String)
private val LocalOptions = staticCompositionLocalOf<OptionOwner?> { null }

@Composable
internal fun OptionScope(positions: OptionPositions, menu: String, content: @Composable () -> Unit) {
    val owner = remember(positions, menu) { OptionOwner(positions, menu) }
    CompositionLocalProvider(LocalOptions provides owner, content = content)
}

@Composable
internal fun savedOption(page: String): OptionPosition? {
    val owner = LocalOptions.current ?: return null
    return owner.positions.read(owner.menu, page)
}

/** A newly created row supersedes the Add action while keeping the parent viewport. */
@Composable
internal fun rememberAddedOptionFocus(): (String) -> Unit {
    val owner = LocalOptions.current
    return remember(owner) {
        { id: String -> if (owner != null) owner.positions.focusAdded(owner.menu, id) }
    }
}

@Composable
fun Options(
    title: String, options: List<Choice>, help: String, initial: String?,
    onFocus: ((Int) -> Unit)? = null,
    confirmDown: ((KeyEvent, Choice) -> Unit)? = null,
    reorder: ((Int) -> Unit)? = null,
    titleLines: Int = 1,
    positionKey: String? = "main",
    preview: (@Composable () -> Unit)? = null,
) {
    val owner = LocalOptions.current
    key(owner, positionKey) {
        OptionList(title, options, help, initial, onFocus, confirmDown, reorder, titleLines, preview, owner, positionKey)
    }
}

@Composable
private fun OptionList(
    title: String, options: List<Choice>, help: String, initial: String?,
    onFocus: ((Int) -> Unit)?, confirmDown: ((KeyEvent, Choice) -> Unit)?,
    reorder: ((Int) -> Unit)?, titleLines: Int, preview: (@Composable () -> Unit)?,
    owner: OptionOwner?, positionKey: String?,
) {
    val indexed = options as? IndexedChoices
    val positions: Map<String, Int> = remember(options) {
        if (indexed != null) emptyMap() else buildMap {
            options.forEachIndexed { index, item -> put(item.id, index) }
        }
    }
    fun position(id: String): Int? = indexed?.position(id) ?: positions[id]
    val density = LocalDensity.current
    val height = 90.dp * density.fontScale
    val pixels = with(density) { height.roundToPx() }.coerceAtLeast(1)
    val restored = remember {
        if (owner == null || positionKey == null) null
        else owner.positions.read(owner.menu, positionKey)?.let { saved ->
            saved.restore(options.size, pixels) { id ->
                if (indexed == null) positions[id]
                else indexed.storedIndex(id, if (id == saved.selection) saved.index else saved.firstIndex)
            }
        }
    }
    val start = remember(positions, options.size, initial) {
        initial?.takeIf { position(it) != null }
            ?: if (indexed != null) indexed.firstOrNull()?.id else {
                options.singleOrNull { it.tick == true }?.takeIf { it.app == null && it.move == null }?.id
                    ?: options.firstOrNull()?.id
            }
    }
    var selected by remember { mutableStateOf(restored?.let { options[it.index].id } ?: start) }
    var previousIndex by remember { mutableIntStateOf(restored?.index ?: 0) }
    val current = selected?.takeIf { position(it) != null }
        ?: if (selected != null && options.isNotEmpty()) options[previousIndex.coerceIn(options.indices)].id else start
    val index = current?.let(::position) ?: 0
    val requester = remember { FocusRequester() }
    val list = remember { LazyListState(restored?.window?.first ?: index, restored?.window?.offset ?: 0) }
    var viewport by remember { mutableIntStateOf(0) }
    val page = (viewport / pixels).coerceAtLeast(1)

    // Press and dispose may happen within the same frame. Read the mutable
    // selection inside the disposal callback, before the next page can draw.
    val capture by rememberUpdatedState<() -> Unit> {
        if (owner != null && positionKey != null && options.isNotEmpty()) {
            val chosen = selected?.let(::position) ?: index
            val top = list.firstVisibleItemIndex.coerceIn(options.indices)
            fun id(at: Int) = indexed?.storedId(at) ?: options[at].id
            owner.positions.save(owner.menu, positionKey, OptionPosition(
                id(chosen), chosen, id(top), top, list.firstVisibleItemScrollOffset, pixels,
            ))
        }
    }
    DisposableEffect(Unit) { onDispose { capture() } }

    LaunchedEffect(Unit) { requester.requestFocus() }
    LaunchedEffect(positions, current, index, pixels, viewport) {
        if (current == null || !canApplyOptionFocus(current, selected, ::position)) return@LaunchedEffect
        previousIndex = index
        if (selected != current) selected = current
        if (viewport == 0) return@LaunchedEffect
        val now = OptionWindow(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        val next = now.showing(index, options.size, pixels, viewport)
        if (next != now) list.scrollToItem(next.first, next.offset)
    }

    fun handle(key: KeyEvent): Boolean {
        val down = key.action == KeyEvent.ACTION_DOWN
        val at = selected?.let(::position) ?: index
        val item = options.getOrNull(at)
        fun step(amount: Int) {
            if (!down || options.isEmpty()) return
            val next = (at + amount).coerceIn(options.indices)
            selected = options[next].id
            if (next != at) onFocus?.invoke(next)
        }
        if (reorder != null) {
            val delta = when (key.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> -1
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN -> 1
                KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP -> -page
                KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> page
                else -> 0
            }
            if (delta != 0) {
                if (down && !key.isCanceled) reorder(delta)
                return true
            }
        }
        when (key.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> step(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> step(1)
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP -> step(-page)
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> step(page)
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) {
                val direction = if (key.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                item?.adjust?.invoke(direction, key.repeatCount) ?: item?.move?.invoke(direction)
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A -> if (down && !key.isCanceled && key.repeatCount == 0 && item != null) {
                if (confirmDown != null && (item.app != null || item.holdable)) confirmDown(key, item)
                else item.apply()
            }
            else -> return false
        }
        return true
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
        // A separate scrim consumes outside taps without intercepting the list's touch scroll.
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .68f)).pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent().changes.forEach { it.consume() }
            }
        })
        if (preview != null) {
            Box(Modifier.align(Alignment.CenterStart).width(1080.dp).fillMaxHeight()) { preview() }
        }
        Column(
            Modifier.width(if (preview == null) 1240.dp else 840.dp).height(1080.dp).background(palette.panel)
                .focusRequester(requester).onPreviewKeyEvent { handle(it.nativeKeyEvent) }
                .focusable().padding(if (preview == null) 58.dp else 44.dp),
        ) {
            Label(title, if (titleLines > 1) 43 else 49, strong = true, lines = titleLines)
            if (help.isNotBlank()) {
                Spacer(Modifier.height(20.dp))
                Label(help, 29, color = palette.secondary, lines = 6)
            }
            Spacer(Modifier.height(30.dp))
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxWidth().weight(1f)
                    .then(if (preview == null) Modifier else Modifier.layout { measurable, constraints ->
                        // A fractional last row looks like a cut-off filename beside the full preview.
                        val full = constraints.maxHeight
                        val visible = (full / pixels * pixels).takeIf { it > 0 } ?: full
                        val rows = measurable.measure(constraints.copy(minHeight = visible, maxHeight = visible))
                        layout(rows.width, full) { rows.placeRelative(0, 0) }
                    })
                    .onSizeChanged { viewport = it.height },
            ) {
                items(options, key = { it.id }) { item ->
                    val active = item.id == current
                    val tint = if (active) palette.focusText else palette.text
                    Row(
                        Modifier.fillMaxWidth().height(height).target(active, {
                            selected = item.id
                            if (onFocus != null) position(item.id)?.let(onFocus)
                            item.apply()
                        }).padding(horizontal = 24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (item.app != null) {
                            Image(item.app.icon.asImageBitmap(), null, Modifier.size(66.dp))
                            Spacer(Modifier.width(24.dp))
                        }
                        item.swatch?.let {
                            Box(Modifier.size(48.dp).background(Color(it), CircleShape)
                                .border(2.dp, tint.copy(alpha = .65f), CircleShape))
                            Spacer(Modifier.width(24.dp))
                        }
                        item.symbol?.let {
                            Glyph(it, 48, if (active) tint else palette.accent)
                            Spacer(Modifier.width(24.dp))
                        }
                        // Both lines fit the fixed row at every scale. Keep focus and scroll geometry stable.
                        Label(item.title, 34, Modifier.weight(1f), color = tint, strong = active, lines = 2)
                        if (item.value.isNotBlank()) {
                            Spacer(Modifier.width(20.dp))
                            Label(
                                item.value, 32, Modifier.widthIn(max = 470.dp),
                                color = if (active) tint else palette.secondary, lines = 2, textAlign = TextAlign.End,
                            )
                        }
                        if (item.tick == true) {
                            Spacer(Modifier.width(16.dp))
                            Glyph(Icons.Rounded.Check, 46, if (active) tint else palette.accent)
                        }
                        if (item.next) Glyph(Icons.AutoMirrored.Rounded.KeyboardArrowRight, 46, tint)
                    }
                }
            }
        }
    }
}
