package io.pnut.gamma.presentation.util

import android.content.Context
import androidx.recyclerview.widget.LinearSmoothScroller

class SmoothScroller(context: Context) : LinearSmoothScroller(context) {
    init {
        targetPosition = 0
    }

    override fun getVerticalSnapPreference(): Int {
        return SNAP_TO_START
    }
}
