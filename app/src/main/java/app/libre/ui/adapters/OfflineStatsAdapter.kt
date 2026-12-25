package app.libre.ui.adapters

import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.libre.api.obj.StreamItem
import app.libre.databinding.ItemOfflineSectionHeaderBinding
import app.libre.databinding.ItemOfflineShelfTrackBinding
import app.libre.extensions.addSpringTouchFeedback
import app.libre.extensions.dpToPx
import app.libre.extensions.toID
import app.libre.helpers.ImageHelper
import app.libre.helpers.ListeningStatsHelper
import app.libre.helpers.ListeningStatsReport
import app.libre.helpers.LocalAudioMatcher
import app.libre.helpers.ThemeHelper
import app.libre.ui.adapters.callbacks.DiffUtilItemCallback
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

sealed class OfflineStatsRow(val rowId: String) {
    data class OverviewCard(
        val report: ListeningStatsReport,
        val onPlayUnheard: () -> Unit
    ) : OfflineStatsRow("overview:${report.totalPlays}:${report.playedTracks}:${report.totalTracks}")

    data class Header(
        val id: String,
        val title: String,
        val trailingLabel: String? = null,
        val onTrailingClick: (() -> Unit)? = null
    ) : OfflineStatsRow("header:$id")

    data class GroupStat(
        val category: String,
        val rank: Int,
        val name: String,
        val subtitle: String,
        val onClick: () -> Unit
    ) : OfflineStatsRow("group:$category:$name:$rank")

    data class Track(
        val sectionTag: String,
        val item: StreamItem,
        val badgeText: String,
        val queueSource: List<StreamItem>
    ) : OfflineStatsRow("track:$sectionTag:${item.url.orEmpty()}:$badgeText")
}

class OfflineStatsAdapter(
    private val onTrackClick: (StreamItem, List<StreamItem>) -> Unit
) : ListAdapter<OfflineStatsRow, RecyclerView.ViewHolder>(
    DiffUtilItemCallback(
        areItemsTheSame = { old, new -> old.rowId == new.rowId },
        areContentsTheSame = { old, new -> old == new }
    )
) {

    class OverviewHolder(val card: MaterialCardView, val container: LinearLayout) : RecyclerView.ViewHolder(card)
    class HeaderHolder(val binding: ItemOfflineSectionHeaderBinding) : RecyclerView.ViewHolder(binding.root)
    class GroupStatHolder(val row: LinearLayout, val rankView: TextView, val titleView: TextView, val subView: TextView) : RecyclerView.ViewHolder(row)
    class TrackHolder(val binding: ItemOfflineShelfTrackBinding) : RecyclerView.ViewHolder(binding.root)

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is OfflineStatsRow.OverviewCard -> VIEW_OVERVIEW
        is OfflineStatsRow.Header -> VIEW_HEADER
        is OfflineStatsRow.GroupStat -> VIEW_GROUP
        is OfflineStatsRow.Track -> VIEW_TRACK
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        val inflater = LayoutInflater.from(ctx)
        return when (viewType) {
            VIEW_OVERVIEW -> {
                val card = MaterialCardView(ctx).apply {
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        val m = 12f.dpToPx()
                        setMargins(m, m / 2, m, m / 2)
                    }
                    radius = 16f.dpToPx().toFloat()
                    cardElevation = 0f
                    setCardBackgroundColor(ThemeHelper.getThemeColor(ctx, com.google.android.material.R.attr.colorSurfaceContainerHigh))
                }
                val container = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    val p = 16f.dpToPx()
                    setPadding(p, p, p, p)
                }
                card.addView(container)
                OverviewHolder(card, container)
            }
            VIEW_HEADER -> HeaderHolder(ItemOfflineSectionHeaderBinding.inflate(inflater, parent, false))
            VIEW_GROUP -> {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    val h = 16f.dpToPx()
                    val v = 10f.dpToPx()
                    setPadding(h, v, h, v)
                    val outVal = android.util.TypedValue()
                    ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, outVal, true)
                    setBackgroundResource(outVal.resourceId)
                    isClickable = true
                    isFocusable = true
                }
                val rank = TextView(ctx).apply {
                    textSize = 14f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(ThemeHelper.getThemeColor(ctx, androidx.appcompat.R.attr.colorPrimary))
                    layoutParams = LinearLayout.LayoutParams(28f.dpToPx(), ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                val textCol = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val title = TextView(ctx).apply {
                    textSize = 15f
                    setTextColor(ThemeHelper.getThemeColor(ctx, com.google.android.material.R.attr.colorOnSurface))
                    maxLines = 1
                }
                val sub = TextView(ctx).apply {
                    textSize = 12.5f
                    setTextColor(ThemeHelper.getThemeColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant))
                    maxLines = 1
                }
                textCol.addView(title)
                textCol.addView(sub)
                row.addView(rank)
                row.addView(textCol)
                GroupStatHolder(row, rank, title, sub)
            }
            else -> TrackHolder(ItemOfflineShelfTrackBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is OfflineStatsRow.OverviewCard -> bindOverview(holder as OverviewHolder, row)
            is OfflineStatsRow.Header -> with((holder as HeaderHolder).binding) {
                sectionTitle.text = row.title
                sectionSubtitle.isGone = true
                if (!row.trailingLabel.isNullOrBlank()) {
                    sectionAction.text = row.trailingLabel
                    sectionAction.isVisible = true
                    sectionAction.setOnClickListener { row.onTrailingClick?.invoke() }
                } else {
                    sectionAction.isGone = true
                }
            }
            is OfflineStatsRow.GroupStat -> with(holder as GroupStatHolder) {
                rankView.text = "${row.rank}."
                titleView.text = row.name
                subView.text = row.subtitle
                this.row.setOnClickListener { row.onClick() }
            }
            is OfflineStatsRow.Track -> with((holder as TrackHolder).binding) {
                val item = row.item
                val vid = item.url.orEmpty().toID()
                val titleText = LocalAudioMatcher.getTitleFromFile(vid, item.title) ?: item.title.orEmpty()
                val artistText = LocalAudioMatcher.getArtistFromFile(vid, item.title) ?: item.uploaderName.orEmpty()
                trackTitle.text = titleText
                trackSubtitle.text = if (artistText.isNotBlank()) "$artistText · ${row.badgeText}" else row.badgeText
                trackDuration.isGone = true
                ImageHelper.loadImage(item.thumbnail, trackArtwork, true)
                root.setOnClickListener { onTrackClick(item, row.queueSource) }
            }
        }
    }

    private fun bindOverview(holder: OverviewHolder, row: OfflineStatsRow.OverviewCard) {
        val ctx = holder.card.context
        val r = row.report
        val h = r.habits
        holder.container.removeAllViews()

        val titleTv = TextView(ctx).apply {
            text = "Listening Habits & Library Coverage"
            textSize = 16f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ThemeHelper.getThemeColor(ctx, com.google.android.material.R.attr.colorOnSurface))
        }
        val summaryTv = TextView(ctx).apply {
            val listenStr = ListeningStatsHelper.formatDurationSummary(r.totalListenMs)
            text = buildString {
                appendLine("Explored: ${r.playedTracks} / ${r.totalTracks} songs (${r.exploredPercent}%) · Unheard: ${r.unheardTracks}")
                appendLine("Total plays: ${r.totalPlays} · Listen time: $listenStr · Favorites: ${r.favoriteCount}")
                if (h.playsLast30Days > 0 || h.streakDays > 0) {
                    appendLine("Last 7d: ${h.playsLast7Days} plays · Last 30d: ${h.playsLast30Days} · Streak: ${h.streakDays}d")
                }
                if (h.peakTimeOfDay != null) {
                    append("Peak window: ${h.peakTimeOfDay} (M:${h.morningPlays} A:${h.afternoonPlays} E:${h.eveningPlays} N:${h.nightPlays})")
                } else {
                    append("Peak window: collecting play times as you listen")
                }
            }
            textSize = 13.5f
            setLineSpacing(4f, 1.15f)
            setPadding(0, 8f.dpToPx(), 0, if (r.unheardPool.isNotEmpty()) 10f.dpToPx() else 0)
            setTextColor(ThemeHelper.getThemeColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
        holder.container.addView(titleTv)
        holder.container.addView(summaryTv)

        if (r.unheardPool.isNotEmpty()) {
            val btn = MaterialButton(ctx).apply {
                text = "Shuffle ${r.unheardTracks} Unheard Songs"
                addSpringTouchFeedback()
                setOnClickListener { row.onPlayUnheard() }
            }
            holder.container.addView(btn)
        }
    }

    companion object {
        const val VIEW_OVERVIEW = 0
        const val VIEW_HEADER = 1
        const val VIEW_GROUP = 2
        const val VIEW_TRACK = 3
    }
}
