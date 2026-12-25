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
import androidx.compose.foundation.lazy.rememberLazyListState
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
    private val choice: (Int, String) -> Choice,
) : AbstractList<Choice>() {
    override fun get(index: Int): Choice = choice(index, index.toString())

    fun position(id: String): Int? = id.toIntOrNull()?.takeIf { it in indices }
}

@Composable
fun Options(
    title: String, options: List<Choice>, help: String, initial: String?,
    onFocus: ((Int) -> Unit)? = null,
    confirmDown: ((KeyEvent, Choice) -> Unit)? = null,
    reorder: ((Int) -> Unit)? = null,
    titleLines: Int = 1,
    preview: (@Composable () -> Unit)? = null,
) {
    val indexed = options as? IndexedChoices
    val positions: Map<String, Int> = remember(options) {
        if (indexed != null) emptyMap() else buildMap {
            options.forEachIndexed { index, item -> put(item.id, index) }
        }
    }
    fun position(id: String): Int? = indexed?.position(id) ?: positions[id]
    val start = remember(positions, options.size, initial) {
        initial?.takeIf { position(it) != null }
            ?: if (indexed != null) indexed.firstOrNull()?.id else {
                options.singleOrNull { it.tick == true }?.takeIf { it.app == null && it.move == null }?.id
                    ?: options.firstOrNull()?.id
            }
    }
    var selected by remember { mutableStateOf(start) }
    val current = selected?.takeIf { position(it) != null } ?: start
    val index = current?.let(::position) ?: 0
    val requester = remember { FocusRequester() }
    val list = rememberLazyListState(index)
    val density = LocalDensity.current
    val height = 90.dp * density.fontScale
    val pixels = with(density) { height.roundToPx() }.coerceAtLeast(1)
    var viewport by remember { mutableIntStateOf(0) }
    val page = (viewport / pixels).coerceAtLeast(1)

    LaunchedEffect(Unit) { requester.requestFocus() }
    LaunchedEffect(positions, current, page, viewport) {
        if (current == null) return@LaunchedEffect
        if (selected != current) selected = current
        if (viewport == 0) return@LaunchedEffect
        val top = list.firstVisibleItemIndex
        when {
            index < top || (index == top && list.firstVisibleItemScrollOffset > 0) ->
                list.scrollToItem(index)
            (index - top + 1) * pixels - list.firstVisibleItemScrollOffset > viewport ->
                list.scrollToItem((index - page + 1).coerceAtLeast(0))
        }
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
                        Label(item.title, 34, Modifier.weight(1f), color = tint, strong = active)
                        if (item.value.isNotBlank()) {
                            Spacer(Modifier.width(20.dp))
                            Label(
                                item.value, 32, Modifier.widthIn(max = 470.dp),
                                color = if (active) tint else palette.secondary,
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
