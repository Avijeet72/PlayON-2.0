package com.playon.app

import android.animation.ValueAnimator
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

/** Polished channel cards with the existing click, favourite and logo-loading behaviour. */
class ChannelAdapter(
    private val onChannelClick: (TvChannel) -> Unit,
    private val onFavouriteClick: (TvChannel) -> Unit
) : RecyclerView.Adapter<ChannelAdapter.ChannelHolder>() {
    private var items: List<TvChannel> = emptyList()
    private var activeName: String? = null
    private var favouriteNames: Set<String> = emptySet()
    private var tvMode = false
    private val imageExecutor = Executors.newFixedThreadPool(2)
    private val imageCache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun setTvMode(enabled: Boolean) {
        tvMode = enabled
        notifyDataSetChanged()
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
            setPadding(dp(7), dp(6), dp(7), dp(7))
            isFocusable = true
            isFocusableInTouchMode = false
            isClickable = true
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(if (tvMode) 190 else 150)
            ).apply { setMargins(dp(if (tvMode) 9 else 5), dp(if (tvMode) 9 else 5), dp(if (tvMode) 9 else 5), dp(if (tvMode) 9 else 5)) }
        }
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, dp(25))
        }
        val liveBadge = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(7), 0, dp(9), 0)
            background = rounded(Color.rgb(18, 42, 48), 9, Color.rgb(31, 91, 94))
            layoutParams = LinearLayout.LayoutParams(0, dp(22), 1f)
        }
        val liveDot = TextView(context).apply {
            text = "●"
            textSize = 9f
            setTextColor(Color.rgb(87, 232, 192))
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(14), -1)
        }
        val liveStatus = TextView(context).apply {
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(Color.rgb(151, 164, 181))
            layoutParams = LinearLayout.LayoutParams(-1, -1)
        }
        liveBadge.addView(liveDot)
        liveBadge.addView(liveStatus)
        val heart = TextView(context).apply {
            gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
            textSize = 20f
            setTextColor(Color.rgb(245, 105, 137))
            layoutParams = LinearLayout.LayoutParams(dp(34), -1)
        }
        topRow.addView(liveBadge)
        topRow.addView(heart)
        val logo = ImageView(context).apply {
            setImageResource(R.drawable.playon_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = rounded(Color.rgb(5, 20, 29), 13, Color.rgb(40, 76, 91))
            layoutParams = LinearLayout.LayoutParams(dp(58), dp(58)).apply {
                topMargin = dp(5)
                bottomMargin = dp(3)
            }
        }
        val name = TextView(context).apply {
            gravity = Gravity.CENTER
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(239, 247, 250))
            maxLines = 2
            layoutParams = LinearLayout.LayoutParams(-1, dp(36))
        }
        val playing = TextView(context).apply {
            textSize = 8f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(52, 222, 207))
            visibility = View.GONE
        }
        card.addView(topRow)
        card.addView(logo)
        card.addView(name)
        card.addView(playing)
        return ChannelHolder(card, heart, liveStatus, liveDot, logo, name, playing)
    }

    override fun onBindViewHolder(holder: ChannelHolder, position: Int) {
        val channel = items[position]
        val active = channel.name == activeName
        val favourite = channel.name in favouriteNames
        holder.itemView.layoutParams = (holder.itemView.layoutParams ?: RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(if (tvMode) 190 else 150)
        )).apply { height = dp(if (tvMode) 190 else 150) }
        holder.itemView.background = rounded(
            if (active) Color.rgb(8, 48, 53) else Color.rgb(15, 21, 34),
            18,
            if (active) Color.rgb(52, 222, 207) else Color.rgb(48, 61, 82)
        )
        holder.itemView.setOnFocusChangeListener { view, focused ->
            view.animate().scaleX(if (focused && tvMode) 1.045f else 1f)
                .scaleY(if (focused && tvMode) 1.045f else 1f).setDuration(120).start()
            view.background = rounded(
                if (focused || active) Color.rgb(8, 48, 53) else Color.rgb(15, 21, 34),
                18,
                if (focused) Color.rgb(255, 196, 0)
                else if (active) Color.rgb(52, 222, 207)
                else Color.rgb(48, 61, 82)
            )
        }
        holder.heart.text = if (favourite) "♥" else "♡"
        holder.liveAnimator?.cancel()
        holder.liveDot.animate().cancel()
        holder.liveDot.alpha = 1f
        holder.liveDot.visibility = if (active) View.VISIBLE else View.GONE
        holder.liveStatus.text = if (active) "NOW PLAYING" else "CHANNEL"
        holder.liveStatus.setTextColor(if (active) Color.rgb(87, 232, 192) else Color.rgb(151, 164, 181))
        if (active) {
            holder.liveAnimator = ValueAnimator.ofFloat(1f, 0.22f).apply {
                duration = 850L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                addUpdateListener { animator ->
                    holder.liveDot.alpha = animator.animatedValue as Float
                }
                start()
            }
        }
        holder.name.text = "${position + 1}. ${channel.name}"
        holder.name.textSize = if (tvMode) 15f else 12f
        holder.name.includeFontPadding = false
        bindLogo(holder.logo, channel.logoUrl)
        holder.name.setTextColor(if (active) Color.rgb(151, 239, 219) else Color.rgb(239, 247, 250))
        holder.playing.visibility = View.GONE
        holder.itemView.setOnClickListener { onChannelClick(channel) }
        holder.heart.setOnClickListener { onFavouriteClick(channel) }
    }

    override fun onViewRecycled(holder: ChannelHolder) {
        holder.liveAnimator?.cancel()
        holder.liveDot.animate().cancel()
        holder.liveDot.alpha = 1f
        super.onViewRecycled(holder)
    }

    class ChannelHolder(
        item: View,
        val heart: TextView,
        val liveStatus: TextView,
        val liveDot: TextView,
        val logo: ImageView,
        val name: TextView,
        val playing: TextView
    ) : RecyclerView.ViewHolder(item) {
        var liveAnimator: ValueAnimator? = null
    }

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
