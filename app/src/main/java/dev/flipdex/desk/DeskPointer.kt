package dev.flipdex.desk

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.AnimationDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.PointerIcon
import android.view.WindowManager
import android.widget.ImageView

/**
 * Draws the mouse pointer in its own translucent overlay window above the DeX surface.
 * Uses Android's native system pointer icons with a crisp fallback arrow if loading fails.
 */
class DeskPointer(private val view: ImageView, iconContext: Context) {
    private class Icon(val drawable: Drawable, val hotX: Float, val hotY: Float)

    private val fallback = Icon(FallbackArrowDrawable(), 2f, 2f)
    private var icons = NAMES.keys.associateWith { load(iconContext, it) }
    private var type = -1
    private var x = 0f
    private var y = 0f
    private var deskX = 0f
    private var deskY = 0f
    private var down = false

    @Volatile
    var windows: List<DeskWindow> = emptyList()
        set(value) {
            field = value
            view.post { update() }
        }

    var systemIcon = PointerIcon.TYPE_ARROW
        set(value) {
            field = value
            update()
        }

    var overText = false
        set(value) {
            field = value
            update()
        }

    fun moved(screenX: Float, screenY: Float, down: Boolean, virtualX: Float = screenX, virtualY: Float = screenY) {
        this.x = screenX
        this.y = screenY
        this.deskX = virtualX
        this.deskY = virtualY
        this.down = down
        update()
    }

    fun updateDensity(dpi: Int) {
        val ctx = view.context.createConfigurationContext(android.content.res.Configuration().apply { densityDpi = dpi })
        icons = NAMES.keys.associateWith { load(ctx, it) }
        type = -1
        update()
    }

    private fun update() {
        val was = type
        if (!down) show(pick())
        val icon = icons[type] ?: icons[PointerIcon.TYPE_ARROW] ?: fallback
        val lp = view.layoutParams as? WindowManager.LayoutParams ?: return
        val nx = (x - icon.hotX).toInt()
        val ny = (y - icon.hotY).toInt()
        if (nx == lp.x && ny == lp.y && type == was) return
        lp.x = nx
        lp.y = ny
        runCatching { view.context.getSystemService(WindowManager::class.java).updateViewLayout(view, lp) }
    }

    private fun pick(): Int {
        if (windows.any { it.starting }) return PointerIcon.TYPE_WAIT
        resizeAt()?.let { return it }
        return when {
            overText -> PointerIcon.TYPE_TEXT
            systemIcon in NAMES -> systemIcon
            else -> PointerIcon.TYPE_ARROW
        }
    }

    private fun resizeAt(): Int? {
        for (w in windows) {
            val b = w.bounds
            if (!w.visible || b.isEmpty) continue
            if (deskX < b.left - EDGE_OUT || deskX > b.right + EDGE_OUT || deskY < b.top - EDGE_OUT || deskY > b.bottom + EDGE_OUT) {
                continue
            }
            val l = deskX < b.left + EDGE_IN
            val r = deskX > b.right - EDGE_IN
            val t = deskY < b.top + EDGE_IN
            val bt = deskY > b.bottom - EDGE_IN
            return when {
                (l && t) || (r && bt) -> PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW
                (r && t) || (l && bt) -> PointerIcon.TYPE_TOP_RIGHT_DIAGONAL_DOUBLE_ARROW
                l || r -> PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW
                t || bt -> PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW
                else -> null
            }
        }
        return null
    }

    private fun show(t: Int) {
        if (t == type) return
        val icon = icons[t] ?: icons[PointerIcon.TYPE_ARROW] ?: fallback
        type = t
        (view.drawable as? AnimationDrawable)?.stop()
        view.setImageDrawable(icon.drawable)
        (icon.drawable as? AnimationDrawable)?.start()
        val lp = view.layoutParams as? WindowManager.LayoutParams ?: return
        lp.width = icon.drawable.intrinsicWidth.coerceAtLeast(24)
        lp.height = icon.drawable.intrinsicHeight.coerceAtLeast(24)
    }

    private class FallbackArrowDrawable : Drawable() {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = 2f
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path().apply {
            moveTo(2f, 2f)
            lineTo(2f, 24f)
            lineTo(8f, 18.5f)
            lineTo(13f, 27f)
            lineTo(16f, 25.5f)
            lineTo(11f, 17f)
            lineTo(18.5f, 17f)
            close()
        }

        override fun draw(canvas: Canvas) {
            canvas.drawPath(path, fill)
            canvas.drawPath(path, stroke)
        }

        override fun getIntrinsicWidth() = 24
        override fun getIntrinsicHeight() = 30
        override fun setAlpha(alpha: Int) { fill.alpha = alpha; stroke.alpha = alpha }
        override fun setColorFilter(cf: ColorFilter?) { fill.colorFilter = cf; stroke.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private companion object {
        const val TAG = "FlipDeXPointer"
        const val EDGE_OUT = 10
        const val EDGE_IN = 4

        val NAMES = mapOf(
            PointerIcon.TYPE_ARROW to "pointer_arrow",
            PointerIcon.TYPE_WAIT to "pointer_wait",
            PointerIcon.TYPE_HAND to "pointer_hand",
            PointerIcon.TYPE_CROSSHAIR to "pointer_crosshair",
            PointerIcon.TYPE_TEXT to "pointer_text",
            PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW to "pointer_horizontal_double_arrow",
            PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW to "pointer_vertical_double_arrow",
            PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW to "pointer_top_left_diagonal_double_arrow",
            PointerIcon.TYPE_TOP_RIGHT_DIAGONAL_DOUBLE_ARROW to "pointer_top_right_diagonal_double_arrow",
        )

        fun load(ctx: Context, type: Int): Icon? = runCatching {
            val res = ctx.resources
            val id = res.getIdentifier("${NAMES.getValue(type)}_icon", "drawable", "android")
            if (id == 0) return null
            val xml = res.getXml(id)
            while (xml.next() != org.xmlpull.v1.XmlPullParser.START_TAG) Unit
            val attrs = intArrayOf(android.R.attr.bitmap, android.R.attr.hotSpotX, android.R.attr.hotSpotY)
            val a = res.obtainAttributes(android.util.Xml.asAttributeSet(xml), attrs)
            val theme = res.newTheme().apply {
                listOf("PointerIconVectorStyleFillBlack", "PointerIconVectorStyleStrokeWhite").forEach { style ->
                    res.getIdentifier(style, "style", "android").takeIf { it != 0 }?.let { applyStyle(it, true) }
                }
            }
            val drawable = res.getDrawable(a.getResourceId(0, 0), theme)
            Icon(drawable, a.getDimension(1, 0f), a.getDimension(2, 0f)).also {
                a.recycle()
                xml.close()
            }
        }.onFailure { Log.w(TAG, "Could not load system pointer $type", it) }.getOrNull()
    }
}
