package io.github.offlineglass.hook.adapters.fanqie

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.localizeNavigationLabel
import io.github.offlineglass.hook.navigation.TextNavigationStyle

/**
 * Redraws Tomato Free Novel's text-only bottom tabs in both optical and foreground passes,
 * while Surification keeps hidden tabs as View.GONE on the native source row.
 */
internal class FanqieNavigationArtwork {
    private data class Label(val text: String, val native: TextView?, val badge: View?, val dot: View?)

    private val paint = TextNavigationStyle.labelPaint()
    private val metrics = Paint.FontMetrics()
    private var labels: List<Label>? = null
    val ready get() = labels != null

    fun bind(cells: List<View>?, pages: List<FanqiePage?>?) {
        labels = cells?.takeIf { it.isNotEmpty() }?.mapIndexed { index, cell ->
            val native = title(cell)
            val value = native?.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
                ?: pages?.getOrNull(index)?.label
                ?: return clear()
            val siblings = (native?.parent as? ViewGroup)?.let { parent ->
                (0 until parent.childCount).map(parent::getChildAt).filter {
                    it !== native && !it.isClickable && it.background is GradientDrawable
                }
            }.orEmpty()
            val badge = native?.let { title ->
                siblings.filterIsInstance<TextView>().singleOrNull { it.textSize < title.textSize }
            }
            val dot = siblings.singleOrNull { it.javaClass == View::class.java }
            Label(value, native, badge, dot)
        }
    }

    private fun clear() {
        labels = null
    }

    fun draw(canvas: Canvas, frame: AdapterNavigationFrame, darkSurface: Boolean, nativeSelection: Int?): Unit = with(frame) {
        val current = labels ?: return
        val selected = nativeSelection ?: selectedIndex
        val masking = navigationOpticalMix > 0f
        val maskColor = if (!masking) null else if (hideSelectedForOptics) {
            current.getOrNull(selected)?.native?.currentTextColor
        } else {
            current.getOrNull(enabledIndices.firstOrNull { it != selected } ?: selected)?.native?.currentTextColor
        }
        val centerY = height / 2f
        val inset = 4f * density
        paint.textSize = TextNavigationStyle.expandedTextSize(scaledDensity)
        paint.getFontMetrics(metrics)
        val baseline = centerY - (metrics.ascent + metrics.descent) / 2f
        val scale = TextNavigationStyle.labelScale(extraScale, 0f)
        for ((visual, index) in enabledIndices.withIndex()) {
            val label = current.getOrNull(index) ?: continue
            val x = inset + (visual + .5f) * slotWidth
            val nativeColor = maskColor ?: label.native?.currentTextColor
            paint.color = nativeColor?.takeIf { Color.alpha(it) >= 16 }
                ?: if (darkSurface || darkGlass) Color.WHITE else Color.rgb(40, 40, 40)
            val save = canvas.save()
            canvas.scale(scale, scale, x, centerY)
            val text = localizeNavigationLabel(label.text)
            canvas.drawText(text, x, baseline, paint)
            val badge = label.badge?.takeIf { it.visibility == View.VISIBLE }
            val dot = label.dot?.takeIf { it.visibility == View.VISIBLE }
            if (label.native != null && (badge != null || dot != null)) {
                val textRight = x + paint.measureText(text) / 2f
                val textTop = baseline + metrics.ascent
                drawBadge(canvas, badge, label.native, textRight, textTop, density)
                drawBadge(canvas, dot, label.native, textRight, textTop, density)
            }
            canvas.restoreToCount(save)
        }
    }

    private fun drawBadge(
        canvas: Canvas, badge: View?, title: TextView, textRight: Float, textTop: Float, density: Float,
    ) {
        if (badge == null || badge.width <= 0 || badge.height <= 0) return
        val x = textRight + (badge.x - title.x - title.width).coerceIn(-8f * density, 8f * density)
        val y = textTop + (badge.y - title.y).coerceIn(-8f * density, 8f * density)
        val saved = canvas.save()
        canvas.translate(x, y)
        badge.draw(canvas)
        canvas.restoreToCount(saved)
    }

    companion object {
        fun title(cell: View): TextView? {
            val all = titleViews(cell, 4).toList()
            return all.singleOrNull { it.javaClass.name == "com.dragon.read.base.basescale.ScaleTextView" }
                ?: all.filter { it.visibility == View.VISIBLE && !it.text.isNullOrBlank() }
                    .maxByOrNull { it.textSize }
        }

        private fun titleViews(view: View, depth: Int): Sequence<TextView> = sequence {
            if (view is TextView) yield(view)
            if (view is ViewGroup && depth > 0) {
                for (index in 0 until view.childCount) yieldAll(titleViews(view.getChildAt(index), depth - 1))
            }
        }
    }
}
