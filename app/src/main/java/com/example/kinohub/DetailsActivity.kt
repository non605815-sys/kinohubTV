package com.example.kinohub

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class DetailsActivity : AppCompatActivity() {

    private lateinit var store: AppStore
    private lateinit var repository: CatalogRepository
    private lateinit var item: MediaItem
    private lateinit var btnPlay: Button
    private lateinit var btnFavorite: Button
    private lateinit var tvEpisodesTitle: TextView
    private lateinit var rvEpisodes: RecyclerView

    private var resolvedEpisodes: List<Episode> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_details)

        store = AppStore(this)
        repository = CatalogRepository(store)
        val loaded = readItem()
        if (loaded == null) {
            finish()
            return
        }
        item = loaded
        resolvedEpisodes = item.episodes

        val rootBackdrop: View = findViewById(R.id.detailsRoot)
        val posterBox: View = findViewById(R.id.detailsPosterBox)
        val ivPoster: ImageView = findViewById(R.id.ivDetailsPoster)
        val tvFallback: TextView = findViewById(R.id.tvDetailsFallback)
        val tvBadge: TextView = findViewById(R.id.tvDetailsBadge)
        val tvTitle: TextView = findViewById(R.id.tvDetailsTitle)
        val tvMeta: TextView = findViewById(R.id.tvDetailsMeta)
        val tvDesc: TextView = findViewById(R.id.tvDetailsDesc)
        btnPlay = findViewById(R.id.btnPlay)
        btnFavorite = findViewById(R.id.btnFavorite)
        val btnExternal: Button = findViewById(R.id.btnExternal)
        tvEpisodesTitle = findViewById(R.id.tvEpisodesTitle)
        rvEpisodes = findViewById(R.id.rvEpisodes)
        rvEpisodes.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)

        val accent = runCatching { Color.parseColor(item.accentHex) }.getOrDefault(Color.parseColor("#1D4ED8"))
        rootBackdrop.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(accent, Color.parseColor("#0F172A"), Color.parseColor("#090D16"))
        )

        posterBox.outlineProvider = ViewOutlineProvider.BACKGROUND
        posterBox.clipToOutline = true
        tvFallback.text = item.title
        ImageLoader.load(lifecycleScope, item.posterUrl, ivPoster, maxDimPx = 600) { ok ->
            tvFallback.visibility = if (ok) View.GONE else View.VISIBLE
        }

        tvBadge.text = when (item.type) {
            MediaType.MOVIE -> "ФИЛЬМ • ${item.quality}"
            MediaType.SERIES -> "СЕРИАЛ • ${item.quality}"
            MediaType.ANIME -> "АНИМЕ / МУЛЬТ • ${item.quality}"
            MediaType.CHANNEL -> "ПРЯМОЙ ЭФИР • ${item.quality}"
        }
        tvTitle.text = item.title

        val meta = mutableListOf<String>()
        if (item.rating > 0.0) meta.add("★ ${String.format(Locale.US, "%.1f", item.rating)}")
        if (item.type != MediaType.CHANNEL && item.year > 0) meta.add(item.year.toString())
        if (item.country.isNotBlank()) meta.add(item.country)
        if (item.duration.isNotBlank()) meta.add(item.duration)
        if (item.genre.isNotBlank()) meta.add(item.genre)
        tvMeta.text = meta.joinToString("  •  ")
        tvDesc.text = item.description

        updateButtons()
        bindEpisodes()

        if (resolvedEpisodes.isEmpty() && item.archiveId.isNotBlank()) {
            tvEpisodesTitle.visibility = View.VISIBLE
            tvEpisodesTitle.text = getString(R.string.loading_streams)
            lifecycleScope.launch {
                val found = withContext(Dispatchers.IO) { repository.resolveArchiveEpisodes(item.archiveId) }
                resolvedEpisodes = found
                updateButtons()
                bindEpisodes()
            }
        }

        btnPlay.setOnClickListener {
            val ep = currentTargetEpisode()
            val url = ep?.streamUrl ?: item.primaryStreamUrl()
            val entry = store.getWatchEntry(item.id)
            val resumePos = if (entry != null && (ep == null || entry.episodeNumber == ep.number)) entry.positionMs else 0L
            startPlayback(url, ep, resumePos, forceExternal = store.getUseExternalPlayer() && url.isNotBlank())
        }

        btnExternal.setOnClickListener {
            val ep = currentTargetEpisode()
            val url = ep?.streamUrl ?: item.primaryStreamUrl()
            if (url.isBlank()) {
                Toast.makeText(this, "Дождитесь загрузки ссылки на поток…", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startPlayback(url, ep, 0L, forceExternal = true)
        }

        btnFavorite.setOnClickListener {
            val added = store.toggleFavorite(item.id)
            updateButtons()
            Toast.makeText(this, if (added) "Добавлено в избранное" else "Убрано из избранного", Toast.LENGTH_SHORT).show()
        }

        btnPlay.post { btnPlay.requestFocus() }
    }

    override fun onResume() {
        super.onResume()
        if (::item.isInitialized) updateButtons()
    }

    private fun bindEpisodes() {
        if (resolvedEpisodes.size > 1) {
            tvEpisodesTitle.visibility = View.VISIBLE
            tvEpisodesTitle.text = getString(R.string.episodes_count, resolvedEpisodes.size)
            rvEpisodes.visibility = View.VISIBLE
            rvEpisodes.adapter = EpisodeAdapter(resolvedEpisodes) { ep ->
                val entry = store.getWatchEntry(item.id)
                val pos = if (entry != null && entry.episodeNumber == ep.number) entry.positionMs else 0L
                startPlayback(ep.streamUrl, ep, pos, forceExternal = store.getUseExternalPlayer())
            }
        } else {
            tvEpisodesTitle.visibility = View.GONE
            rvEpisodes.visibility = View.GONE
        }
    }

    private fun currentTargetEpisode(): Episode? {
        if (resolvedEpisodes.isEmpty()) return null
        val savedEp = store.getWatchEntry(item.id)?.episodeNumber ?: 0
        return resolvedEpisodes.firstOrNull { it.number == savedEp } ?: resolvedEpisodes.first()
    }

    private fun updateButtons() {
        val entry = store.getWatchEntry(item.id)
        btnPlay.text = if (entry != null && entry.positionMs > 5000L && item.type != MediaType.CHANNEL) {
            val mins = (entry.positionMs / 1000L) / 60L
            val secs = (entry.positionMs / 1000L) % 60L
            "Продолжить (${String.format(Locale.US, "%02d:%02d", mins, secs)})"
        } else if (resolvedEpisodes.size > 1) {
            "Смотреть серию ${currentTargetEpisode()?.number ?: 1}"
        } else {
            "Смотреть"
        }
        btnFavorite.text = if (store.isFavorite(item.id)) "★ В избранном" else "☆ В избранное"
    }

    private fun startPlayback(url: String, ep: Episode?, startPosMs: Long, forceExternal: Boolean) {
        if (url.isBlank() && item.archiveId.isBlank()) {
            Toast.makeText(this, "Видеофайл не найден для этого элемента", Toast.LENGTH_SHORT).show()
            return
        }
        val title = if (ep != null && resolvedEpisodes.size > 1) "${item.title} — ${ep.number}. ${ep.title}" else item.title
        PlayerLauncher.play(
            context = this,
            store = store,
            itemId = item.id,
            title = title,
            streamUrl = url,
            archiveId = if (url.isBlank()) item.archiveId else "",
            episodeNumber = ep?.number ?: 0,
            startPositionMs = startPosMs,
            forceExternal = forceExternal
        )
    }

    @Suppress("DEPRECATION")
    private fun readItem(): MediaItem? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getSerializableExtra(EXTRA_ITEM, MediaItem::class.java)
        } else {
            intent.getSerializableExtra(EXTRA_ITEM) as? MediaItem
        }
    }

    private class EpisodeAdapter(
        private val episodes: List<Episode>,
        private val onSelect: (Episode) -> Unit
    ) : RecyclerView.Adapter<EpisodeAdapter.VH>() {

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val num: TextView = v.findViewById(R.id.tvEpNumber)
            val title: TextView = v.findViewById(R.id.tvEpTitle)
        }

        override fun getItemCount(): Int = episodes.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_episode, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val ep = episodes[position]
            holder.num.text = "Серия ${ep.number}"
            holder.title.text = ep.title
            holder.itemView.setOnClickListener { onSelect(ep) }
            holder.itemView.setOnFocusChangeListener { v, hasFocus ->
                val s = if (hasFocus) 1.06f else 1.0f
                v.animate().scaleX(s).scaleY(s).setDuration(120).start()
            }
        }
    }

    companion object {
        const val EXTRA_ITEM = "extra_media_item"
    }
}
