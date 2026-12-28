package com.playon.app

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.net.URL
import java.util.concurrent.Executors

/** Small, recycled native channel cards. Never creates thousands of Views at once. */
class ChannelAdapter(
    private val onChannelClick: (TvChannel) -> Unit,
    private val onFavouriteClick: (TvChannel) -> Unit
) : RecyclerView.Adapter<ChannelAdapter.ChannelHolder>() {
    private var items: List<TvChannel> = emptyList()
    private var activeName: String? = null
    private var favouriteNames: Set<String> = emptySet()
    private val imageExecutor = Executors.newFixedThreadPool(2)
    private val imageCache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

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
        return ChannelHolder(card, heart, logo, name, playing)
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
        bindLogo(holder.logo, channel.logoUrl)
        holder.name.setTextColor(if (active) Color.rgb(151, 239, 219) else Color.rgb(239, 247, 250))
        holder.playing.visibility = if (active) View.VISIBLE else View.GONE
        holder.itemView.setOnClickListener { onChannelClick(channel) }
        holder.heart.setOnClickListener { onFavouriteClick(channel) }
    }

    class ChannelHolder(
        item: View,
        val heart: TextView,
        val logo: ImageView,
        val name: TextView,
        val playing: TextView
    ) : RecyclerView.ViewHolder(item)

    private fun bindLogo(view: ImageView, logoUrl: String?) {
        val url = logoUrl?.trim().orEmpty()
        view.tag = url
        view.setImageResource(R.drawable.playon_logo)
        if (url.isBlank() || !(url.startsWith("https://", true) || url.startsWith("http://", true))) return
        imageCache.get(url)?.let {
            view.setImageBitmap(it)
            return
        }
        imageExecutor.execute {
            val bitmap = try {
                URL(url).openConnection().apply {
                    connectTimeout = 5_000
                    readTimeout = 7_000
                }.getInputStream().use { BitmapFactory.decodeStream(it) }
            } catch (_: Exception) { null }
            if (bitmap != null) {
                imageCache.put(url, bitmap)
                view.post { if (view.tag == url) view.setImageBitmap(bitmap) }
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * android.content.res.Resources.getSystem().displayMetrics.density).toInt()

    private fun rounded(fill: Int, radius: Int, stroke: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = radius * android.content.res.Resources.getSystem().displayMetrics.density
        setStroke(dp(1), stroke)
    }
}
