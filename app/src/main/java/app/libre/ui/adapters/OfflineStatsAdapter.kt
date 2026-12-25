package app.libre.ui.adapters

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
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
        val onPlayUnheard: () -> Unit,
        val onPlayFavorites: () -> Unit
    ) : OfflineStatsRow("overview:${report.totalPlays}:${report.playedTracks}:${report.totalTracks}:${report.favoriteCount}")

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
        val thumbnailUrl: String? = null,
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

    class OverviewHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root)
    class HeaderHolder(val binding: ItemOfflineSectionHeaderBinding) : RecyclerView.ViewHolder(binding.root)
    class GroupStatHolder(
        val row: LinearLayout,
        val rankView: TextView,
        val thumbView: ImageView,
        val titleView: TextView,
        val subView: TextView
    ) : RecyclerView.ViewHolder(row)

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
                val root = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    val p = 12f.dpToPx()
                    setPadding(p, p / 2, p, p / 2)
                }
                OverviewHolder(root)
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
                    val v = 8f.dpToPx()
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
                    layoutParams = LinearLayout.LayoutParams(26f.dpToPx(), ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                val thumb = ImageView(ctx).apply {
                    val sz = 44f.dpToPx()
                    layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                        marginEnd = 12f.dpToPx()
                    }
                    scaleType = ImageView.ScaleType.CENTER_CROP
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
                row.addView(thumb)
                row.addView(textCol)
                GroupStatHolder(row, rank, thumb, title, sub)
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
                if (!row.thumbnailUrl.isNullOrBlank()) {
                    thumbView.isVisible = true
                    ImageHelper.loadImage(row.thumbnailUrl, thumbView, false)
                } else {
                    thumbView.isGone = true
                }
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
        val ctx = holder.root.context
        val r = row.report
        val h = r.habits
        holder.root.removeAllViews()

        val cardBg = ThemeHelper.getThemeColor(ctx, com.google.android.material.R.attr.colorSurfaceContainerHigh)
        val onSurface = ThemeHelper.getThemeColor(ctx, com.google.android.material.R.attr.colorOnSurface)
        val onVariant = ThemeHelper.getThemeColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val primary = ThemeHelper.getThemeColor(ctx, androidx.appcompat.R.attr.colorPrimary)

        fun kpiCard(value: String, label: String): MaterialCardView {
            return MaterialCardView(ctx).apply {
                radius = 14f.dpToPx().toFloat()
                cardElevation = 0f
                setCardBackgroundColor(cardBg)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    val m = 4f.dpToPx()
                    setMargins(m, m, m, m)
                }
                val col = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    val p = 14f.dpToPx()
                    setPadding(p, p, p, p)
                }
                col.addView(TextView(ctx).apply {
                    text = value
                    textSize = 20f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(onSurface)
                })
                col.addView(TextView(ctx).apply {
                    text = label
                    textSize = 12f
                    setTextColor(onVariant)
                })
                addView(col)
            }
        }

        holder.root.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(kpiCard("${r.totalPlays}", "Total Plays (7d: ${h.playsLast7Days})"))
            addView(kpiCard(ListeningStatsHelper.formatDurationSummary(r.totalListenMs), "Total Listen Time"))
        })

        holder.root.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(kpiCard("${r.exploredPercent}%", "${r.playedTracks} / ${r.totalTracks} Songs Explored"))
            addView(kpiCard("${h.streakDays}d · ${r.favoriteCount} ★", "Daily Streak · Favorites"))
        })

        val coverageCard = MaterialCardView(ctx).apply {
            radius = 14f.dpToPx().toFloat()
            cardElevation = 0f
            setCardBackgroundColor(cardBg)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                val m = 4f.dpToPx()
                setMargins(m, m, m, m)
            }
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                val p = 14f.dpToPx()
                setPadding(p, p, p, p)
            }
            col.addView(TextView(ctx).apply {
                text = "Library Exploration (${r.unheardTracks} unheard remaining)"
                textSize = 13.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(onSurface)
            })
            col.addView(ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = r.exploredPercent
                progressTintList = ColorStateList.valueOf(primary)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = 8f.dpToPx()
                    bottomMargin = 10f.dpToPx()
                }
            })
            if (r.unheardPool.isNotEmpty() || r.favoritePool.isNotEmpty()) {
                val btnRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                if (r.unheardPool.isNotEmpty()) {
                    btnRow.addView(MaterialButton(ctx).apply {
                        text = "Shuffle Unheard"
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginEnd = 4f.dpToPx()
                        }
                        addSpringTouchFeedback()
                        setOnClickListener { row.onPlayUnheard() }
                    })
                }
                if (r.favoritePool.isNotEmpty()) {
                    btnRow.addView(MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                        text = "Play Favorites"
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = 4f.dpToPx()
                        }
                        addSpringTouchFeedback()
                        setOnClickListener { row.onPlayFavorites() }
                    })
                }
                col.addView(btnRow)
            }
            addView(col)
        }
        holder.root.addView(coverageCard)

        val maxSlot = maxOf(h.morningPlays, h.afternoonPlays, h.eveningPlays, h.nightPlays, 1)
        val habitCard = MaterialCardView(ctx).apply {
            radius = 14f.dpToPx().toFloat()
            cardElevation = 0f
            setCardBackgroundColor(cardBg)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                val m = 4f.dpToPx()
                setMargins(m, m, m, m)
            }
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                val p = 14f.dpToPx()
                setPadding(p, p, p, p)
            }
            col.addView(TextView(ctx).apply {
                text = if (h.peakTimeOfDay != null) {
                    "Listening Habits · Peak: ${h.peakTimeOfDay}"
                } else {
                    "Listening Habits (30d: ${h.playsLast30Days} plays)"
                }
                textSize = 13.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(onSurface)
                setPadding(0, 0, 0, 6f.dpToPx())
            })
            val slots = listOf(
                "Morning (5–12)" to h.morningPlays,
                "Afternoon (12–17)" to h.afternoonPlays,
                "Evening (17–21)" to h.eveningPlays,
                "Night (21–5)" to h.nightPlays
            )
            for ((label, count) in slots) {
                col.addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, 3f.dpToPx(), 0, 3f.dpToPx())
                    addView(TextView(ctx).apply {
                        text = label
                        textSize = 12f
                        setTextColor(onVariant)
                        layoutParams = LinearLayout.LayoutParams(120f.dpToPx(), ViewGroup.LayoutParams.WRAP_CONTENT)
                    })
                    addView(ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = maxSlot
                        progress = count
                        progressTintList = ColorStateList.valueOf(primary)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginEnd = 8f.dpToPx()
                        }
                    })
                    addView(TextView(ctx).apply {
                        text = "$count"
                        textSize = 12f
                        setTextColor(onSurface)
                    })
                })
            }
            addView(col)
        }
        holder.root.addView(habitCard)
    }

    companion object {
        const val VIEW_OVERVIEW = 0
        const val VIEW_HEADER = 1
        const val VIEW_GROUP = 2
        const val VIEW_TRACK = 3
    }
}
