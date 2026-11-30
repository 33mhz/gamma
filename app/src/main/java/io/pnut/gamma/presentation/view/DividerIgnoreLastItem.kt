package io.pnut.gamma.presentation.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.withSave
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.RecyclerView
import io.pnut.gamma.R
import io.pnut.gamma.presentation.adapter.BaseListRecyclerViewAdapter
import kotlin.math.roundToInt

class DividerIgnoreLastItem(context: Context?, orientation: Int, private val reverse: Boolean = false) :
    DividerItemDecoration(context, orientation) {
    companion object {
        const val HORIZONTAL = LinearLayout.HORIZONTAL
        const val VERTICAL = LinearLayout.VERTICAL
    }

    private var mDivider: Drawable? = null
    private var mOrientation: Int = orientation
    private val mBounds = Rect()

    var markerItemKey: String? = null

    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private var markerHeightPx: Int = 0
    private var markerMarginTopPx: Int = 0
    private var markerMarginBottomPx: Int = 0
    private var markerInsetPx: Int = 0

    init {
        context?.let { ctx ->
            val typedValue = TypedValue()
            val color = if (ctx.theme.resolveAttribute(androidx.appcompat.R.attr.colorPrimary, typedValue, true)) {
                typedValue.data
            } else {
                ContextCompat.getColor(ctx, R.color.colorPrimary)
            }
            markerPaint.color = color
            val density = ctx.resources.displayMetrics.density
            markerHeightPx = (3 * density).roundToInt()
            markerMarginTopPx = (8 * density).roundToInt()
            markerMarginBottomPx = (8 * density).roundToInt()
            markerInsetPx = (16 * density).roundToInt()
        }
    }

    private val totalMarkerSpace: Int
        get() = markerMarginTopPx + markerHeightPx + markerMarginBottomPx

    override fun setDrawable(drawable: Drawable) {
        mDivider = drawable
    }

    private fun isMarkerItem(parent: RecyclerView, pos: Int): Boolean {
        val key = markerItemKey ?: return false
        if (pos < 0) return false
        val adapter = parent.adapter as? BaseListRecyclerViewAdapter<*, *> ?: return false
        return adapter.getItemWrapper(pos)?.uniqueKey == key
    }

    override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        if (parent.layoutManager == null || mDivider == null) {
            return
        }
        if (mOrientation == VERTICAL) {
            drawVertical(c, parent)
        } else {
            drawHorizontal(c, parent)
        }
    }

    private fun drawVertical(canvas: Canvas, parent: RecyclerView) {
        canvas.withSave {
            val left: Int
            val right: Int

            if (parent.clipToPadding) {
                left = parent.paddingLeft
                right = parent.width - parent.paddingRight
                clipRect(
                    left, parent.paddingTop, right,
                    parent.height - parent.paddingBottom
                )
            } else {
                left = 0
                right = parent.width
            }
            val childCount = parent.childCount
            for (i in 0 until childCount) {
                val child = parent.getChildAt(i)
                val pos = parent.getChildAdapterPosition(child)

                if (pos != RecyclerView.NO_POSITION && isMarkerItem(parent, pos)) {
                    val childTop = child.top + child.translationY.roundToInt()
                    val lineTop = (childTop - markerMarginBottomPx - markerHeightPx).toFloat()
                    val lineBottom = lineTop + markerHeightPx
                    val lineLeft = (left + markerInsetPx).toFloat()
                    val lineRight = (right - markerInsetPx).toFloat()
                    val cornerRadius = markerHeightPx / 2f
                    canvas.drawRoundRect(lineLeft, lineTop, lineRight, lineBottom, cornerRadius, cornerRadius, markerPaint)
                }

                // ignore last item
                if (isLastItem(parent, i)) continue
                parent.getDecoratedBoundsWithMargins(child, mBounds)
                val bottom = mBounds.bottom + child.translationY.roundToInt()
                val top = bottom - mDivider!!.intrinsicHeight
                mDivider!!.setBounds(left, top, right, bottom)
                mDivider!!.draw(this)
            }
        }
    }

    private fun isLastItem(parent: RecyclerView, childItemPos: Int): Boolean {
        val child = parent.getChildAt(childItemPos)
        val pos = parent.getChildAdapterPosition(child)
        return (parent.adapter?.itemCount ?: 0) - 1 == pos
    }

    private fun drawHorizontal(canvas: Canvas, parent: RecyclerView) {
        canvas.withSave {
            val top: Int
            val bottom: Int

            if (parent.clipToPadding) {
                top = parent.paddingTop
                bottom = parent.height - parent.paddingBottom
                clipRect(
                    parent.paddingLeft, top,
                    parent.width - parent.paddingRight, bottom
                )
            } else {
                top = 0
                bottom = parent.height
            }

            val childCount = parent.childCount
            for (i in 0 until childCount) {
                val child = parent.getChildAt(i)
                if (isLastItem(parent, i)) continue
                parent.layoutManager!!.getDecoratedBoundsWithMargins(child, mBounds)
                val right = mBounds.right + child.translationX.roundToInt()
                val left = right - mDivider!!.intrinsicWidth
                mDivider!!.setBounds(left, top, right, bottom)
                mDivider!!.draw(this)
            }
        }
    }

    override fun getItemOffsets(
        outRect: Rect, view: View, parent: RecyclerView,
        state: RecyclerView.State
    ) {
        if (mDivider == null) {
            outRect.set(0, 0, 0, 0)
            return
        }
        val pos = parent.getChildAdapterPosition(view)
        val isMarker = isMarkerItem(parent, pos)
        val topOffset = if (isMarker) totalMarkerSpace else 0

        if (mOrientation == VERTICAL) {
            outRect.set(0, topOffset, 0, mDivider!!.intrinsicHeight)
        } else {
            outRect.set(0, 0, mDivider!!.intrinsicWidth, 0)
        }
    }
}
