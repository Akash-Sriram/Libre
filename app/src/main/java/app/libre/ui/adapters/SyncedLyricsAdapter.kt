package app.libre.ui.adapters

import android.content.Context
import android.graphics.Typeface
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import app.libre.helpers.ThemeHelper
import app.libre.lyrics.SyncedLine

class CenterSmoothScroller(context: Context) : LinearSmoothScroller(context) {
    override fun calculateDtToFit(viewStart: Int, viewEnd: Int, boxStart: Int, boxEnd: Int, snapPreference: Int): Int {
        return (boxStart + (boxEnd - boxStart) / 2) - (viewStart + (viewEnd - viewStart) / 2)
    }

    override fun calculateSpeedPerPixel(displayMetrics: DisplayMetrics): Float {
        return 80f / displayMetrics.densityDpi
    }
}

class SyncedLyricsAdapter(
    private val lines: List<SyncedLine>,
    private val isPlainMode: Boolean = false,
    private val onLineClick: (SyncedLine) -> Unit
) : RecyclerView.Adapter<SyncedLyricsAdapter.ViewHolder>() {

    companion object {
        private const val PAYLOAD_ACTIVE = "payload_active"
    }

    var currentPosition: Int = -1
        set(value) {
            if (field != value) {
                val old = field
                field = value
                if (old in lines.indices) notifyItemChanged(old, PAYLOAD_ACTIVE)
                if (value in lines.indices) notifyItemChanged(value, PAYLOAD_ACTIVE)
            }
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val textView = TextView(parent.context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(40, 22, 40, 22)
            gravity = Gravity.CENTER_HORIZONTAL
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setLineSpacing(0f, 1.3f)
        }
        return ViewHolder(textView)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty()) {
            applyLineState(holder, isCurrent = (position == currentPosition))
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val line = lines[position]
        holder.textView.text = line.text
        applyLineState(holder, isCurrent = (position == currentPosition))

        holder.textView.setOnClickListener {
            holder.textView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            onLineClick(line)
        }
    }

    private fun applyLineState(holder: ViewHolder, isCurrent: Boolean) {
        val context = holder.textView.context
        val activeColor = ThemeHelper.getThemeColor(context, com.google.android.material.R.attr.colorOnSurface)
        if (isPlainMode) {
            holder.textView.typeface = Typeface.DEFAULT
            holder.textView.setTextColor(activeColor)
            holder.textView.textSize = 18f
            holder.textView.alpha = 0.9f
            holder.textView.scaleX = 1.0f
            holder.textView.scaleY = 1.0f
            return
        }
        val inactiveColor = ThemeHelper.getThemeColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant)
        holder.textView.animate().cancel()
        holder.textView.setTextColor(if (isCurrent) activeColor else inactiveColor)
        holder.textView.alpha = if (isCurrent) 1.0f else 0.38f
        holder.textView.scaleX = 1.0f
        holder.textView.scaleY = 1.0f
    }

    override fun getItemCount(): Int = lines.size

    class ViewHolder(val textView: TextView) : RecyclerView.ViewHolder(textView)
}
