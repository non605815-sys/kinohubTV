package com.example.kinohub

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem as Media3Item
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    private lateinit var store: AppStore
    private lateinit var repository: CatalogRepository
    private lateinit var playerView: PlayerView
    private lateinit var progressBar: ProgressBar
    private lateinit var tvTitle: TextView
    private lateinit var errorPanel: View
    private lateinit var tvErrorText: TextView
    private lateinit var btnRetry: Button

    private var player: ExoPlayer? = null
    private var itemId: String = ""
    private var streamTitle: String = ""
    private var currentUrl: String = ""
    private var archiveId: String = ""
    private var episodeNumber: Int = 0
    private var startPosMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_player)

        store = AppStore(this)
        repository = CatalogRepository(store)
        playerView = findViewById(R.id.playerView)
        progressBar = findViewById(R.id.playerLoading)
        tvTitle = findViewById(R.id.tvPlayerTitle)
        errorPanel = findViewById(R.id.errorPanel)
        tvErrorText = findViewById(R.id.tvErrorText)
        btnRetry = findViewById(R.id.btnRetry)

        itemId = intent.getStringExtra(EXTRA_ID).orEmpty()
        streamTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        currentUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        archiveId = intent.getStringExtra(EXTRA_ARCHIVE_ID).orEmpty()
        episodeNumber = intent.getIntExtra(EXTRA_EPISODE, 0)
        startPosMs = intent.getLongExtra(EXTRA_START_POS, 0L)

        tvTitle.text = streamTitle

        btnRetry.setOnClickListener {
            errorPanel.visibility = View.GONE
            if (currentUrl.isNotBlank()) startStream(currentUrl) else resolveAndPlay()
        }
        findViewById<Button>(R.id.btnOpenExternal).setOnClickListener {
            if (currentUrl.isBlank()) {
                Toast.makeText(this, "Ссылка ещё не получена", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val ext = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(currentUrl), "video/*")
                putExtra("title", streamTitle)
            }
            try { startActivity(Intent.createChooser(ext, "Открыть в плеере")) }
            catch (_: Exception) {
                Toast.makeText(this, "Внешний плеер не установлен", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<Button>(R.id.btnBack).setOnClickListener { finish() }

        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility -> tvTitle.visibility = visibility }
        )

        if (currentUrl.isNotBlank()) {
            startStream(currentUrl)
        } else if (archiveId.isNotBlank()) {
            resolveAndPlay()
        } else {
            showError("Не найдена ссылка на видеопоток.")
        }
    }

    private fun resolveAndPlay() {
        progressBar.visibility = View.VISIBLE
        lifecycleScope.launch {
            val eps = withContext(Dispatchers.IO) { repository.resolveArchiveEpisodes(archiveId) }
            val first = eps.firstOrNull()
            if (first != null) {
                currentUrl = first.streamUrl
                episodeNumber = first.number
                startStream(currentUrl)
            } else {
                progressBar.visibility = View.GONE
                showError("Не удалось получить MP4-поток с Archive.org. Попробуйте другое видео или проверьте интернет.")
            }
        }
    }

    private fun startStream(url: String) {
        errorPanel.visibility = View.GONE
        progressBar.visibility = View.VISIBLE

        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
            .setUserAgent("Mozilla/5.0 (Linux; Android 12; AndroidTV) KinoHubTV/2.0")

        val exo = player ?: ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .setSeekBackIncrementMs(15_000L)
            .setSeekForwardIncrementMs(15_000L)
            .build()
            .also { created ->
                created.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        progressBar.visibility =
                            if (playbackState == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        progressBar.visibility = View.GONE
                        showError("Не удалось воспроизвести поток (${error.errorCodeName}). Попробуйте «Открыть во внешнем плеере» или выберите другой фильм/канал.")
                    }
                })
                player = created
                playerView.player = created
            }

        exo.setMediaItem(Media3Item.fromUri(url))
        if (startPosMs > 0L) exo.seekTo(startPosMs)
        exo.prepare()
        exo.playWhenReady = true
    }

    private fun showError(msg: String) {
        tvErrorText.text = msg
        errorPanel.visibility = View.VISIBLE
        btnRetry.post { btnRetry.requestFocus() }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val exo = player
        if (exo != null && errorPanel.visibility != View.VISIBLE && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (!playerView.isControllerFullyVisible) {
                        if (exo.isPlaying) exo.pause() else exo.play()
                        playerView.showController()
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (!playerView.isControllerFullyVisible) {
                        exo.seekBack(); playerView.showController(); return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (!playerView.isControllerFullyVisible) {
                        exo.seekForward(); playerView.showController(); return true
                    }
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (exo.isPlaying) exo.pause() else exo.play()
                    playerView.showController()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onPause() {
        saveProgress()
        player?.pause()
        super.onPause()
    }

    override fun onDestroy() {
        saveProgress()
        player?.release()
        player = null
        super.onDestroy()
    }

    private fun saveProgress() {
        val exo = player ?: return
        val pos = exo.currentPosition
        val dur = exo.duration.takeIf { it > 0L } ?: 0L
        store.saveWatchProgress(itemId, episodeNumber, pos, dur)
    }

    companion object {
        const val EXTRA_ID = "extra_id"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_URL = "extra_url"
        const val EXTRA_ARCHIVE_ID = "extra_archive_id"
        const val EXTRA_EPISODE = "extra_episode"
        const val EXTRA_START_POS = "extra_start_pos"
    }
}
