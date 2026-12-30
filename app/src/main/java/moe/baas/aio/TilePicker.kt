package moe.baas.aio

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.FrameLayout
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import androidx.core.widget.doAfterTextChanged

/** One tile. [caption] is the small bottom line (e.g. "#1 · 12.5k"); [tag] is free for the caller. */
/** [enabled] = false: dimmed, cannot be turned on (can still be turned off if preselected), skipped by 全选. */
data class TileItem(
    val label: String,
    val caption: String = "",
    val tag: Any? = null,
    val enabled: Boolean = true,
    /** Optional caller-owned image; the picker does not load files or access the network. */
    val image: Drawable? = null,
    /** Extra searchable names, aliases or IDs; not displayed on the tile. */
    val searchText: String = "",
    val accentColor: Int? = null,
    /** Optional category key for the filter bar. */
    val filterKey: String? = null,
    /** Optional cached aliases, already processed by Options.normalizeSearch. Labels remain searchable. */
    val normalizedSearchTerms: List<String>? = null,
)

/**
 * Generic tiled picker (View-based, help/About dialog style).
 * Selection is a BooleanArray owned by the caller and mutated in place; only tiles whose state
 * changed are repainted, so nothing re-lays out or flashes.
 */
object TilePicker {
    private class CoverBinding(val bind: (Int) -> Unit)

    /** A recycled portrait has a fixed size. Changing the title or stripe only needs a draw,
     * not another TextView layout and auto-size pass for every visible student. */
    private class Portrait(context: Context) : ImageView(context) {
        private val inset = UiTheme.dp(context, 4)
        private val stripe = UiTheme.dp(context, 3)
        private val fade = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.TRANSPARENT, Color.argb(225, 16, 22, 36)))
        private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            color = Color.WHITE
        }
        private val sizes = (10 downTo 8).map {
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, it.toFloat(), resources.displayMetrics)
        }
        private var item: TileItem? = null
        private var title = ""
        private var titleBaseline = 0f

        init {
            scaleType = ScaleType.CENTER_CROP
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun bind(next: TileItem) {
            if (item === next) return
            item = next
            val image = next.image
            setImageDrawable(image?.constantState?.newDrawable(resources)?.mutate() ?: image)
            fitTitle()
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            fade.setBounds(0, h - UiTheme.dp(context, 44), w, h)
            fitTitle()
        }

        private fun fitTitle() {
            val label = item?.label ?: return
            val available = (width - 2 * inset).toFloat()
            if (available <= 0) return
            title = label
            for (size in sizes) {
                ink.textSize = size
                titleBaseline = height - inset - ink.descent()
                if (ink.measureText(label) <= available) return
            }
            title = TextUtils.ellipsize(label, ink, available, TextUtils.TruncateAt.END).toString()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            fade.draw(canvas)
            ink.color = Color.WHITE
            canvas.drawText(title, inset.toFloat(), titleBaseline, ink)
            item?.accentColor?.let { color ->
                ink.color = color
                canvas.drawRect(0f, (height - stripe).toFloat(), width.toFloat(), height.toFloat(), ink)
            }
        }
    }

    data class Filter(val key: String?, val label: String, val color: Int? = null)

    enum class Mode { SINGLE, MULTI }
    /** Dropdown list width: WRAP = longest label + padding + ✓ slot (min [WRAP_MIN_DP]); ANCHOR = anchor width (min ChoiceMenu.FALLBACK_WIDTH), like ChoiceMenu. */
    enum class WidthMode { WRAP, ANCHOR }
    const val WRAP_MIN_DP = 80

    class Options(
        val mode: Mode = Mode.MULTI,
        /** MULTI only: at most this many selected; null = unlimited. */
        val maxSelect: Int? = null,
        val columns: Int = 4,
        /** Header text from current selected indices; null hides the summary text. */
        val summary: ((List<Int>) -> String)? = { "已选 ${it.size}" },
        /** MULTI only: show 全选 / 全不选 (全选 hidden when maxSelect is set). */
        val bulkActions: Boolean = true,
        /** Minimum tile height in dp. */
        val tileMinHeight: Int = 66,
        /** Non-null enables filtering by label, caption and TileItem.searchText. */
        val searchHint: String? = null,
        val imageSize: Int = 40,
        /** Non-null renders a cover image with an overlaid title instead of a small icon. */
        val imageAspectRatio: Float? = null,
        val orderedSelection: Boolean = false,
        val normalizeSearch: (String) -> String = { it },
        val filters: List<Filter> = emptyList(),
        /** Keep chosen items before matching results, in selection order. */
        val keepSelectedVisible: Boolean = false,
        /** Show loading inside the card area; data controls stay disabled until replaced. */
        val loadingText: String? = null,
        /** A separate control below each selected portrait. All cells in its row reserve the same space. */
        val selectedFooter: ((index: Int) -> View)? = null,
    )

    /** Handle returned by [build], for embedding: read/replace the selection without rebuilding. */
    class Handle internal constructor(val view: LinearLayout, val selected: BooleanArray,
                                      private val apply: (BooleanArray) -> Unit,
                                      private val readSelection: () -> List<Int>) {
        fun indices() = readSelection()
        fun set(values: BooleanArray) = apply(values)
    }

    fun build(context: Context, items: List<TileItem>, selected: BooleanArray, options: Options = Options(), onChange: (List<Int>) -> Unit = {}): Handle {
        require(selected.size == items.size) { "selected.size must equal items.size" }
        // SINGLE with several preselected: keep the first (mutates the caller's array, like every other change here).
        if (options.mode == Mode.SINGLE && selected.count { it } > 1) { val first = selected.indexOf(true); selected.fill(false); selected[first] = true }
        val dp = { v: Int -> UiTheme.dp(context, v) }
        val multi = options.mode == Mode.MULTI
        val root = UiTheme.column(context).apply { setPadding(dp(12), 0, dp(12), 0) }
        val summary = UiTheme.text(context, "", 12f, UiTheme.muted)
        val painters = arrayOfNulls<() -> Unit>(items.size)
        val dimmed = BooleanArray(items.size)
        val visible = BooleanArray(items.size) { true }
        val order = if (options.orderedSelection) selected.indices.filter { selected[it] }.toMutableList() else null
        val cover = options.imageAspectRatio != null
        require(options.imageAspectRatio == null || options.imageAspectRatio.isFinite() && options.imageAspectRatio > 0)
        val searchKeys = items.map { item ->
            listOf(item.label, item.caption).map(options.normalizeSearch) +
                (item.normalizedSearchTerms ?: item.searchText.lines().map(options.normalizeSearch))
        }
        var searchQuery = ""
        var activeFilter = options.filters.firstOrNull()?.key
        var refreshFilter: () -> Unit = {}
        fun atLimit() = multi && options.maxSelect != null && selected.count { it } >= options.maxSelect
        fun dimFor(i: Int, limit: Boolean = atLimit()) = !selected[i] && (!items[i].enabled || limit)
        /** Repaint only tiles whose dimmed state flipped (e.g. limit reached / released). */
        fun refreshDim() {
            val limit = atLimit()
            for (i in items.indices) if (dimmed[i] != dimFor(i, limit)) painters[i]?.invoke()
        }
        fun indices() = order?.toList() ?: selected.indices.filter { selected[it] }
        fun changed() {
            refreshDim()
            order?.forEach { painters[it]?.invoke() }
            if (options.keepSelectedVisible) refreshFilter()
            val sel = indices(); options.summary?.let { summary.text = it(sel) }; onChange(sel)
        }
        fun assign(i: Int, v: Boolean) {
            if (selected[i] != v) {
                selected[i] = v
                if (v) order?.add(i) else order?.remove(i)
                painters[i]?.invoke()
            }
        }
        fun setAll(values: BooleanArray) {
            require(values.size == items.size) { "values.size must equal items.size" }
            var room = if (multi) options.maxSelect ?: Int.MAX_VALUE else 1
            values.forEachIndexed { i, v -> if (!v) assign(i, false) else if (selected[i]) room-- }
            values.forEachIndexed { i, v -> if (v && !selected[i] && items[i].enabled && room > 0) { assign(i, true); room-- } }
            changed()
        }

        // A short, wide dialog can keep search, attributes and the selection count on one line.
        val controls = if (!cover || options.searchHint == null || options.filters.isEmpty() || options.bulkActions) root
            else object : LinearLayout(context) {
                init { orientation = VERTICAL; gravity = Gravity.CENTER_VERTICAL }
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val inline = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                        MeasureSpec.getSize(widthMeasureSpec) >= dp(432)
                    if (inline != (orientation == HORIZONTAL)) {
                        orientation = if (inline) HORIZONTAL else VERTICAL
                        for (i in 0 until childCount) {
                            val params = getChildAt(i).layoutParams as LayoutParams
                            params.width = if (!inline) -1 else if (i < 2) 0 else -2
                            params.weight = if (!inline || i > 1) 0f else if (i == 0) .46f else .54f
                            params.leftMargin = if (inline && i > 0) dp(8) else 0
                            params.bottomMargin = if (inline) 0 else dp(6)
                        }
                        setPadding(0, 0, 0, if (inline) dp(6) else 0)
                    }
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                }
            }.also { root.addView(it, LinearLayout.LayoutParams(-1, -2)) }
        val head = UiTheme.row(context, Gravity.CENTER_VERTICAL).apply {
            addView(summary, LinearLayout.LayoutParams(0, -2, 1f))
            fun action(label: String, value: Boolean) = UiTheme.text(context, label, 13f, UiTheme.blue).apply {
                setTypeface(null, Typeface.BOLD); setPadding(dp(10), dp(6), dp(4), dp(6))
                isEnabled = options.loadingText == null
                // Bulk actions affect only the filtered results; hidden selections stay intact.
                setOnClickListener { setAll(BooleanArray(items.size) { if (visible[it]) value else selected[it] }) }
            }
            if (multi && options.bulkActions) {
                if (options.maxSelect == null) addView(action("全选", true))
                addView(action("全不选", false))
            }
        }
        if (options.summary != null || head.childCount > 1) controls.addView(head, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })

        fun paint(i: Int, tile: LinearLayout, name: TextView?, sub: TextView, caption: String, on: Boolean) {
            val dim = dimFor(i); dimmed[i] = dim
            // Disabled look: same tile, faded to 40% and greyed text; both themes stay legible.
            tile.alpha = if (dim) 0.4f else 1f
            tile.isEnabled = !dim
            val background = tile.background as? GradientDrawable
                ?: UiTheme.background(context, UiTheme.pale, 10).also { tile.background = it }
            background.setColor(if (on) ColorUtils.setAlphaComponent(UiTheme.blue, 0x2A) else UiTheme.pale)
            background.setStroke(dp(if (on) 2 else 1), if (on) UiTheme.blue else ColorUtils.setAlphaComponent(UiTheme.muted, 0x40))
            name?.setTextColor(if (on) UiTheme.blue else if (dim) UiTheme.muted else UiTheme.navy)
            if (cover) {
                sub.visibility = if (on) View.VISIBLE else View.GONE
                if (on) {
                    val badge = order?.indexOf(i)?.plus(1)?.toString() ?: "✓"
                    if (sub.text != badge) sub.text = badge
                }
            } else if (caption.isEmpty()) {
                // Captionless tiles (e.g. dropdown lists): one line, ✓ goes after the label.
                sub.visibility = View.GONE
                name!!.text = if (on) "${items[i].label}  ✓" else items[i].label
            } else sub.text = (if (on) "✓ " else "") + caption
            // Accessibility: TalkBack reads label + caption and the selected / disabled state.
            tile.isSelected = on
            tile.contentDescription = listOf(items[i].label, caption).filter { it.isNotEmpty() }.joinToString("，")
            if (on && order != null) tile.contentDescription = "${items[i].label}，" +
                context.getString(R.string.student_priority, order.indexOf(i) + 1)
        }
        val baseColumns = options.columns.coerceAtLeast(1)
        var cols = baseColumns
        val grid = UiTheme.column(context)
        val footerHeight = dp(28)
        val footerGap = dp(4)
        var footerCount = 0
        fun createTile(index: Int): LinearLayout {
            var i = index
            var item = items[i]
            val portrait = if (cover) Portrait(context) else null
            val name = if (cover) null else UiTheme.text(context, item.label, 11f).apply {
                setTypeface(null, Typeface.BOLD); maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END
                setLineSpacing(0f, 1.05f)
            }
            val sub = UiTheme.text(context, "", 10f, UiTheme.muted).apply {
                maxLines = 1; setPadding(0, dp(2), 0, 0)
            }
            val tile = (if (!cover) UiTheme.column(context) else object : LinearLayout(context) {
                init { orientation = VERTICAL }
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val width = MeasureSpec.getSize(widthMeasureSpec)
                    val height = ((width - dp(4)) / options.imageAspectRatio!!).toInt() + dp(4)
                    super.onMeasure(widthMeasureSpec,
                        MeasureSpec.makeMeasureSpec(maxOf(height, dp(options.tileMinHeight)), MeasureSpec.EXACTLY))
                }
            }).apply {
                val padding = dp(if (cover) 2 else 6)
                setPadding(padding, padding, padding, padding); minimumHeight = dp(options.tileMinHeight)
                gravity = Gravity.CENTER_VERTICAL
                if (cover) {
                    val panel = FrameLayout(context).apply {
                        background = UiTheme.background(context, UiTheme.pale, 8); clipToOutline = true
                    }
                    panel.addView(portrait, FrameLayout.LayoutParams(-1, -1))
                    sub.apply {
                        gravity = Gravity.CENTER; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
                        setPadding(dp(4), 0, dp(4), 0); minWidth = dp(22)
                        background = UiTheme.background(context, UiTheme.blue, 11)
                    }
                    panel.addView(sub, FrameLayout.LayoutParams(-2, dp(22), Gravity.TOP or Gravity.END).apply {
                        topMargin = dp(4); rightMargin = dp(4)
                    })
                    addView(panel, LinearLayout.LayoutParams(-1, -1))
                } else {
                    item.image?.let { image ->
                        name!!.gravity = Gravity.CENTER; sub.gravity = Gravity.CENTER
                        addView(ImageView(context).apply {
                            setImageDrawable(image.constantState?.newDrawable(context.resources)?.mutate() ?: image)
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        }, LinearLayout.LayoutParams(dp(options.imageSize), dp(options.imageSize)).apply {
                            gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(4)
                        })
                    }
                    addView(name, if (item.caption.isEmpty()) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(-1, 0, 1f)); addView(sub)
                }
                isClickable = true
            }
            val cell = if (cover && options.selectedFooter != null) UiTheme.column(context).apply {
                addView(tile, LinearLayout.LayoutParams(-1, -2))
            } else tile
            var footer: View? = null
            var paintedIndex = -1
            var paintedPriority = -1
            var paintedDim = false
            val repaint = {
                val priority = if (!selected[i]) 0 else (order?.indexOf(i) ?: 0) + 1
                if (!cover || paintedIndex != i || paintedPriority != priority || paintedDim != dimFor(i)) {
                    paint(i, tile, name, sub, item.caption, selected[i])
                    if (cover && options.selectedFooter != null) {
                        footer?.let(cell::removeView)
                        footer = if (!selected[i]) null else options.selectedFooter.invoke(i).also {
                            cell.addView(it, LinearLayout.LayoutParams(-1, footerHeight).apply { topMargin = footerGap })
                        }
                    }
                    paintedIndex = i
                    paintedPriority = priority
                    paintedDim = dimmed[i]
                }
            }
            if (cover) {
                cell.tag = CoverBinding { next ->
                    if (painters[i] === repaint) painters[i] = null
                    i = next; item = items[i]
                    portrait!!.bind(item)
                    if (tile.isAttachedToWindow) painters[i] = repaint
                    repaint()
                }
                tile.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) { painters[i] = repaint; repaint() }
                    override fun onViewDetachedFromWindow(v: View) {
                        if (painters[i] === repaint) painters[i] = null
                    }
                })
            } else { painters[i] = repaint; repaint() }
            tile.setOnClickListener {
                if (multi) {
                    if (!selected[i] && dimFor(i)) return@setOnClickListener
                    assign(i, !selected[i])
                } else {
                    // Re-tapping the selected tile still reports (dropdowns close on it); disabled ones never select.
                    if (!selected[i]) {
                        if (!item.enabled) return@setOnClickListener
                        selected.indices.forEach { if (it != i) assign(it, false) }
                        assign(i, true)
                    }
                }
                changed()
            }
            return cell
        }
        // Large portrait rosters recycle visible cards; the compact text/icon picker stays unchanged.
        val tiles = if (cover) emptyList() else items.indices.map(::createTile)
        var filtered = items.indices.toList()
        val adapter = object : BaseAdapter() {
            override fun getCount() = filtered.size
            override fun getItem(position: Int) = items[filtered[position]]
            override fun getItemId(position: Int) = filtered[position].toLong()
            override fun hasStableIds() = true
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                (convertView ?: createTile(filtered[position])).also {
                    val index = filtered[position]
                    (it.tag as CoverBinding).bind(index)
                    if (options.selectedFooter != null) {
                        // GridView lays out the next row from the last cell, which may be unselected.
                        val blank = position / cols * cols < footerCount && !selected[index]
                        it.setPadding(0, 0, 0, if (blank) footerHeight + footerGap else 0)
                    }
                }
        }
        fun viewportHeight(heightMeasureSpec: Int): Int {
            val limit = (context.resources.displayMetrics.heightPixels * .65f).toInt()
            return if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) limit
                else minOf(limit, View.MeasureSpec.getSize(heightMeasureSpec))
        }
        val covers = if (!cover) null else object : GridView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = MeasureSpec.getSize(widthMeasureSpec)
                // Keep the portrait and the hard-stage stepper at least 60dp wide in landscape.
                val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                cols = if (landscape) maxOf(baseColumns, (width + dp(5)) / dp(65)) else baseColumns
                numColumns = cols
                val cell = (width - dp(5) * (cols - 1)) / cols
                val height = maxOf(((cell - dp(4)) / options.imageAspectRatio!!).toInt() + dp(4), dp(options.tileMinHeight))
                val rows = (filtered.size + cols - 1) / cols
                val footerRows = (footerCount + cols - 1) / cols
                val desired = rows * height + maxOf(0, rows - 1) * dp(5) + footerRows * (footerHeight + footerGap)
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(
                    minOf(desired, viewportHeight(heightMeasureSpec)), MeasureSpec.EXACTLY))
            }
        }.apply {
            numColumns = cols; horizontalSpacing = dp(5); verticalSpacing = dp(5)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            selector = ColorDrawable(Color.TRANSPARENT)
            this.adapter = adapter
        }
        val empty = UiTheme.text(context, context.getString(R.string.picker_search_empty), 12f, UiTheme.muted).apply {
            gravity = Gravity.CENTER; visibility = View.GONE
        }
        fun filter(query: String, resetScroll: Boolean = true) {
            searchQuery = query
            val normalized = options.normalizeSearch(query)
            val pinned = if (options.keepSelectedVisible) indices() else emptyList()
            val matches = items.indices.filter { i ->
                val matchesSearch = normalized.isEmpty() || searchKeys[i].any { it.contains(normalized, ignoreCase = true) }
                val matchesCategory = activeFilter == null || items[i].filterKey == activeFilter
                visible[i] = matchesSearch && matchesCategory || options.keepSelectedVisible && selected[i]
                visible[i] && !(options.keepSelectedVisible && selected[i])
            }
            val result = pinned + matches
            val orderChanged = result != filtered
            filtered = result
            if (covers != null) {
                // Selected stages are pinned first, even when filtering. The order can stay the
                // same when the first unselected portrait is tapped, but the gaps still change.
                if (options.selectedFooter != null) footerCount = pinned.size
                if (orderChanged || options.selectedFooter != null) adapter.notifyDataSetChanged()
                if (resetScroll) covers.setSelection(0)
            } else {
                // Reuse small text/icon tiles while keeping their original selection indices.
                tiles.forEach { (it.parent as? ViewGroup)?.removeView(it) }
                grid.removeAllViews()
                var row: LinearLayout? = null
                filtered.forEachIndexed { count, i ->
                    val column = count % cols
                    if (column == 0) row = UiTheme.row(context).also {
                        grid.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
                    }
                    row!!.addView(tiles[i], LinearLayout.LayoutParams(0, -1, 1f).apply { if (column != 0) leftMargin = dp(5) })
                }
                repeat((cols - filtered.size % cols) % cols) {
                    row?.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = dp(5) })
                }
            }
            empty.visibility = if (filtered.isEmpty() && options.loadingText == null) View.VISIBLE else View.GONE
        }
        refreshFilter = { filter(searchQuery, resetScroll = false) }
        options.searchHint?.let { hint ->
            root.isFocusableInTouchMode = true // Do not open the keyboard until the user taps Search.
            val search = UiTheme.input(context).apply {
                this.hint = hint; contentDescription = hint; setSingleLine(true)
                isEnabled = options.loadingText == null
                imeOptions = EditorInfo.IME_ACTION_SEARCH
                setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
                compoundDrawableTintList = android.content.res.ColorStateList.valueOf(UiTheme.muted)
                compoundDrawablePadding = dp(8)
                doAfterTextChanged { filter(it.toString().trim()) }
            }
            controls.addView(search, 0, LinearLayout.LayoutParams(-1, dp(38)).apply { bottomMargin = dp(6) })
        }
        if (options.filters.isNotEmpty()) {
            val bar = UiTheme.row(context, Gravity.CENTER_VERTICAL).apply {
                setPadding(dp(3), dp(3), dp(3), dp(3))
                background = UiTheme.background(context, UiTheme.surface, 12).apply { setStroke(dp(1), UiTheme.border) }
            }
            val buttons = options.filters.map { filter ->
                UiTheme.text(context, filter.label, 11f).apply {
                    gravity = Gravity.CENTER; setSingleLine(true)
                    isEnabled = options.loadingText == null
                    setTypeface(null, Typeface.BOLD)
                    bar.addView(this, LinearLayout.LayoutParams(0, dp(28), 1f))
                }
            }
            fun paintFilters() {
                options.filters.forEachIndexed { i, filter ->
                    val on = filter.key == activeFilter
                    val color = filter.color?.let { if (Ui.night) ColorUtils.blendARGB(it, Color.WHITE, .3f) else it } ?: UiTheme.blue
                    buttons[i].apply {
                        isSelected = on
                        setTextColor(if (on) color else UiTheme.muted)
                        background = UiTheme.quietRipple(context,
                            if (on) ColorUtils.setAlphaComponent(color, 0x25) else Color.TRANSPARENT, 9)
                    }
                }
            }
            buttons.forEachIndexed { i, button -> button.setOnClickListener {
                activeFilter = options.filters[i].key
                paintFilters(); filter(searchQuery)
            } }
            paintFilters()
            controls.addView(bar, if (options.searchHint != null) 1 else 0,
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        }
        val loading = options.loadingText?.let { message ->
            object : LinearLayout(context) {
                init { orientation = VERTICAL }
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(
                        viewportHeight(heightMeasureSpec), MeasureSpec.EXACTLY))
                }
            }.apply {
                gravity = Gravity.CENTER
                addView(ProgressBar(context).apply {
                    indeterminateTintList = android.content.res.ColorStateList.valueOf(UiTheme.blue)
                }, LinearLayout.LayoutParams(dp(24), dp(24)))
                addView(UiTheme.text(context, message, 12f, UiTheme.muted),
                    LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })
            }
        }
        root.addView(loading ?: covers ?: grid, LinearLayout.LayoutParams(-1, -2))
        root.addView(empty)
        filter("")
        options.summary?.let { summary.text = it(indices()) }
        return Handle(root, selected, ::setAll, ::indices)
    }

    /** Dialog helper: OK returns selected indices; Cancel discards (caller's array is not touched). */
    fun show(context: Context, title: String, items: List<TileItem>, initial: BooleanArray, options: Options = Options(), onDone: (List<Int>) -> Unit) {
        val working = initial.copyOf()
        val handle = build(context, items, working, options)
        UiTheme.dialog(context).setTitle(title)
            .setView(if (options.imageAspectRatio != null) handle.view else ScrollView(context).apply { addView(handle.view) })
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_ok) { _, _ -> onDone(handle.indices()) }
            .show()
    }

    /** Result of [dropdown]: [above] = flipped up because there was no room below; x/y = popup top-left on screen. */
    class Dropdown internal constructor(val popup: PopupWindow, val handle: Handle?, val above: Boolean, val x: Int, val y: Int, val width: Int, val height: Int) {
        fun dismiss() = popup.dismiss()
    }

    /**
     * Single-select list popup at [anchor], drawn exactly like [ChoiceMenu] (same rows, ✓ slot, colours, card,
     * elevation). Width per [widthMode]: WRAP (default) fits the longest label; ANCHOR = ChoiceMenu's anchor width.
     * Left edge aligns with the anchor's start, clamped inside the window. Tapping an enabled item calls [onPick]
     * (only when it differs from [selectedIndex]) and closes. Disabled items are faded and inert. Captions are not shown.
     */
    fun dropdown(anchor: View, items: List<TileItem>, selectedIndex: Int, anchorRect: Rect? = null, widthMode: WidthMode = WidthMode.WRAP, onPick: (Int) -> Unit): Dropdown {
        val context = anchor.context
        val dp = { v: Int -> UiTheme.dp(context, v) }
        val content = UiTheme.column(context).apply { val p = dp(ChoiceMenu.PADDING); setPadding(p, p, p, p) }
        val scroll = ScrollView(context).apply { addView(content) }
        val card = FrameLayout(context).apply {
            background = ChoiceMenu.panelBackground(context); clipToOutline = true; addView(scroll)
            if (android.os.Build.VERSION.SDK_INT >= 28) accessibilityPaneTitle = "选项"
        }
        val width = when (widthMode) {
            WidthMode.ANCHOR -> maxOf(anchorRect?.width() ?: anchor.width, dp(ChoiceMenu.FALLBACK_WIDTH))
            WidthMode.WRAP -> {
                // Longest label measured bold (the selected style), + row text padding 8+4, ✓ slot, panel padding both sides.
                val paint = UiTheme.text(context, "", ChoiceMenu.TEXT_SP).paint.apply { isFakeBoldText = true }
                val text = items.maxOfOrNull { paint.measureText(it.label) }?.let { kotlin.math.ceil(it).toInt() } ?: 0
                maxOf(text + dp(8 + 4 + ChoiceMenu.CHECK_WIDTH + 2 * ChoiceMenu.PADDING + 2), dp(WRAP_MIN_DP))
            }
        }
        lateinit var dd: Dropdown
        items.forEachIndexed { i, item ->
            content.addView(ChoiceMenu.row(context, item.label, i == selectedIndex, item.enabled) {
                dd.dismiss(); if (i != selectedIndex) onPick(i)
            }, LinearLayout.LayoutParams(-1, dp(ChoiceMenu.ROW_HEIGHT)))
        }
        dd = place(anchor, anchorRect, card, width, ChoiceMenu.panelHeight(context, items.size), dp(ChoiceMenu.ELEVATION), null) {}
        if (selectedIndex > 0) scroll.post { scroll.scrollTo(0, selectedIndex * dp(ChoiceMenu.ROW_HEIGHT) - dd.height / 3) }
        return dd
    }

    /**
     * Anchored popup version of [build] (grid or list of tiles): same items / modes / maxSelect / disabled / captions /
     * columns. SINGLE: tapping an enabled tile reports `[index]` and closes; outside tap closes without a callback.
     * MULTI: the selection is reported once, on dismiss (outside tap included).
     * For a plain single-select list prefer the ChoiceMenu-styled overload above.
     */
    fun dropdown(anchor: View, items: List<TileItem>, selected: BooleanArray, options: Options, anchorRect: Rect? = null, onDone: (List<Int>) -> Unit): Dropdown {
        val context = anchor.context
        val dp = { v: Int -> UiTheme.dp(context, v) }
        val cols = options.columns.coerceAtLeast(1)
        val single = options.mode == Mode.SINGLE
        var picked = false
        lateinit var dd: Dropdown
        // Like show(): work on a copy, so the caller's array only changes through onDone.
        val handle = build(context, items, selected.copyOf(), options) { sel -> if (single && sel.isNotEmpty()) { picked = true; dd.dismiss() } }
        handle.view.setPadding(dp(6), dp(2), dp(6), dp(8))
        val scroll = if (options.imageAspectRatio != null) handle.view else ScrollView(context).apply { addView(handle.view) }
        val card = FrameLayout(context).apply {
            background = ChoiceMenu.panelBackground(context); clipToOutline = true; addView(scroll)
            if (android.os.Build.VERSION.SDK_INT >= 28) accessibilityPaneTitle = "选项"
        }
        val width = if (cols == 1) maxOf(anchorRect?.width() ?: anchor.width, dp(ChoiceMenu.FALLBACK_WIDTH)) else cols * dp(84) + dp(24)
        card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        dd = place(anchor, anchorRect, card, width, card.measuredHeight, dp(ChoiceMenu.ELEVATION), handle) {
            if (!single || picked) onDone(handle.indices())
        }
        handle.selected.indexOfFirst { it }.takeIf { it > 0 && scroll is ScrollView }?.let { i -> scroll.post { scroll.scrollTo(0, (i / cols) * dp(options.tileMinHeight + 5) - dd.height / 3) } }
        return dd
    }

    /** Shared placement: below the anchor, flipped above when it doesn't fit and there is more room there; capped + scrolls. */
    private fun place(anchor: View, anchorRect: Rect?, card: View, wantWidth: Int, wantHeight: Int, elevation: Int, handle: Handle?, onDismiss: () -> Unit): Dropdown {
        val context = anchor.context
        val dp = { v: Int -> UiTheme.dp(context, v) }
        val rect = anchorRect ?: IntArray(2).let { anchor.getLocationOnScreen(it); Rect(it[0], it[1], it[0] + anchor.width, it[1] + anchor.height) }
        val frame = Rect().also { anchor.getWindowVisibleDisplayFrame(it) }
        if (frame.isEmpty) frame.set(0, 0, context.resources.displayMetrics.widthPixels, context.resources.displayMetrics.heightPixels)
        val margin = dp(8); val gap = dp(ChoiceMenu.GAP)
        val width = wantWidth.coerceAtMost(frame.width() - 2 * margin)
        val below = frame.bottom - rect.bottom - gap - margin
        val aboveRoom = rect.top - frame.top - gap - margin
        val above = wantHeight > below && aboveRoom > below
        val height = wantHeight.coerceAtMost(if (above) aboveRoom else below).coerceAtLeast(dp(48))
        val x = rect.left.coerceIn(frame.left + margin, (frame.right - margin - width).coerceAtLeast(frame.left + margin))
        val y = if (above) rect.top - gap - height else rect.bottom + gap
        val window = PopupWindow(card, width, height, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT)) // required for outside-tap dismiss on older APIs
            animationStyle = 0 // appears in place: no slide/fade flash
            this.elevation = elevation.toFloat()
        }
        val detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { window.dismiss() }
        }
        anchor.addOnAttachStateChangeListener(detach)
        window.setOnDismissListener {
            anchor.removeOnAttachStateChangeListener(detach)
            onDismiss()
        }
        // showAtLocation is relative to the parent window, including inside a dialog.
        val origin = IntArray(2).also { anchor.rootView.getLocationOnScreen(it) }
        window.showAtLocation(anchor, Gravity.NO_GRAVITY, x - origin[0], y - origin[1])
        return Dropdown(window, handle, above, x, y, width, height)
    }
}
