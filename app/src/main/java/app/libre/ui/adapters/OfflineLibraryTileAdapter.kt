package app.libre.ui.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.recyclerview.widget.RecyclerView
import app.libre.databinding.ItemOfflineLibraryTileBinding
import app.libre.extensions.addSpringTouchFeedback
import app.libre.helpers.OfflinePivot

data class OfflineLibraryTile(
    val pivot: OfflinePivot,
    @StringRes val labelRes: Int,
    @DrawableRes val iconRes: Int
)

class OfflineLibraryTileAdapter(
    private val tiles: List<OfflineLibraryTile>,
    private val onClick: (OfflineLibraryTile) -> Unit
) : RecyclerView.Adapter<OfflineLibraryTileAdapter.ViewHolder>() {

    class ViewHolder(val binding: ItemOfflineLibraryTileBinding) :
        RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemOfflineLibraryTileBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun getItemCount(): Int = tiles.size

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val tile = tiles[position]
        holder.binding.tileIcon.setImageResource(tile.iconRes)
        holder.binding.tileLabel.setText(tile.labelRes)
        holder.binding.root.addSpringTouchFeedback(0.96f)
        holder.binding.root.setOnClickListener { onClick(tile) }
    }
}
