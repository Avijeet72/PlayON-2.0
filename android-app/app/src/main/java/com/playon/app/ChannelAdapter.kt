package com.playon.app

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/** Small, recycled native channel cards. Never creates thousands of Views at once. */
class ChannelAdapter(
    private val onChannelClick: (TvChannel) -> Unit,
    private val onFavouriteClick: (TvChannel) -> Unit
) : RecyclerView.Adapter<ChannelAdapter.ChannelHolder>() {
    private var items: List<TvChannel> = emptyList()
    private var activeName: String? = null
    private var favouriteNames: Set<String> = emptySet()

    fun submit(channels: List<TvChannel>, active: String?, favourites: Set<String>) {
        items = channels
        activeName = active
        favouriteNames = favourites
        notifyDataSetChanged()
    }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChannelHolder {
        val context = parent.context
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(5), dp(5), dp(5), dp(7))
            isFocusable = true
            isClickable = true
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(146)
            ).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
        }
        val heart = TextView(context).apply {
            gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
            textSize = 22f
            setTextColor(Color.rgb(52, 222, 207))
            layoutParams = LinearLayout.LayoutParams(-1, dp(25))
        }
        val logo = ImageView(context).apply {
            setImageResource(R.drawable.playon_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = rounded(Color.rgb(4, 20, 29), 12, Color.rgb(35, 119, 127))
            layoutParams = LinearLayout.LayoutParams(dp(68), dp(68))
        }
        val name = TextView(context).apply {
            gravity = Gravity.CENTER
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(239, 247, 250))
            maxLines = 2
            layoutParams = LinearLayout.LayoutParams(-1, dp(34))
        }
        val playing = TextView(context).apply {
            text = "● NOW PLAYING"
            textSize = 8f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(52, 222, 207))
        }
        card.addView(heart)
        card.addView(logo)
        card.addView(name)
        card.addView(playing)
        return ChannelHolder(card, heart, name, playing)
    }

    override fun onBindViewHolder(holder: ChannelHolder, position: Int) {
        val channel = items[position]
        val active = channel.name == activeName
        val favourite = channel.name in favouriteNames
        holder.itemView.background = rounded(
            if (active) Color.rgb(8, 57, 61) else Color.rgb(13, 18, 30),
            17,
            if (active) Color.rgb(52, 222, 207) else Color.rgb(43, 51, 68)
        )
        holder.heart.text = if (favourite) "♥" else "♡"
        holder.name.text = channel.name
        holder.name.setTextColor(if (active) Color.rgb(151, 239, 219) else Color.rgb(239, 247, 250))
        holder.playing.visibility = if (active) View.VISIBLE else View.GONE
        holder.itemView.setOnClickListener { onChannelClick(channel) }
        holder.heart.setOnClickListener { onFavouriteClick(channel) }
    }

    class ChannelHolder(
        item: View,
        val heart: TextView,
        val name: TextView,
        val playing: TextView
    ) : RecyclerView.ViewHolder(item)

    private fun dp(value: Int): Int =
        (value * android.content.res.Resources.getSystem().displayMetrics.density).toInt()

    private fun rounded(fill: Int, radius: Int, stroke: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = radius * android.content.res.Resources.getSystem().displayMetrics.density
        setStroke(dp(1), stroke)
    }
}
