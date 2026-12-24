package de.codinix.videoeditor

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.core.content.PermissionChecker
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import de.codinix.videoeditor.databinding.ActivityMainBinding
import de.codinix.videoeditor.gl.CompositorEffect
import de.codinix.videoeditor.gl.CompositorProcessor
import de.codinix.videoeditor.overlay.ImageOverlay
import de.codinix.videoeditor.overlay.TextOverlay
import de.codinix.videoeditor.overlay.TextRenderer
import de.codinix.videoeditor.overlay.Overlay
import de.codinix.videoeditor.overlay.OverlayStore
import de.codinix.videoeditor.overlay.VideoOverlay
import androidx.media3.common.VideoSize
import android.graphics.BitmapFactory
import java.io.File
import java.util.Locale

/**
 * Schritt 1: Segment-Aufnahme im TikTok-Stil.
 *
 *  - Roter Knopf: startet ein neues Segment bzw. beendet das laufende (Pause).
 *  - Löschtaste: erster Tipp markiert das letzte Segment gelb, zweiter Tipp löscht es.
 *  - Häkchen: fügt alle Segmente zusammen und speichert in der Galerie.
 *  - Kamera-Wechsel und Auflösungswahl: nur zwischen Segmenten.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val main = Handler(Looper.getMainLooper())

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK

    /** Vom Nutzer gewünschte Qualität. Null = höchste, die die aktuelle Kamera kann. */
    private var preferredQuality: Quality? = null
    private var supportedQualities: List<Quality> = emptyList()

    /**
     * Ein aufgenommenes Segment. [durationMs] ist die wirksame Länge (Zuschnitt eingerechnet);
     * [inMs] der Startversatz in der Datei, [srcDurationMs] die Dateilänge. Zuschnitt ist nicht zerstörend.
     */
    private data class Segment(val file: File, var durationMs: Long, var micGain: Float = 1f,
                               var inMs: Long = 0L, var srcDurationMs: Long = durationMs,
                               /** Name der Vorlage, aus der das Segment stammt; [autoPos] ihre automatische Position (0 = von Hand). */
                               val template: String? = null, var autoPos: Int = 0) {
        val trimmed get() = inMs > 0 || durationMs < srcDurationMs - 50
        val outMs get() = inMs + durationMs
        fun clip() = Exporter.Clip(file, inMs, durationMs)
    }
    private val segments = mutableListOf<Segment>()
    private val templates by lazy { TemplateStore(this) }
    /** Platz, für den gerade eine Vorlage aufgenommen wird, sonst -1. */
    private var templateSlot = -1
    /** Automatische Vorlagen wurden in dieses Projekt schon eingefügt (gelöschte kommen nicht wieder). */
    private var templatesApplied = false
    private val maxTotalMs: Long get() = if (templateSlot >= 0) TemplateStore.MAX_MS else MAX_TOTAL_MS
    private var liveDurationMs = 0L
    private var deleteArmed = false

    private var exporter: Exporter? = null
    private val drafts by lazy { DraftStore(this) }

    // Render-Pipeline und Overlays
    private val overlayStore = OverlayStore()
    private lateinit var compositor: CompositorProcessor
    private lateinit var compositorEffect: CompositorEffect

    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) addImageOverlay(uri)
    }
    private val pickVideo = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) addVideoOverlay(uri)
    }

    /** Player für das Video-Overlay; läuft nur während der Aufnahme, immer stumm. */
    private var overlayPlayer: ExoPlayer? = null
    /** Hintergrundmusik aus der Bibliothek (Schleife) und ihr Player (nur zum Mithören). */
    private var musicLoop: MusicLoop? = null
    private var musicPlayer: ExoPlayer? = null
    private val bgExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    /**
     * Tonspuren bereits entfernter Video-Overlays. Ihr Bild steckt in den Segmenten,
     * ihr Ton muss beim Export weiter gemischt werden – von Einfügen bis Entfernen.
     */
    data class AudioTrackEntry(
        val file: File, val startOffsetMs: Long, val endOffsetMs: Long, val volume: Float, val durationMs: Long,
        val timeline: List<OverlayAudioRenderer.Segment> = emptyList()
    )

    private fun VideoOverlay.rendererTimeline() = timeline().map { OverlayAudioRenderer.Segment(it.atMs, it.gain, it.playing, it.seekMs) }
    private val audioHistory = mutableListOf<AudioTrackEntry>()

    private fun currentTotalMs() = segments.sumOf { it.durationMs } + liveDurationMs

    /** Alle Tonspuren für Export und Review: Historie plus aktuelles Overlay. */
    private fun allAudioMixes(): List<Exporter.AudioMix> {
        val past = audioHistory.map {
            Exporter.AudioMix(it.file, it.startOffsetMs, it.durationMs, it.volume,
                timeline = it.timeline.takeIf { t -> t.isNotEmpty() }, endOffsetMs = it.endOffsetMs)
        }
        val current = overlayStore.videoOverlay()?.takeIf { it.soundOn && it.durationMs > 0 }
            ?.let { listOf(Exporter.AudioMix(it.file, it.startOffsetMs, it.durationMs, it.volume, timeline = it.rendererTimeline())) }
            ?: emptyList()
        val tiles = tileVideos().filter { it.soundOn && it.durationMs > 0 }
            .map { Exporter.AudioMix(it.file, it.startOffsetMs, it.durationMs, it.volume, timeline = it.rendererTimeline()) }
        val music = musicLoop?.takeIf { it.soundOn && it.durationMs > 0 }
            ?.let { listOf(Exporter.AudioMix(it.file, it.startOffsetMs, it.durationMs, it.volume, timeline = it.rendererTimeline())) }
            ?: emptyList()
        return past + current + tiles + music
    }

    /** Nach dem Löschen von Segmenten: Spuren hinter dem neuen Ende verwerfen, Rest kürzen. */
    private fun trimAudioHistory(totalMs: Long) {
        val it = audioHistory.listIterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.startOffsetMs >= totalMs) { it.remove(); if (!isFileReferenced(e.file)) e.file.delete() }
            else if (e.endOffsetMs > totalMs) it.set(e.copy(endOffsetMs = totalMs, timeline = e.timeline.filter { t -> t.fromMs <= totalMs }))
        }
        overlayStore.videoOverlay()?.trimEvents(totalMs)
        tileVideos().forEach { it.trimEvents(totalMs) }
        musicLoop?.let { m ->
            m.trimEvents(totalMs)
            if (totalMs < m.startOffsetMs) { m.startOffsetMs = totalMs; m.events.clear() }
            musicPlayer?.let { p -> if (p.playbackState != Player.STATE_IDLE) p.seekTo(m.sourcePositionAt(totalMs)) }
        }
    }

    private fun isFileReferenced(f: File): Boolean =
        MusicLibrary.isLibraryFile(this, f) || undoState?.history?.any { it.file == f } == true || audioHistory.any { it.file == f } || (overlayStore.videoOverlay()?.file == f) || tileVideos().any { it.file == f }

    // ---- Freistellung ----
    private val greenscreenActive: Boolean get() = overlayStore.videoOverlay()?.isBackground == true

    // ---- Mosaik ----
    private var mosaic = de.codinix.videoeditor.overlay.Mosaic(de.codinix.videoeditor.overlay.Mosaic.LAYOUT_NONE)
    private val mosaicActive: Boolean get() = mosaic.layout != de.codinix.videoeditor.overlay.Mosaic.LAYOUT_NONE
    /** BabaCut Pro (Google Play Billing). */
    private val pro by lazy { Pro(this).also { it.onChanged = { main.post { onProChanged() } } } }
    private val isPro: Boolean get() = Pro.isActive(this)

    private val pickTileImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) setTileImage(uri)
    }
    private val pickTileVideo = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) setTileVideo(uri)
    }
    /** Datei-Browser als Ausweg für Videos, die der Galerie-Picker nicht anzeigt (z. B. Downloads). */
    private enum class VideoTarget { OVERLAY, BACKGROUND, TILE }
    private var pendingVideoTarget = VideoTarget.OVERLAY
    private val pickVideoDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        when (pendingVideoTarget) {
            VideoTarget.OVERLAY -> addVideoOverlay(uri)
            VideoTarget.BACKGROUND -> addVideoOverlay(uri, asBackground = true)
            VideoTarget.TILE -> setTileVideo(uri)
        }
    }
    /** Overlay eingefügt, während schon Segmente existieren: einmal erklären, dass es ab jetzt gilt. */
    private fun hintLiveOverlay() {
        if (segments.isEmpty() || prefs.getBoolean("hint_live_overlay_shown", false)) return
        prefs.edit().putBoolean("hint_live_overlay_shown", true).apply()
        showTip(getString(R.string.tip_live_overlay), 7000, gesture = false)
    }

    /** Beim Antippen eines Medien-Knopfs: die ersten drei Male auf den Datei-Browser hinweisen. */
    private fun hintFileBrowser() {
        val n = prefs.getInt("file_browser_hint_count", 0)
        if (n >= 3) return
        prefs.edit().putInt("file_browser_hint_count", n + 1).apply()
        showTip(getString(R.string.tip_file_browser), 6000, gesture = false)
    }

    private fun openVideoDocument(target: VideoTarget) {
        pendingVideoTarget = target
        Toast.makeText(this, R.string.file_browser_hint, Toast.LENGTH_SHORT).show()
        pickVideoDocument.launch(arrayOf("video/*", "application/octet-stream"))
    }

    /** Player der Kachelvideos, per Video-ID. */
    private val tilePlayers = HashMap<Long, ExoPlayer>()
    private fun tileVideos() = if (mosaicActive) mosaic.videos() else emptyList()
    /** Alle Videos, die während der Aufnahme laufen (Overlay/Hintergrund + Kacheln). */
    private fun anyLiveVideo(): Boolean = overlayStore.videoOverlay() != null || tileVideos().isNotEmpty()

    // ---- Untertitel ----
    private val captions = mutableListOf<de.codinix.videoeditor.whisper.Caption>()
    /** Texte, die in der Review über das ganze Video gelegt werden. */
    private val reviewTexts = mutableListOf<de.codinix.videoeditor.whisper.ReviewText>()
    private val modelManager by lazy { de.codinix.videoeditor.whisper.ModelManager(this) }
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private var transcribing = false
    private val whisperExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var captionSettings = de.codinix.videoeditor.whisper.CaptionSettings()

    /** Zuletzt benutzte Untertitel-Einstellungen als Standard für neue Videos. */
    private fun clampCaptionSettings(c: de.codinix.videoeditor.whisper.CaptionSettings): de.codinix.videoeditor.whisper.CaptionSettings {
        if (!isPro) { if (c.template >= 3) c.template = 0; c.emojis = false }
        return c
    }

    private fun loadDefaultCaptionSettings(): de.codinix.videoeditor.whisper.CaptionSettings {
        val json = prefs.getString("captions_settings", null) ?: return de.codinix.videoeditor.whisper.CaptionSettings()
        return try { clampCaptionSettings(de.codinix.videoeditor.whisper.CaptionSettings.fromJson(org.json.JSONObject(json))) }
        catch (e: Exception) { de.codinix.videoeditor.whisper.CaptionSettings() }
    }
    private fun saveDefaultCaptionSettings() {
        prefs.edit().putString("captions_settings", captionSettings.toJson().toString()).apply()
    }
    private val captionModel: de.codinix.videoeditor.whisper.ModelManager.Model
        get() = de.codinix.videoeditor.whisper.ModelManager.Model.values()
            .getOrElse(captionModelIndex()) { de.codinix.videoeditor.whisper.ModelManager.Model.BASE }
    private val pickBackground = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) addVideoOverlay(uri, asBackground = true)
    }

    /** Overlay-Ton in der Vorschau hörbar? Bewusster Schalter, standardmäßig aus. */
    private var previewSoundOn = false
    /** Mikrofon-Verstärkung für den Export (1.0 = unverändert). */
    private var micGain = 1f

    /** Zweiter Player in der Review: nur der Ton des Overlay-Videos, synchron zur Aufnahme. */
    private var reviewOverlayPlayer: ExoPlayer? = null

    private var inReview = false
    private var player: ExoPlayer? = null
    private val playbackTicker = object : Runnable {
        override fun run() {
            updateReviewPosition()
            main.postDelayed(this, 100)
        }
    }

    /**
     * Arbeitsdateien des offenen Projekts (Segmente, Overlay-Videos, Sitzung). Bewusst nicht im cacheDir:
     * den darf Android jederzeit leeren – auch während einer langen Aufnahme.
     */
    private val workDir by lazy { File(filesDir, "work").apply { mkdirs() } }
    private val segmentDir by lazy { File(workDir, "segments").apply { mkdirs() } }

    private val requiredPermissions = buildList {
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }.toTypedArray()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            if (requiredPermissions.all { results[it] == true }) { binding.statusText.text = getString(R.string.ready); startCamera() }
            else showPermissionHelp()
        }

    /** Nach verweigerter Berechtigung: Status + Weg zurück (erneut fragen oder App-Einstellungen öffnen). */
    private fun showPermissionHelp() {
        binding.statusText.text = getString(R.string.permission_needed)
        val canAskAgain = requiredPermissions.any { shouldShowRequestPermissionRationale(it) }
        Sheet(this).setTitle(R.string.permission_title)
            .setMessage(getString(if (canAskAgain) R.string.permission_explain else R.string.permission_settings_explain))
            .setPositiveButton(if (canAskAgain) R.string.permission_allow else R.string.permission_open_settings) { _, _ ->
                if (canAskAgain) permissionLauncher.launch(requiredPermissions)
                else startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null)))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Aus dem Installer oder Store geöffnet und danach über das App-Symbol: Android legt sonst eine zweite
        // Instanz obenauf, deren Start-Aufräumen dem laufenden Projekt die Segmente wegnimmt.
        if (!isTaskRoot && intent?.action == android.content.Intent.ACTION_MAIN && intent.hasCategory(android.content.Intent.CATEGORY_LAUNCHER)) {
            finish(); return
        }
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Android 15+ zeichnet unter Statusleiste, Kameraausschnitt und Navigationsleiste: Bedienelemente freihalten.
        // Auf älteren Versionen kommen hier Nullen an, dort ändert sich nichts.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val b = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            androidx.core.view.WindowInsetsCompat.CONSUMED
        }
        // Kamera-App: Bildschirm bleibt an, sonst schaltet Android bei längeren Aufnahmen ab
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        CrashLog.install(applicationContext)
        TempFiles.purgeAudio(cacheDir)
        showCrashReportIfAny()
        recoverSessionIfAny()
        prefetchCaptionModel()
        captionSettings = loadDefaultCaptionSettings()
        prefs.getString("default_quality", null)?.let { q -> preferredQuality = QUALITY_ORDER.firstOrNull { label(it) == q } }
        cacheDir.listFiles()?.filter { f -> f.isFile && listOf("overlay_video_", "tile_", "export_").any { f.name.startsWith(it) } }
            ?.forEach { it.delete() }

        compositor = CompositorProcessor(overlayStore)
        compositorEffect = CompositorEffect(compositor)
        binding.safeZone.platform = if (isPro) prefs.getInt("safe_zone", 0) else 0
        compositor.onFrameAspectChanged = { aspect -> main.post {
            binding.gestureView.frameAspect = aspect
            binding.safeZone.frameAspect = aspect
            de.codinix.videoeditor.overlay.CameraOverlay.cameraAspect = 1f / aspect   // H/B
            overlayStore.publish(); binding.gestureView.invalidate()
        } }

        binding.gestureView.store = overlayStore
        binding.gestureView.onSelectionChanged = { sel -> updateOverlayButtons(sel) }
        binding.addVideoButton.setOnClickListener {
            hintFileBrowser()
            pickVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
        }
        binding.soundButton.setOnClickListener {
            val bg = overlayStore.videoOverlay()?.takeIf { it.isBackground }
            val sel = overlayStore.selected() as? VideoOverlay
            when {
                sel != null && !sel.isBackground -> showVolumeDialog(sel)
                bg != null -> showTileVolumeDialog(bg)
            }
        }
        binding.micButton.setOnClickListener { showMicDialog() }
        binding.addTextButton.setOnClickListener { showTextDialog(null) }
        binding.greenscreenButton.setOnClickListener { onGreenscreenPressed() }
        binding.mosaicButton.setOnClickListener { showMosaicDialog() }
        binding.filterButton.setOnClickListener { showFilterDialog() }
        binding.settingsButton.setOnClickListener { showSettings() }
        binding.musicButton.setOnClickListener {
            if (templateSlot >= 0) Toast.makeText(this, R.string.template_no_music, Toast.LENGTH_LONG).show() else showMusicSheet()
        }
        binding.statusText.setOnClickListener { if (templateSlot >= 0 && activeRecording == null) leaveTemplateMode() }
        MusicLibrary.loadCachedIndex(this)
        bgExecutor.execute {
            MusicLibrary.refreshIndex(this)
            // Standardmusik vorab laden, damit die erste Aufnahme nicht wartet
            if (prefs.getBoolean("music_auto", false)) MusicLibrary.track(prefs.getString("music_track", null))?.let { MusicLibrary.download(this, it) }
        }
        installPressFeedback(binding.root)
        pro.connect()
        refreshProMarks()
        if (!prefs.getBoolean("tips_shown", false)) { main.postDelayed({ showFirstRunTips() }, 1200) }
        bgExecutor.execute { try { drafts.pruneAuto(prefs.getInt("auto_backups", 3)) } catch (_: Exception) {} }
        compositor.colorFilter = prefs.getInt("color_filter", 0).let { if (!isPro && it >= 3) 0 else it }
        updateFilterButton()
        binding.tileMediaButton.setOnClickListener {
            if (mosaic.selected >= 0) pickTileImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        binding.tileCameraButton.setOnClickListener {
            mosaic.tiles.getOrNull(mosaic.selected)?.let { t ->
                releaseTileVideo(t)
                t.kind = de.codinix.videoeditor.overlay.Mosaic.KIND_CAMERA; t.bitmap = null; t.zoom = 1f; t.offX = 0f; t.offY = 0f
                publishMosaic(); updateTileButtons()
            }
        }
        binding.tileFillButton.setOnClickListener {
            mosaic.tiles.getOrNull(mosaic.selected)?.let { t -> showTileFillDialog(t) }
        }
        binding.tileVideoButton.setOnClickListener {
            if (mosaic.selected >= 0 && requirePro()) { hintFileBrowser(); pickTileVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }
        }
        binding.tileVideoButton.setOnLongClickListener { if (mosaic.selected >= 0 && requirePro()) openVideoDocument(VideoTarget.TILE); true }
        binding.addVideoButton.setOnLongClickListener { openVideoDocument(VideoTarget.OVERLAY); true }
        binding.greenscreenButton.setOnLongClickListener {
            if (!greenscreenActive && !mosaicActive && activeRecording == null && requirePro()) openVideoDocument(VideoTarget.BACKGROUND); true
        }
        binding.tileSoundButton.setOnClickListener {
            mosaic.tiles.getOrNull(mosaic.selected)?.video?.let { showVolumeDialog(it) }
        }
        binding.gestureView.mosaic = mosaic
        binding.gestureView.onMosaicChanged = { publishMosaic() }
        binding.gestureView.onMosaicTileSelected = { updateTileButtons() }
        binding.gestureView.onVideoTap = { vo, tileIdx, bg -> onVideoTapped(vo, tileIdx, bg) }
        binding.shapeButton.setOnClickListener {
            ((overlayStore.selected() as? de.codinix.videoeditor.overlay.CameraOverlay) ?: overlayStore.cameraOverlay())?.let { c ->
                c.shape = (c.shape + 1) % 3
                overlayStore.publish(); binding.gestureView.invalidate(); updateOverlayButtons(c); persistSession()
                Toast.makeText(this, when (c.shape) {
                    de.codinix.videoeditor.overlay.CameraOverlay.SHAPE_SQUARE -> R.string.shape_square
                    de.codinix.videoeditor.overlay.CameraOverlay.SHAPE_PORTRAIT -> R.string.shape_portrait
                    else -> R.string.shape_circle }, Toast.LENGTH_SHORT).show()
            }
        }
        binding.borderButton.setOnClickListener {
            ((overlayStore.selected() as? de.codinix.videoeditor.overlay.CameraOverlay) ?: overlayStore.cameraOverlay())?.let { c ->
                c.border = !c.border
                overlayStore.publish(); binding.gestureView.invalidate(); updateOverlayButtons(c); persistSession()
            }
        }
        binding.editTextButton.setOnClickListener {
            (overlayStore.selected() as? TextOverlay)?.let { showTextDialog(it) }
        }
        binding.previewSoundButton.setOnClickListener {
            previewSoundOn = !previewSoundOn
            binding.previewSoundButton.alpha = if (previewSoundOn) 1f else 0.5f
            onVideoPresenceChanged()
            setToolActive(binding.previewSoundButton, previewSoundOn)
            overlayStore.videoOverlay()?.let { o -> overlayPlayer?.volume = previewVolume(o) }
            tileVideos().forEach { v -> tilePlayers[v.id]?.volume = previewVolume(v) }
            musicLoop?.let { m -> musicPlayer?.volume = musicPreviewVolume(m) }
            Toast.makeText(this, if (previewSoundOn) R.string.preview_sound_on else R.string.preview_sound_off,
                Toast.LENGTH_LONG).show()
        }
        binding.addImageButton.setOnClickListener {
            pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        binding.removeOverlayButton.setOnClickListener {
            overlayStore.selectedId?.let { removeOverlay(it) }
            updateOverlayButtons(null)
            binding.gestureView.invalidate()
        }

        binding.recordButton.setOnClickListener { toggleRecording() }
        binding.flipButton.setOnClickListener { flipCamera() }
        binding.qualityButton.setOnClickListener { showQualityDialog() }
        binding.deleteButton.setOnClickListener { onDeletePressed() }
        binding.finishButton.setOnClickListener { onFinishPressed() }
        binding.review.backButton.setOnClickListener { exitReview() }
        binding.review.reviewSaveButton.setOnClickListener { if (templateSlot >= 0) saveTemplate() else showExportDialog() }
        binding.review.reviewTemplatesButton.setOnClickListener { if (requirePro()) showInsertTemplate() }
        binding.review.reviewDeleteButton.setOnClickListener { onDeletePressed() }
        binding.review.saveDraftButton.setOnClickListener { saveDraft() }
        binding.review.captionsButton.setOnClickListener {
            if (templateSlot >= 0) Toast.makeText(this, R.string.template_no_captions, Toast.LENGTH_LONG).show() else showCaptionsDialog()
        }
        binding.review.captionsEditButton.setOnClickListener { showCaptionEditor(-1) }
        binding.review.reviewTextButton.setOnClickListener { showReviewTextDialog(null) }
        binding.review.reviewSoundButton.setOnClickListener { showReviewSoundDialog() }
        binding.review.captionView.reviewTexts = reviewTexts
        binding.review.captionView.watermark = watermarkSpec()
        binding.review.captionView.onReviewTextChanged = {
            reviewTexts.lastOrNull()?.let { t ->
                prefs.edit().putFloat("review_text_cx", t.cx).putFloat("review_text_cy", t.cy)
                    .putFloat("text_default_width", t.widthFrac).putFloat("review_text_rot", t.rotationDeg).apply()
            }
            persistSession()
        }
        binding.review.captionView.onReviewTextEdit = { t -> showReviewTextDialog(t) }
        binding.review.scrubBar.onScrubStart = { player?.pause(); reviewOverlayPlayer?.pause() }
        binding.review.scrubBar.onScrub = { ms -> seekReviewTo(ms, play = false) }
        binding.review.scrubBar.onScrubEnd = { ms -> seekReviewTo(ms, play = true) }
        binding.review.scrubBar.onReorder = { from, to -> reorderSegments(from, to) }
        binding.review.scrubBar.onDelete = { idx -> confirmDeleteSegment(idx) }
        binding.review.trimButton.setOnClickListener { showTrimPicker() }
        // Abkürzung für den häufigsten Fall: Ende des letzten Segments kürzen
        binding.review.reviewSaveButton.setOnLongClickListener { if (segments.isNotEmpty()) showTrimSheet(segments.lastIndex, focusEnd = true); true }
        binding.draftsButton.setOnClickListener { showDrafts() }
        binding.review.playerView.setOnClickListener { togglePlayback() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (inReview) { exitReview(); return }
                if (templateSlot >= 0) { if (activeRecording == null) leaveTemplateMode(); return }
                if (segments.isEmpty() && activeRecording == null) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                } else {
                    confirmDiscard()
                }
            }
        })

        if (hasAllPermissions()) startCamera() else permissionLauncher.launch(requiredPermissions)
        refreshUi()
    }

    private fun hasAllPermissions() = requiredPermissions.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    // ---------------------------------------------------------------- Kamera

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            cameraProvider = future.get()
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()

        // Herausfinden, was diese Kamera kann, und den Wunsch des Nutzers darauf abbilden.
        val cameraInfo = provider.availableCameraInfos.firstOrNull { selector.filter(listOf(it)).isNotEmpty() }
        val fromDevice = cameraInfo?.let {
            Recorder.getVideoCapabilities(it).getSupportedQualities(DynamicRange.SDR)
        }?.filter { it in QUALITY_ORDER }?.sortedBy { QUALITY_ORDER.indexOf(it) }
        supportedQualities = if (fromDevice.isNullOrEmpty()) QUALITY_ORDER else fromDevice

        cameraInfo?.let {
            compositor.sensorRotationDegrees = it.getSensorRotationDegrees(android.view.Surface.ROTATION_0)
        }
        compositor.frontFacing = lensFacing == CameraSelector.LENS_FACING_FRONT
        var wanted = preferredQuality?.takeIf { it in supportedQualities } ?: supportedQualities.first()
        if (!isPro && wanted == Quality.UHD) wanted = supportedQualities.firstOrNull { it != Quality.UHD } ?: wanted   // 4K ist Pro
        val qualitySelector = QualitySelector.from(wanted, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD))

        val preview = Preview.Builder().build().also {
            it.surfaceProvider = binding.previewView.surfaceProvider
        }
        val recorder = Recorder.Builder().setQualitySelector(qualitySelector).build()
        // Frontkamera gespiegelt aufnehmen, damit Aufnahme = Vorschau (Overlays sitzen sonst falsch).
        val capture = VideoCapture.Builder(recorder)
            .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
            .build()
        videoCapture = capture

        try {
            provider.unbindAll()
            val group = UseCaseGroup.Builder()
                .addUseCase(preview)
                .addUseCase(capture)
                .addEffect(compositorEffect)
            compositor.backgroundOverlayId = overlayStore.videoOverlay()?.takeIf { it.isBackground }?.id ?: 0L
            binding.previewView.viewPort?.let { group.setViewPort(it) }
            camera = provider.bindToLifecycle(this, selector, group.build())
            binding.qualityButton.text = label(wanted)
        } catch (e: Exception) {
            Log.e(TAG, "bind fehlgeschlagen", e)
            binding.statusText.text = getString(R.string.error, e.message ?: "bind")
        }
    }

    private fun flipCamera() {
        if (activeRecording != null) {
            // Laufendes Segment sauber beenden, dann wechseln.
            activeRecording?.stop()
            activeRecording = null
            main.postDelayed({ doFlip() }, 350)
        } else doFlip()
    }

    private fun doFlip() {
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
            CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
        bindCamera()
    }

    private fun showQualityDialog() {
        if (activeRecording != null) return
        val labels = supportedQualities.map { label(it) }.toTypedArray()
        val current = supportedQualities.indexOf(preferredQuality ?: supportedQualities.first()).coerceAtLeast(0)
        lateinit var dlg: android.app.Dialog
        val locked = if (isPro) emptySet() else supportedQualities.mapIndexedNotNull { i, q -> if (q == Quality.UHD) i else null }.toSet()
        val list = Sections.radioList(this, labels.toList(), current, locked, { dlg.dismiss(); showProSheet() }) { which ->
            preferredQuality = supportedQualities[which]
            bindCamera()
            dlg.dismiss()
        }
        dlg = Sheet(this).setTitle(R.string.quality_title).setView(list).show()
    }

    /** Auswahlliste im Karten-Stil: Zeile mit Text, rechts roter Auswahlpunkt. */
    private fun radioList(labels: List<String>, selected: Int, onPick: (Int) -> Unit): android.view.View {
        val dp = resources.displayMetrics.density
        val col = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        labels.forEachIndexed { i, label ->
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, (14 * dp).toInt(), 0, (14 * dp).toInt())
                addView(android.widget.TextView(this@MainActivity).apply { text = label; textSize = 16f; setTextColor(0xFFFFFFFF.toInt()) },
                    android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(com.google.android.material.radiobutton.MaterialRadioButton(this@MainActivity).apply {
                    isChecked = i == selected; isClickable = false
                    buttonTintList = android.content.res.ColorStateList.valueOf(if (i == selected) Sheet.ACCENT else 0xFF8A8B96.toInt())
                })
                setOnClickListener { onPick(i) }
            }
            col.addView(row)
            if (i < labels.lastIndex) col.addView(android.view.View(this).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 1); setBackgroundColor(0x22FFFFFF)
            })
        }
        return col
    }

    // ---------------------------------------------------------------- Aufnahme

    private fun toggleRecording() {
        if (!hasAllPermissions()) { showPermissionHelp(); return }
        val capture = videoCapture ?: return
        disarmDelete()
        if (activeRecording == null) {
            if (currentTotalMs() >= maxTotalMs) {
                Toast.makeText(this, R.string.limit_reached, Toast.LENGTH_LONG).show(); return
            }
            checkFreeSpace()
            if (segments.isEmpty()) { templatesApplied = false; if (templateSlot < 0) ensureDefaultMusic() }
        }

        activeRecording?.let {
            it.stop()          // Finalize-Event legt das Segment an
            activeRecording = null
            return
        }

        val file = File(segmentDir, "seg_${System.currentTimeMillis()}.mp4")
        val pending = capture.output.prepareRecording(this,
            FileOutputOptions.Builder(file).setFileSizeLimit(3_500L * 1024 * 1024).build())
        val micGranted = PermissionChecker.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PermissionChecker.PERMISSION_GRANTED
        if (micGranted) pending.withAudioEnabled()

        activeRecording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    liveDurationMs = 0
                    overlayStore.videoOverlay()?.let { o -> if (o.playing) overlayPlayer?.let { resumeAt(it, o.sourcePositionAt(currentTotalMs())) } }
                    musicLoop?.let { m -> if (m.playing) musicPlayer?.let { resumeAt(it, m.sourcePositionAt(currentTotalMs())) } }
                    setTileVideosPlaying(true)
                    refreshUi()
                }
                is VideoRecordEvent.Status -> {
                    liveDurationMs = event.recordingStats.recordedDurationNanos / 1_000_000
                    if (currentTotalMs() >= maxTotalMs) {
                        // Limit erreicht: Aufnahme stoppt von selbst
                        activeRecording?.stop(); activeRecording = null
                        Toast.makeText(this, R.string.limit_reached, Toast.LENGTH_LONG).show()
                    }
                    refreshUi()
                }
                is VideoRecordEvent.Finalize -> onSegmentFinalized(event, file)
            }
        }
    }

    /** Warnt, wenn der freie Speicher für die restliche mögliche Aufnahme knapp wird. */
    private fun checkFreeSpace() {
        try {
            val stat = android.os.StatFs(cacheDir.absolutePath)
            val freeMb = stat.availableBytes / (1024 * 1024)
            val perMinMb = if (preferredQuality == Quality.UHD || (preferredQuality == null && supportedQualities.firstOrNull() == Quality.UHD)) 600 else 150
            val remainingMin = ((maxTotalMs - currentTotalMs()) / 60000.0).coerceAtLeast(0.5)
            val neededMb = (perMinMb * remainingMin * 2).toLong()   // Aufnahme + Export
            var free = freeMb
            var dropped = 0
            while (free < neededMb && drafts.dropOldestAuto()) { dropped++; free = android.os.StatFs(cacheDir.absolutePath).availableBytes / (1024 * 1024) }
            if (dropped > 0) Toast.makeText(this, getString(R.string.backup_dropped, dropped), Toast.LENGTH_LONG).show()
            if (free < neededMb) Toast.makeText(this, getString(R.string.low_space, free / 1024.0), Toast.LENGTH_LONG).show()
        } catch (_: Exception) { }
    }

    private fun onSegmentFinalized(event: VideoRecordEvent.Finalize, file: File) {
        val hitSizeLimit = event.error == VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED
        activeRecording = null
        overlayPlayer?.pause()
        musicPlayer?.pause()
        setTileVideosPlaying(false)
        main.post { persistSession() }
        val durationMs = event.recordingStats.recordedDurationNanos / 1_000_000
        // Auch bei manchen "Fehlern" (z.B. App in den Hintergrund) ist die Datei brauchbar.
        // Die Länge allein genügt nicht: bricht die Aufnahme ab, fehlt der Datei womöglich das Inhaltsverzeichnis.
        val usable = file.length() > 0 && durationMs > 200 && VideoConcat.isPlayable(file)
        if (!usable || event.hasError()) CrashLog.note(this, "finalize error=${event.error} cause=${event.cause} usable=$usable " +
            "durationMs=$durationMs bytes=${file.length()} ${file.name}")
        if (usable) {
            segments.add(Segment(file, durationMs, micGain))
        } else {
            file.delete()
            if (event.hasError()) {
                Log.e(TAG, "Segment fehlgeschlagen: ${event.error}", event.cause)
                Toast.makeText(this, getString(R.string.error, "Code ${event.error}"), Toast.LENGTH_SHORT).show()
            }
        }
        liveDurationMs = 0
        syncOverlayPlayer()
        refreshUi()
    }

    // ---------------------------------------------------------------- Löschen / Fertig

    private fun onDeletePressed() {
        if (activeRecording != null) return
        if (segments.isEmpty()) {
            Toast.makeText(this, R.string.no_segments, Toast.LENGTH_SHORT).show(); return
        }
        if (!deleteArmed) {
            deleteArmed = true
            if (inReview) {
                binding.review.reviewStatus.text = getString(R.string.tap_again_delete)
                // Zum letzten Segment springen, damit man sieht, was weg käme.
                player?.let { it.seekTo(segments.lastIndex, 0); it.play() }
                binding.review.playIcon.visibility = android.view.View.GONE
            } else {
                binding.statusText.text = getString(R.string.tap_again_delete)
                binding.segmentBar.templates = templateIndices()
                binding.segmentBar.update(segments.map { it.durationMs }, 0, true)
            }
            main.postDelayed(disarmRunnable, 3000)
        } else {
            main.removeCallbacks(disarmRunnable)
            deleteArmed = false
            // Offenes "Rückgängig" zuerst abschließen, sonst holt es das hier gelöschte Segment ohne Datei zurück
            main.removeCallbacks(undoExpire); undoExpire.run()
            if (segments.last().template != null) removeSegmentAt(segments.lastIndex)
            else segments.removeAt(segments.lastIndex).file.delete()
            trimAudioHistory(currentTotalMs())
            trimCaptions(currentTotalMs())
            persistSession()
            syncOverlayPlayer(afterDelete = true)
            Toast.makeText(this, R.string.segment_deleted, Toast.LENGTH_SHORT).show()
            if (inReview) {
                if (segments.isEmpty()) exitReview()
                else { player?.let { it.removeMediaItem(segments.size); it.seekTo(0, 0); it.play() }; buildReviewOverlayPlayer() }
            }
            refreshUi()
        }
    }

    private val disarmRunnable = Runnable { disarmDelete() }

    private fun disarmDelete() {
        if (!deleteArmed) return
        main.removeCallbacks(disarmRunnable)
        deleteArmed = false
        refreshUi()
    }

    private fun onFinishPressed() {
        if (activeRecording != null) return
        disarmDelete()
        if (segments.isEmpty()) {
            Toast.makeText(this, R.string.no_segments, Toast.LENGTH_SHORT).show(); return
        }
        enterReview()
    }

    // ---------------------------------------------------------------- Overlays

    private fun addImageOverlay(uri: Uri) {
        try {
            val bmp = loadBitmap(uri, 1280)
            val overlay = ImageOverlay(Overlay.newId(), bmp, cx = 0.5f, cy = 0.5f, widthFrac = 0.45f)
            overlay.createdAtMs = currentTotalMs()
            overlayStore.add(overlay)
            hintLiveOverlay()
            updateOverlayButtons(overlay)
            binding.gestureView.invalidate()
            Toast.makeText(this, R.string.overlay_hint, Toast.LENGTH_SHORT).show()
            persistSession()
        } catch (e: Exception) {
            Log.e(TAG, "Overlay laden fehlgeschlagen", e)
            Toast.makeText(this, getString(R.string.error, errorText(e, R.string.label_image)), Toast.LENGTH_LONG).show()
        }
    }

    /** Zuletzt gewählten Textstil als Standard für den nächsten Text merken. */
    private fun rememberTextStyle(color: Int, bg: Int?) {
        val e = prefs.edit().putInt("text_default_color", color)
        if (bg != null) e.putInt("text_default_bg", bg) else e.remove("text_default_bg")
        e.apply()
    }

    /** Text-Overlay anlegen (existing == null) oder bearbeiten. */
    private fun showTextDialog(existing: TextOverlay?) {
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()

        val defColor = prefs.getInt("text_default_color", android.graphics.Color.WHITE)
        val defBg = if (prefs.contains("text_default_bg")) prefs.getInt("text_default_bg", 0) else null
        var textRgb = (existing?.colorArgb ?: defColor) or 0xFF000000.toInt()
        var textAlpha = existing?.let { android.graphics.Color.alpha(it.colorArgb) } ?: android.graphics.Color.alpha(defColor)
        var bgOn = if (existing != null) existing.bgColorArgb != null else defBg != null
        var bgRgb = (existing?.bgColorArgb ?: defBg ?: android.graphics.Color.BLACK) or 0xFF000000.toInt()
        var bgAlpha = existing?.bgColorArgb?.let { android.graphics.Color.alpha(it) } ?: defBg?.let { android.graphics.Color.alpha(it) } ?: 200

        fun textColor() = (textRgb and 0x00FFFFFF) or (textAlpha shl 24)
        fun bgColor(): Int? = if (bgOn) (bgRgb and 0x00FFFFFF) or (bgAlpha shl 24) else null

        val input = android.widget.EditText(this).apply {
            hint = getString(R.string.text_hint)
            setText(existing?.text ?: "")
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 2; maxLines = 5
            gravity = android.view.Gravity.CENTER
            textSize = 22f
            setPadding(pad, pad, pad, pad)
        }
        val previewBg = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 12 * dp }
        fun refreshPreview() {
            input.setTextColor(textColor())
            input.setHintTextColor(0x88888888.toInt())
            val bg = bgColor()
            previewBg.setColor(bg ?: 0x22888888)
            input.background = previewBg
        }

        fun label(res: Int) = android.widget.TextView(this).apply {
            text = getString(res); textSize = 13f; setPadding(0, pad, 0, pad / 4)
        }

        /** Zwei Reihen Farbfelder; onPick liefert die RGB-Farbe. */
        fun hideKeyboard() {
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .hideSoftInputFromWindow(input.windowToken, 0)
        }
        fun swatchGrid(selected: () -> Int, onPick: (Int) -> Unit): android.view.View {
            val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
            val views = mutableListOf<Pair<Int, android.view.View>>()
            fun refresh() { views.forEach { (c, v) -> v.scaleX = if (c == (selected() or 0xFF000000.toInt())) 1.2f else 1f; v.scaleY = v.scaleX } }
            TextRenderer.COLORS.forEach { c ->
                val size = (34 * dp).toInt()
                val v = android.view.View(this).apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(size, size).apply { setMargins(pad / 3, pad / 4, pad / 3, pad / 4) }
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(c); setStroke(3, 0xFF888888.toInt())
                    }
                    setOnClickListener { hideKeyboard(); onPick(c); refresh(); refreshPreview() }
                }
                views.add(c to v); row.addView(v)
            }
            refresh()
            return android.widget.HorizontalScrollView(this).apply { addView(row); isHorizontalScrollBarEnabled = false }
        }

        fun slider(initial: Int, onChange: (Int) -> Unit) = android.widget.SeekBar(this).apply {
            max = 100; progress = initial
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar, v: Int, fromUser: Boolean) { onChange(v); refreshPreview() }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar) { hideKeyboard() }
                override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
            })
        }

        val sec = Sections(this)
        sec.section(getString(R.string.text_dialog_title))
        sec.custom(input)
        sec.section(getString(R.string.text_color))
        sec.custom(swatchGrid({ textRgb }) { textRgb = it })
        sec.slider(getString(R.string.text_opacity), textAlpha * 100 / 255, onChange = { textAlpha = it * 255 / 100; refreshPreview() })
        sec.section(getString(R.string.text_background))
        val bgCard = Sections(this)
        bgCard.section(null)
        bgCard.custom(swatchGrid({ bgRgb }) { bgRgb = it })
        bgCard.slider(getString(R.string.bg_opacity), bgAlpha * 100 / 255, onChange = { bgAlpha = it * 255 / 100; refreshPreview() })
        bgCard.root.visibility = if (bgOn) android.view.View.VISIBLE else android.view.View.GONE
        sec.switch(getString(R.string.text_background), bgOn) { on -> bgOn = on; bgCard.root.visibility = if (on) android.view.View.VISIBLE else android.view.View.GONE; refreshPreview() }
        sec.root.addView(bgCard.root)
        val box = sec.root
        refreshPreview()
        input.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_ENTER_ACTION
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) { hideKeyboard(); true } else false
        }

        val textDialog = Sheet(this)
            .setTitle(R.string.text_dialog_title)
            .setSections(sec)
            .setPositiveButton(R.string.ok) { _, _ ->
                val text = input.text.toString().trim()
                if (text.isEmpty()) return@setPositiveButton
                if (existing == null) {
                    val o = TextOverlay(Overlay.newId(), text, textColor(), bgColor(), widthFrac = prefs.getFloat("text_default_width", 0.6f))
                    o.createdAtMs = currentTotalMs()
                    overlayStore.add(o)
                    rememberTextStyle(textColor(), bgColor())
                    hintLiveOverlay()
                    updateOverlayButtons(o)
                } else {
                    existing.text = text; existing.colorArgb = textColor(); existing.bgColorArgb = bgColor()
                    existing.rerender()
                    overlayStore.publish()
                    updateOverlayButtons(existing)
                }
                binding.gestureView.invalidate()
                persistSession()
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        // Bei offener Tastatur schrumpft der Dialog und bleibt scrollbar, statt nach oben zu rutschen
        textDialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        textDialog.show()
        input.requestFocus()
    }

    // ---------------------------------------------------------------- Einstellungen & Tipps

    /** Werkzeugtaste aktiv (weiß gefüllt, dunkles Symbol) oder Glas. */
    private fun setToolActive(btn: android.widget.ImageButton, on: Boolean) {
        btn.setBackgroundResource(if (on) R.drawable.bg_round_button_accent else R.drawable.bg_round_button)
        btn.imageTintList = android.content.res.ColorStateList.valueOf(if (on) 0xFF141414.toInt() else 0xFFFFFFFF.toInt())
    }

    /**
     * Druckfeedback nach Apple-Regel: Taste schrumpft beim Berühren (touch-down) auf 97 % und federt
     * beim Loslassen zurück. Wird auf alle Tasten der Aufnahme- und Review-Ansicht gelegt.
     */
    private fun installPressFeedback(root: android.view.View) {
        if (root is android.view.ViewGroup) { for (i in 0 until root.childCount) installPressFeedback(root.getChildAt(i)); if (root !is android.widget.Button) return }
        if (root !is android.widget.ImageButton && root !is android.widget.Button && !(root is android.widget.TextView && root.id == R.id.qualityButton)) return
        root.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(90).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(android.view.animation.OvershootInterpolator(2f)).start()
            }
            false
        }
    }

    private var proSheet: android.app.Dialog? = null

    /** Pro-Schranke: true = frei. Sonst Pro-Seite öffnen. */
    private fun requirePro(): Boolean { if (isPro) return true; showProSheet(); return false }

    /** Knopf als Pro-Funktion kennzeichnen (Krone oben rechts, halbe Deckkraft), solange kein Pro. */
    private fun markPro(btn: android.widget.ImageButton) {
        if (isPro) { btn.foreground = null; btn.alpha = 1f; return }
        val dp = resources.displayMetrics.density
        val crown = androidx.core.content.ContextCompat.getDrawable(this, R.drawable.ic_crown)!!
        btn.foreground = android.graphics.drawable.LayerDrawable(arrayOf(crown)).apply {
            setLayerGravity(0, android.view.Gravity.TOP or android.view.Gravity.END)
            setLayerSize(0, (14 * dp).toInt(), (14 * dp).toInt())
            setLayerInset(0, 0, 0, 0, 0)
        }
        btn.alpha = 0.6f
    }
    private fun refreshProMarks() {
        markPro(binding.greenscreenButton)
        markPro(binding.tileVideoButton)
        markPro(binding.review.reviewTemplatesButton)
        binding.review.captionsEditButton.alpha = 1f
    }
    private fun onProChanged() {
        // Offenes Pro-Fenster aktualisieren (Preise geladen / Kauf abgeschlossen)
        if (proSheet?.isShowing == true) { proSheet?.dismiss(); showProSheet() }
        if (isPro && proJustBought) { proJustBought = false; Toast.makeText(this, R.string.pro_thanks, Toast.LENGTH_LONG).show() }
        refreshProMarks()
    }
    private var proJustBought = false

    /** Pro-Seite: Vorteile, zwei Preiskarten (Jahr hervorgehoben), Wiederherstellen. */
    fun showProSheet() {
        val dp = resources.displayMetrics.density; val pad = (16 * dp).toInt()
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        fun text(t: CharSequence, size: Float, color: Int, bold: Boolean = false, center: Boolean = false) = android.widget.TextView(this).apply {
            this.text = t; textSize = size; setTextColor(color); if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
            if (center) gravity = android.view.Gravity.CENTER
        }
        // Kopf: Krone, ein Satz (beide Zustände)
        box.addView(text("👑", 30f, 0xFFE4B85A.toInt(), center = true))
        box.addView(text(getString(if (isPro) R.string.pro_active_short else R.string.pro_tagline), 14f, 0xFFB7CFCB.toInt(), center = true).apply { setPadding(0, (4 * dp).toInt(), 0, pad) })
        if (isPro) {
            // Status-Karte: grüner Haken, "aktiv", ein Satz
            box.addView(android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(pad, (14 * dp).toInt(), pad, (14 * dp).toInt())
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0x1A34C759); cornerRadius = 16 * dp; setStroke((1.5f * dp).toInt(), Sheet.GREEN)
                }
                addView(text("✓", 20f, Sheet.GREEN, bold = true).apply { setPadding(0, 0, (12 * dp).toInt(), 0) })
                addView(android.widget.LinearLayout(this@MainActivity).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    addView(text(getString(R.string.pro_active_title), 16f, 0xFFFFFFFF.toInt(), bold = true))
                    addView(text(getString(R.string.pro_active_text), 12.5f, 0xFFB7CFCB.toInt()))
                }, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = (6 * dp).toInt() })
        }
        // Vorteile als Häkchen-Kacheln in zwei Spalten (beide Zustände)
        run {
            val benefits = resources.getStringArray(R.array.pro_benefits)
            val grid = android.widget.GridLayout(this).apply { columnCount = 2 }
            benefits.forEach { b ->
                grid.addView(android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding((10 * dp).toInt(), (9 * dp).toInt(), (10 * dp).toInt(), (9 * dp).toInt())
                    background = android.graphics.drawable.GradientDrawable().apply { setColor(Sheet.CARD); cornerRadius = 12 * dp }
                    addView(text("✓", 14f, Sheet.GREEN, bold = true).apply { setPadding(0, 0, (8 * dp).toInt(), 0) })
                    addView(text(b, 12.5f, 0xFFFFFFFF.toInt()))
                }, android.widget.GridLayout.LayoutParams(android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f), android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)).apply {
                    width = 0; setMargins((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt())
                })
            }
            box.addView(grid)
        }
        if (isPro) {
            // Hauptknopf weiß: Abo verwalten (Play), darunter Wiederherstellen
            box.addView(android.widget.TextView(this).apply {
                text = getString(R.string.pro_manage)
                textSize = 17f; setTextColor(0xFF141414.toInt()); typeface = android.graphics.Typeface.DEFAULT_BOLD; gravity = android.view.Gravity.CENTER
                setPadding(0, (15 * dp).toInt(), 0, (15 * dp).toInt())
                background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFFFFFFFF.toInt()); cornerRadius = 14 * dp }
                setOnClickListener {
                    startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/account/subscriptions?sku=${Pro.SUB_ID}&package=$packageName")))
                }
            }, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (14 * dp).toInt() })
            box.addView(android.widget.TextView(this).apply {
                text = getString(R.string.pro_restore); textSize = 13f; setTextColor(0xFFB7CFCB.toInt()); typeface = android.graphics.Typeface.DEFAULT_BOLD; gravity = android.view.Gravity.CENTER
                setPadding(0, (10 * dp).toInt(), 0, 0); setOnClickListener { pro.refresh(); Toast.makeText(this@MainActivity, R.string.pro_restoring, Toast.LENGTH_SHORT).show() }
            })
        } else {
            // Pläne als Auswahl: Jahr vorausgewählt
            val plans = pro.plans()
            val yearly = plans.firstOrNull { it.planId == Pro.PLAN_YEARLY }
            val monthly = plans.firstOrNull { it.planId == Pro.PLAN_MONTHLY }
            var chosen = if (yearly != null) Pro.PLAN_YEARLY else Pro.PLAN_MONTHLY
            val planViews = ArrayList<Pair<String, android.view.View>>()
            fun styleCard(v: android.view.View, selected: Boolean) {
                v.background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(if (selected) 0x1AE4B85A else Sheet.CARD); cornerRadius = 16 * dp
                    setStroke((1.5f * dp).toInt(), if (selected) 0xFFE4B85A.toInt() else 0x24FFFFFF)
                }
                (v.findViewWithTag<android.view.View>("radio") as? android.widget.TextView)?.text = if (selected) "●" else "○"
            }
            fun card(planId: String, title: CharSequence, sub: CharSequence?, price: CharSequence, badge: CharSequence?): android.view.View {
                val row = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(pad, (14 * dp).toInt(), pad, (14 * dp).toInt())
                    addView(text("○", 18f, 0xFFE4B85A.toInt()).apply { tag = "radio"; setPadding(0, 0, (12 * dp).toInt(), 0) })
                    addView(android.widget.LinearLayout(this@MainActivity).apply {
                        orientation = android.widget.LinearLayout.VERTICAL
                        addView(android.widget.LinearLayout(this@MainActivity).apply {
                            orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                            addView(text(title, 16f, 0xFFFFFFFF.toInt(), bold = true))
                            badge?.let { addView(text(it, 10f, 0xFF1A1400.toInt(), bold = true).apply {
                                setPadding((8 * dp).toInt(), (2 * dp).toInt(), (8 * dp).toInt(), (2 * dp).toInt())
                                background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFFE4B85A.toInt()); cornerRadius = 7 * dp }
                                layoutParams = android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = (8 * dp).toInt() }
                            }) }
                        })
                        sub?.let { addView(text(it, 12.5f, 0xFFB7CFCB.toInt())) }
                    }, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(text(price, 17f, 0xFFFFFFFF.toInt(), bold = true).apply { fontFeatureSettings = "tnum" })
                    setOnClickListener { chosen = planId; planViews.forEach { (id, v) -> styleCard(v, id == chosen) } }
                }
                planViews.add(planId to row); styleCard(row, planId == chosen)
                return row
            }
            val lp = android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (10 * dp).toInt() }
            if (plans.isEmpty()) {
                box.addView(text(if (pro.lastError != null) getString(R.string.pro_prices_error) else getString(R.string.pro_prices_loading), 14f, 0xFFB7CFCB.toInt(), center = true).apply { setPadding(0, pad, 0, pad) })
            } else {
                yearly?.let { y ->
                    val sub = if (y.hasTrial) getString(R.string.pro_trial_then, y.trialDays, y.price) else getString(R.string.pro_per_year)
                    box.addView(card(Pro.PLAN_YEARLY, getString(R.string.pro_yearly), sub, y.price, if (y.hasTrial) getString(R.string.pro_badge_trial, y.trialDays) else null), lp)
                }
                monthly?.let { m -> box.addView(card(Pro.PLAN_MONTHLY, getString(R.string.pro_monthly), getString(R.string.pro_cancel_anytime), m.price, null), lp) }
                // Hauptknopf weiß
                box.addView(android.widget.TextView(this).apply {
                    text = getString(if (yearly?.hasTrial == true) R.string.pro_cta_trial else R.string.pro_cta_buy)
                    textSize = 17f; setTextColor(0xFF141414.toInt()); typeface = android.graphics.Typeface.DEFAULT_BOLD; gravity = android.view.Gravity.CENTER
                    setPadding(0, (15 * dp).toInt(), 0, (15 * dp).toInt())
                    background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFFFFFFFF.toInt()); cornerRadius = 14 * dp }
                    setOnClickListener { proJustBought = true; if (!pro.buy(this@MainActivity, chosen)) Toast.makeText(this@MainActivity, R.string.pro_prices_error, Toast.LENGTH_SHORT).show() }
                }, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (14 * dp).toInt() })
            }
            box.addView(text(getString(R.string.pro_terms), 11f, 0xFF8A8B96.toInt(), center = true).apply { setPadding(0, (10 * dp).toInt(), 0, 0) })
            box.addView(android.widget.TextView(this).apply {
                text = getString(R.string.pro_restore); textSize = 13f; setTextColor(0xFFB7CFCB.toInt()); typeface = android.graphics.Typeface.DEFAULT_BOLD; gravity = android.view.Gravity.CENTER
                setPadding(0, (10 * dp).toInt(), 0, 0); setOnClickListener { pro.refresh(); Toast.makeText(this@MainActivity, R.string.pro_restoring, Toast.LENGTH_SHORT).show() }
            })
        }
        proSheet = Sheet(this).setTitle(if (isPro) R.string.pro_title else R.string.pro_title_upsell).setView(box).show()
    }

    /** Gewähltes Erkennungsmodell; ohne Pro immer Top (0). */
    private fun captionModelIndex(): Int = if (isPro) prefs.getInt("captions_model", 1) else 0

    private fun isProFromPlay(): Boolean = getSharedPreferences("pro_prefs", MODE_PRIVATE).getLong("pro_valid_until", 0L) > System.currentTimeMillis()

    private var settingsSheet: android.app.Dialog? = null
    private fun showSettings() {
        val sec = Sections(this)

        // BabaCut Pro
        sec.section("BabaCut Pro")
        sec.button(getString(if (isPro) R.string.pro_active_title else R.string.pro_title_upsell),
            getString(if (isPro) R.string.pro_active_short else R.string.pro_upsell_short)) { showProSheet() }
        if (BuildConfig.DEBUG) sec.switch("Debug: Pro simulieren", Pro.isActive(this) && !isProFromPlay()) { on -> Pro.setDebugOverride(this, on) }

        // Vorlagen
        sec.section(getString(R.string.templates_title))
        if (isPro) sec.button(getString(R.string.templates_title), getString(R.string.templates_count, templates.all().size, TemplateStore.SLOTS)) {
            settingsSheet?.dismiss(); showTemplates()
        } else sec.lockedRow(getString(R.string.templates_title), getString(R.string.templates_short)) { showProSheet() }

        // Sprache
        val langTags = listOf("", "en", "de", "tr", "es", "fr", "fa", "ar")
        val langNames = listOf(getString(R.string.language_system), "English", "Deutsch", "Türkçe", "Español", "Français", "فارسی", "العربية")
        val currentLang = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales().toLanguageTags()
        sec.section(getString(R.string.settings_language))
        sec.choice(getString(R.string.settings_language), langNames, langTags.indexOfFirst { it.isNotEmpty() && currentLang.startsWith(it) }.coerceAtLeast(0)) { pos ->
            val tag = langTags[pos]
            androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                if (tag.isEmpty()) androidx.core.os.LocaleListCompat.getEmptyLocaleList() else androidx.core.os.LocaleListCompat.forLanguageTags(tag))
        }

        // Untertitel
        sec.section(getString(R.string.settings_captions))
        sec.switch(getString(R.string.captions_always), prefs.getBoolean("captions_auto", false)) { on -> prefs.edit().putBoolean("captions_auto", on).apply() }
        sec.choice(getString(R.string.captions_language), captionLanguages.map { it.second },
            captionLanguages.indexOfFirst { it.first == prefs.getString("captions_lang", null) }.coerceAtLeast(0)) { pos ->
            prefs.edit().putString("captions_lang", captionLanguages[pos].first).apply()
        }
        val models = de.codinix.videoeditor.whisper.ModelManager.Model.values()
        sec.choice(getString(R.string.captions_model),
            models.mapIndexed { i, it -> resources.getStringArray(R.array.model_labels)[i] + if (modelManager.isAvailable(it)) "" else " · ${it.approxMb} MB" },
            captionModelIndex(), locked = if (isPro) emptySet() else setOf(1, 2), onLocked = { showProSheet() }) { pos ->
            if (prefs.getInt("captions_model", 1) != pos) { prefs.edit().putInt("captions_model", pos).apply(); prefetchCaptionModel() }
        }

        // Aufnahme
        sec.section(getString(R.string.settings_recording))
        val qualities = listOf<Quality?>(null) + QUALITY_ORDER
        sec.choice(getString(R.string.settings_default_quality),
            qualities.map { q -> if (q == null) getString(R.string.settings_default_quality_highest) else label(q) },
            qualities.indexOfFirst { q -> (q?.let { label(it) }) == prefs.getString("default_quality", null) }.coerceAtLeast(0)) { pos ->
            val q = qualities[pos]
            prefs.edit().putString("default_quality", q?.let { label(it) }).apply()
            if (segments.isEmpty() && activeRecording == null) { preferredQuality = q; bindCamera() }
        }
        sec.switch(getString(R.string.preview_sound), previewSoundOn) { on -> if (on != previewSoundOn) binding.previewSoundButton.performClick() }
        val zones = resources.getStringArray(R.array.safe_zones)
        // Hintergrundmusik: Standard für jede neue Aufnahme
        sec.section(getString(R.string.settings_music))
        sec.switch(getString(R.string.music_auto), prefs.getBoolean("music_auto", false), sub = getString(R.string.music_auto_hint)) { on ->
            prefs.edit().putBoolean("music_auto", on).apply()
            if (on) MusicLibrary.track(prefs.getString("music_track", null))?.let { t -> bgExecutor.execute { MusicLibrary.download(this, t) } }
        }
        val lib = MusicLibrary.tracks
        if (lib.isEmpty()) sec.note(getString(if (MusicLibrary.lastError != null) R.string.music_library_error else R.string.music_library_loading))
        else {
            val names = lib.map { it.title }
            val lockedIdx = if (isPro) emptySet() else lib.mapIndexedNotNull { i, t -> if (t.free) null else i }.toSet()
            sec.choice(getString(R.string.music_default_track), names, lib.indexOfFirst { it.id == prefs.getString("music_track", null) }.coerceAtLeast(0),
                locked = lockedIdx, onLocked = { showProSheet() }) { pos ->
                prefs.edit().putString("music_track", lib[pos].id).apply()
                bgExecutor.execute { MusicLibrary.download(this, lib[pos]) }
            }
        }
        sec.slider(getString(R.string.music_volume), prefs.getInt("music_volume", 25), max = 200, onChange = {}, onRelease = { v -> prefs.edit().putInt("music_volume", v).apply() })
        sec.choice(getString(R.string.settings_safe_zone), zones.toList(), prefs.getInt("safe_zone", 0), sub = getString(R.string.safe_zone_hint),
            locked = if (isPro) emptySet() else setOf(1, 2, 3), onLocked = { showProSheet() }) { pos ->
            prefs.edit().putInt("safe_zone", pos).apply()
            binding.safeZone.platform = pos; binding.review.reviewSafeZone.platform = pos
        }

        // Mosaik
        sec.section(getString(R.string.settings_mosaic))
        sec.switch(getString(R.string.mosaic_gap_white), prefs.getBoolean("mosaic_gap_white", false)) { on ->
            prefs.edit().putBoolean("mosaic_gap_white", on).apply(); mosaic.gapWhite = on; publishMosaic()
        }
        sec.switch(getString(R.string.mosaic_rainbow), prefs.getBoolean("mosaic_rainbow", false)) { on ->
            prefs.edit().putBoolean("mosaic_rainbow", on).apply(); mosaic.rainbowGaps = on; publishMosaic()
        }

        // Export-Sicherungen
        sec.section(getString(R.string.settings_backups))
        val backupCounts = listOf(0, 1, 3, 5)
        sec.choice(getString(R.string.settings_backups), backupCounts.map { if (it == 0) getString(R.string.off) else it.toString() },
            backupCounts.indexOf(prefs.getInt("auto_backups", 3)).coerceAtLeast(0), sub = getString(R.string.backups_hint),
            locked = if (isPro) emptySet() else setOf(2, 3), onLocked = { showProSheet() }) { pos ->
            prefs.edit().putInt("auto_backups", backupCounts[pos]).apply(); drafts.pruneAuto(backupCounts[pos])
        }

        // Gesten
        sec.section(getString(R.string.settings_gestures))
        sec.note(getString(R.string.gestures_text))

        // Hilfe
        sec.section(getString(R.string.settings_help))
        sec.button(getString(R.string.settings_show_tips)) {
            prefs.edit().putBoolean("tips_shown", false).putBoolean("tip_headphones_shown", false).putInt("file_browser_hint_count", 0).apply(); showFirstRunTips()
        }
        sec.button(getString(R.string.settings_crash)) {
            val rep = listOfNotNull(CrashLog.previous(this)?.let { CrashLog.localised(this, it) }, CrashLog.systemExits(this), CrashLog.notes(this))
                .joinToString("\n\n––––––––\n\n").ifEmpty { null }
            if (rep == null) Toast.makeText(this, R.string.settings_no_crash, Toast.LENGTH_SHORT).show()
            else Sheet(this).setTitle(R.string.settings_crash)
                .setView(android.widget.TextView(this).apply { text = rep; textSize = 11f; typeface = android.graphics.Typeface.MONOSPACE; setTextIsSelectable(true); setTextColor(0xFFDDDDE2.toInt()) })
                .setPositiveButton(R.string.copy) { _, _ ->
                    getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("crash", rep))
                    Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
                }.setNegativeButton(R.string.ok, null).show()
        }
        sec.button(getString(R.string.licenses_title)) { showLicenses() }
        sec.button(getString(R.string.privacy_title)) {
            Sheet(this).setTitle(R.string.privacy_title).setMessage(getString(R.string.privacy_text)).setPositiveButton(R.string.ok, null).show()
        }
        sec.note(getString(R.string.settings_version, BuildConfig.VERSION_NAME))

        settingsSheet = Sheet(this).setTitle(R.string.settings).setTall(true, selfScrolling = false).setSections(sec).show()
    }

    /** Open-Source-Lizenzen der verwendeten Bibliotheken. */
    private fun showLicenses() {
        val text = """
BabaCut uses the following open-source software:

whisper.cpp — Copyright (c) 2023-2024 The ggml authors. MIT License.
Whisper models (ggml) — OpenAI, MIT License.
AndroidX, CameraX, Media3 (ExoPlayer, Transformer, Effect) — The Android Open Source Project, Apache License 2.0.
Material Components for Android — Google LLC, Apache License 2.0.
Kotlin Standard Library — JetBrains s.r.o., Apache License 2.0.

MIT License: Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions: The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software. THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND.

Apache License 2.0: Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
        """.trimIndent()
        Sheet(this).setTitle(R.string.licenses_title).setTall(true, selfScrolling = false)
            .setView(android.widget.TextView(this).apply { this.text = text; textSize = 12.5f; setTextColor(0xFFDDDDE2.toInt()); setTextIsSelectable(true); setLineSpacing(0f, 1.2f) })
            .setPositiveButton(R.string.ok, null).show()
    }

    /** Drei kurze Tipp-Karten beim ersten Öffnen, nacheinander. */
    private fun showFirstRunTips() {
        prefs.edit().putBoolean("tips_shown", true).apply()
        showTip(getString(R.string.tip_record), 4500, gesture = false)
        main.postDelayed({ showTip(getString(R.string.tip_toolbar), 4500, gesture = false) }, 5000)
        main.postDelayed({ showTip(getString(R.string.tip_overlays), 5500, gesture = true) }, 10_000)
        main.postDelayed({ showTip(getString(R.string.tip_file_browser), 6000, gesture = false) }, 16_000)
    }

    /** Einmaliger Hinweis beim ersten Video im Bild; Punkt am Kopfhörer-Knopf, solange Ton nur mit Kopfhörern hörbar wäre. */
    private fun onVideoPresenceChanged() {
        val hasVideo = anyLiveVideo()
        binding.previewSoundButton.setImageResource(if (hasVideo && !previewSoundOn) R.drawable.ic_headphones_dot else R.drawable.ic_headphones)
        if (hasVideo && !prefs.getBoolean("tip_headphones_shown", false)) {
            prefs.edit().putBoolean("tip_headphones_shown", true).apply()
            showTip(getString(R.string.tip_headphones), 7000, gesture = false)
        }
    }

    // ---------------------------------------------------------------- Farbfilter

    private fun updateFilterButton() {
        setToolActive(binding.filterButton, compositor.colorFilter != 0)
    }

    /** Filter-Auswahl als Vorschaukarten; wirkt sofort in Vorschau und Aufnahme (auch mitten im Segment). */
    private fun showFilterDialog() {
        val dp = resources.displayMetrics.density
        val pad = (12 * dp).toInt()
        val cardW = (104 * dp).toInt(); val cardH = (74 * dp).toInt()
        val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; setPadding(pad, pad, pad, 0) }
        lateinit var dlg: android.app.Dialog
        fun render() {
            row.removeAllViews()
            resources.getStringArray(R.array.filter_names).forEachIndexed { idx, name ->
                val img = android.widget.ImageView(this).apply {
                    scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    setImageBitmap(de.codinix.videoeditor.gl.ColorFilters.preview(idx, 96, 68))
                    clipToOutline = true
                    background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 8 * dp }
                }
                val lockedF = !isPro && idx >= 3
                val label = android.widget.TextView(this).apply { text = if (lockedF) "👑 $name" else name; textSize = 11f; gravity = android.view.Gravity.CENTER; setPadding(0, pad / 3, 0, 0) }
                val card = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(cardW, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(pad / 3, 0, pad / 3, 0) }
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 10 * dp; setColor(0xFF2A2A34.toInt())
                        setStroke((2.5f * dp).toInt(), if (idx == compositor.colorFilter) 0xFFFF3B4E.toInt() else 0x00000000)
                    }
                    setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
                    if (lockedF) alpha = 0.5f
                    addView(img, android.widget.LinearLayout.LayoutParams(cardW - pad, cardH))
                    addView(label)
                    setOnClickListener {
                        if (lockedF) { showProSheet(); return@setOnClickListener }
                        compositor.colorFilter = idx
                        prefs.edit().putInt("color_filter", idx).apply()
                        updateFilterButton(); persistSession(); render()
                    }
                }
                row.addView(card)
            }
        }
        render()
        dlg = Sheet(this)
            .setTitle(R.string.filter)
            .setView(android.widget.HorizontalScrollView(this).apply { addView(row); isHorizontalScrollBarEnabled = false })
            .setPositiveButton(R.string.ok, null)
            .create()
        dlg.show()
    }

    // ---------------------------------------------------------------- Mosaik

    private fun publishMosaic() {
        compositor.mosaic = if (mosaicActive) mosaic.snapshot() else null
        binding.gestureView.invalidate()
        persistSession()
    }

    private fun updateTileButtons() {
        onVideoPresenceChanged()
        val show = mosaicActive && mosaic.selected >= 0
        if (show) {
            // Overlay-Knopfspalte ausblenden, solange eine Kachel ausgewählt ist
            listOf(binding.removeOverlayButton, binding.soundButton, binding.editTextButton, binding.shapeButton, binding.borderButton)
                .forEach { it.visibility = android.view.View.GONE }
        } else if (!mosaicActive || mosaic.selected < 0) {
            updateOverlayButtons(overlayStore.selected())
        }
        val v = if (show) android.view.View.VISIBLE else android.view.View.GONE
        binding.tileMediaButton.visibility = v
        binding.tileCameraButton.visibility = v
        binding.tileFillButton.visibility = v
        binding.tileVideoButton.visibility = v
        binding.tileSoundButton.visibility = if (show && mosaic.tiles[mosaic.selected].kind == de.codinix.videoeditor.overlay.Mosaic.KIND_VIDEO)
            android.view.View.VISIBLE else android.view.View.GONE
        if (show) {
            val t = mosaic.tiles[mosaic.selected]
            binding.tileCameraButton.alpha = if (t.kind == de.codinix.videoeditor.overlay.Mosaic.KIND_CAMERA) 0.4f else 1f
        }
        setToolActive(binding.mosaicButton, mosaicActive)
    }

    private var mosaicPopup: android.widget.PopupWindow? = null

    /** TikTok-artiges Panel neben dem Knopf: „Aus“ + fünf Raster-Symbole, aktives weiß hinterlegt. */
    private fun showMosaicDialog() {
        if (activeRecording != null) return
        if (greenscreenActive || overlayStore.cameraOverlay() != null) { Toast.makeText(this, R.string.mosaic_conflict, Toast.LENGTH_SHORT).show(); return }
        mosaicPopup?.dismiss()
        val dp = resources.displayMetrics.density
        val pad = (8 * dp).toInt()
        val col = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            background = getDrawable(R.drawable.bg_panel)
            setPadding(pad, pad, pad, pad)
        }
        lateinit var popup: android.widget.PopupWindow
        val icons = listOf(0, R.drawable.ic_layout_2rows, R.drawable.ic_layout_2cols, R.drawable.ic_layout_3rows, R.drawable.ic_layout_3cols, R.drawable.ic_layout_2x2)
        fun pick(layout: Int) {
            mosaic.changeLayout(layout)
            if (!mosaicActive) mosaic.selected = -1
            publishMosaic(); updateTileButtons()
            if (mosaicActive) showTip(getString(R.string.mosaic_tip))
            popup.dismiss()
        }
        icons.forEachIndexed { idx, res ->
            val selected = idx == mosaic.layout
            val item: android.view.View = if (idx == 0) android.widget.TextView(this).apply {
                text = getString(R.string.off); textSize = 15f; setTextColor(if (selected) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
                gravity = android.view.Gravity.CENTER
            } else android.widget.ImageView(this).apply {
                setImageResource(res)
                if (selected) setColorFilter(0xFF000000.toInt())
            }
            item.layoutParams = android.widget.LinearLayout.LayoutParams((56 * dp).toInt(), (48 * dp).toInt()).apply { setMargins(0, pad / 2, 0, pad / 2) }
            item.setPadding(pad, pad, pad, pad)
            if (selected) item.background = getDrawable(R.drawable.bg_panel_selected)
            item.setOnClickListener { pick(idx) }
            col.addView(item)
        }
        // Trennlinien-Optionen
        col.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_border)
            alpha = if (mosaic.rainbowGaps || mosaic.gapWhite) 1f else 0.6f
            layoutParams = android.widget.LinearLayout.LayoutParams((56 * dp).toInt(), (44 * dp).toInt()).apply { setMargins(0, pad, 0, 0) }
            setPadding(pad + 4, pad, pad + 4, pad)
            setOnClickListener { popup.dismiss(); showMosaicLineOptions() }
        })
        popup = android.widget.PopupWindow(col, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, true).apply {
            elevation = 8 * dp
            isOutsideTouchable = true
        }
        mosaicPopup = popup
        // Links neben dem Knopf; vertikal am Knopf zentriert, aber immer komplett im Bild
        val anchor = binding.mosaicButton
        col.measure(android.view.View.MeasureSpec.UNSPECIFIED, android.view.View.MeasureSpec.UNSPECIFIED)
        val loc = IntArray(2); anchor.getLocationOnScreen(loc)
        val rootLoc = IntArray(2); binding.root.getLocationOnScreen(rootLoc)
        val screenH = binding.root.height
        val x = loc[0] - col.measuredWidth - (8 * dp).toInt()
        val anchorCenterY = loc[1] - rootLoc[1] + anchor.height / 2
        val minY = (24 * dp).toInt(); val maxY = screenH - col.measuredHeight - (24 * dp).toInt()
        val y = (anchorCenterY - col.measuredHeight / 2).coerceIn(minY, maxOf(minY, maxY)) + rootLoc[1]
        popup.showAtLocation(binding.root, android.view.Gravity.NO_GRAVITY, x, y)
    }

    private fun showMosaicLineOptions() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val gapWhite = com.google.android.material.materialswitch.MaterialSwitch(this).apply {
            text = getString(R.string.mosaic_gap_white); isChecked = mosaic.gapWhite
        }
        val rainbow = com.google.android.material.materialswitch.MaterialSwitch(this).apply {
            text = getString(R.string.mosaic_rainbow); isChecked = mosaic.rainbowGaps; setPadding(0, pad / 2, 0, 0)
        }
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0)
            addView(gapWhite); addView(rainbow)
        }
        Sheet(this)
            .setTitle(R.string.mosaic_title)
            .setView(box)
            .setPositiveButton(R.string.ok) { _, _ ->
                mosaic.gapWhite = gapWhite.isChecked; mosaic.rainbowGaps = rainbow.isChecked
                publishMosaic()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showTileFillDialog(t: de.codinix.videoeditor.overlay.Mosaic.Tile) {
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; setPadding(pad, pad, pad, pad) }
        lateinit var dlg: android.app.Dialog
        TextRenderer.COLORS.forEach { c ->
            val size = (36 * dp).toInt()
            row.addView(android.view.View(this).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(size, size).apply { setMargins(pad / 3, 0, pad / 3, 0) }
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(c)
                    setStroke((if (c == t.fillColor) 4 else 1) * dp.toInt().coerceAtLeast(1), 0xFFFFFFFF.toInt())
                }
                setOnClickListener { t.fillColor = c; publishMosaic(); dlg.dismiss() }
            })
        }
        dlg = Sheet(this)
            .setTitle(R.string.tile_fill)
            .setView(android.widget.HorizontalScrollView(this).apply { addView(row); isHorizontalScrollBarEnabled = false })
            .setNegativeButton(R.string.cancel, null)
            .create()
        dlg.show()
    }

    /** Kurzer, halbtransparenter Hinweis oben im Bild mit Gesten-Animation, verschwindet nach [ms]. */
    private fun showTip(text: String, ms: Long = 5000, gesture: Boolean = true) {
        val card = binding.tipCard
        binding.tipText.text = text
        binding.tipGesture.visibility = if (gesture) android.view.View.VISIBLE else android.view.View.GONE
        card.alpha = 0f; card.visibility = android.view.View.VISIBLE
        card.animate().alpha(1f).setDuration(250).start()
        main.removeCallbacks(hideTip)
        main.postDelayed(hideTip, ms)
    }
    private val hideTip = Runnable {
        binding.tipCard.animate().alpha(0f).setDuration(400).withEndAction { binding.tipCard.visibility = android.view.View.GONE }.start()
    }

    private fun setTileImage(uri: Uri) {
        val idx = mosaic.selected
        if (idx < 0) return
        try {
            val bmp = loadBitmap(uri, 1920)
            val t = mosaic.tiles[idx]
            releaseTileVideo(t)
            t.kind = de.codinix.videoeditor.overlay.Mosaic.KIND_IMAGE; t.bitmap = bmp; t.zoom = 1f; t.offX = 0f; t.offY = 0f
            publishMosaic(); updateTileButtons()
        } catch (e: Exception) {
            Log.e(TAG, "Kachelbild laden fehlgeschlagen", e)
            Toast.makeText(this, getString(R.string.error, errorText(e, R.string.label_image)), Toast.LENGTH_LONG).show()
        }
    }

    /** Video in die ausgewählte Kachel: kopieren, ggf. auf 1080p rechnen, Player anlegen. */
    private fun setTileVideo(uri: Uri) {
        val idx = mosaic.selected
        if (idx < 0) return
        val dialog: AlertDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.tile_video)
            .setMessage(R.string.video_copying)
            .setCancelable(false)
            .show()
        bgExecutor.execute {
            try {
                val raw = File(workDir, "tile_${System.currentTimeMillis()}_raw.mp4")
                contentResolver.openInputStream(uri)?.use { input -> raw.outputStream().use { input.copyTo(it) } }
                    ?: throw UserFacingException(R.string.err_video_unreadable)
                main.post {
                    if (Downscaler.transcodeReason(raw) != null) {
                        val dest = File(workDir, "tile_${System.currentTimeMillis()}.mp4")
                        dialog.setMessage(getString(R.string.tile_video_downscale, 0))
                        Downscaler.run(this, raw, dest, 1080,
                            onProgress = { p -> dialog.setMessage(getString(R.string.tile_video_downscale, p)) },
                            onDone = { out ->
                                raw.delete()
                                dialog.dismiss()
                                if (out != null) installTileVideo(idx, out)
                                else Toast.makeText(this, getString(R.string.error, getString(R.string.label_conversion)), Toast.LENGTH_LONG).show()
                            })
                    } else {
                        dialog.dismiss()
                        installTileVideo(idx, raw)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Kachelvideo laden fehlgeschlagen", e)
                main.post { dialog.dismiss(); Toast.makeText(this, getString(R.string.error, errorText(e, R.string.label_video)), Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun installTileVideo(idx: Int, file: File) {
        val t = mosaic.tiles.getOrNull(idx) ?: return
        releaseTileVideo(t)
        bgExecutor.execute { try { OverlayAudioRenderer.decode(file, cacheDir) } catch (e: Exception) { Log.w(TAG, "Vorab-Dekodierung", e) } }
        val total = currentTotalMs()
        val v = VideoOverlay(Overlay.newId(), file, startOffsetMs = total)
        v.addEvent(total, 1f, true)
        t.kind = de.codinix.videoeditor.overlay.Mosaic.KIND_VIDEO; t.bitmap = null; t.video = v
        t.zoom = 1f; t.offX = 0f; t.offY = 0f
        attachTileVideo(v)
        publishMosaic(); updateTileButtons()
        persistSession()
        onVideoPresenceChanged()
    }

    /** Player + GL-Ebene für ein Kachelvideo. */
    private fun attachTileVideo(v: VideoOverlay) {
        tilePlayers.remove(v.id)?.release()
        val p = newLeanPlayer()
        watchErrors(p, getString(R.string.label_tile_video))
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(v.file)))
        p.repeatMode = Player.REPEAT_MODE_ALL
        p.volume = previewVolume(v)
        p.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val rot = videoSize.unappliedRotationDegrees
                    val w = if (rot == 90 || rot == 270) videoSize.height else videoSize.width
                    val h = if (rot == 90 || rot == 270) videoSize.width else videoSize.height
                    v.videoAspect = h.toFloat() / w.toFloat()
                    publishMosaic()
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && v.durationMs <= 0) {
                    v.durationMs = p.duration.coerceAtLeast(0)
                    p.seekTo(v.sourcePositionAt(currentTotalMs()))
                }
            }
        })
        p.prepare()
        p.playWhenReady = activeRecording != null && v.playing
        tilePlayers[v.id] = p
        compositor.createVideoLayer(v.id) { surface -> main.post { tilePlayers[v.id]?.setVideoSurface(surface) } }
    }

    /** Kachelvideo entfernen: Ton bis hierher in die Historie, Player und Ebene freigeben. */
    private fun releaseTileVideo(t: de.codinix.videoeditor.overlay.Mosaic.Tile) {
        val v = t.video ?: return
        val end = currentTotalMs()
        if (v.soundOn && v.durationMs > 0 && end > v.startOffsetMs) {
            audioHistory.add(AudioTrackEntry(v.file, v.startOffsetMs, end, v.volume, v.durationMs, v.rendererTimeline()))
        }
        tilePlayers.remove(v.id)?.release()
        compositor.releaseVideoLayer(v.id)
        if (!isFileReferenced(v.file)) v.file.delete()
        t.video = null
    }

    private fun setTileVideosPlaying(playing: Boolean) {
        val total = currentTotalMs()
        tileVideos().forEach { v ->
            tilePlayers[v.id]?.let { p ->
                if (playing && v.playing) resumeAt(p, v.sourcePositionAt(total)) else p.pause()
            }
        }
    }

    /** Player sicher weiterlaufen lassen: ggf. neu vorbereiten, an die Protokollstelle springen, starten. */
    private fun resumeAt(p: ExoPlayer, positionMs: Long) {
        if (p.playbackState == Player.STATE_IDLE) p.prepare()
        if (kotlin.math.abs(p.currentPosition - positionMs) > 400) p.seekTo(positionMs)
        p.play()
    }

    private fun syncTilePlayers() {
        val total = currentTotalMs()
        tileVideos().forEach { v -> tilePlayers[v.id]?.let { if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.seekTo(v.sourcePositionAt(total)) } }
    }

    private fun resetMosaic() {
        tilePlayers.values.forEach { it.release() }; tilePlayers.clear()
        mosaic.tiles.forEach { t -> t.video?.let { compositor.releaseVideoLayer(it.id) } }
        mosaic = de.codinix.videoeditor.overlay.Mosaic(de.codinix.videoeditor.overlay.Mosaic.LAYOUT_NONE).apply {
            gapWhite = prefs.getBoolean("mosaic_gap_white", false); rainbowGaps = prefs.getBoolean("mosaic_rainbow", false)
        }
        binding.tileVideoButton.setOnClickListener {
            if (mosaic.selected >= 0 && requirePro()) { hintFileBrowser(); pickTileVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }
        }
        binding.tileVideoButton.setOnLongClickListener { if (mosaic.selected >= 0 && requirePro()) openVideoDocument(VideoTarget.TILE); true }
        binding.addVideoButton.setOnLongClickListener { openVideoDocument(VideoTarget.OVERLAY); true }
        binding.greenscreenButton.setOnLongClickListener {
            if (!greenscreenActive && !mosaicActive && activeRecording == null && requirePro()) openVideoDocument(VideoTarget.BACKGROUND); true
        }
        binding.tileSoundButton.setOnClickListener {
            mosaic.tiles.getOrNull(mosaic.selected)?.video?.let { showVolumeDialog(it) }
        }
        binding.gestureView.mosaic = mosaic
        compositor.mosaic = null
        updateTileButtons()
    }

    private fun onGreenscreenPressed() {
        if (activeRecording != null) return
        if (!greenscreenActive && !requirePro()) return
        if (mosaicActive) { Toast.makeText(this, R.string.mosaic_first_off, Toast.LENGTH_SHORT).show(); return }
        val bg = overlayStore.videoOverlay()?.takeIf { it.isBackground }
        if (bg == null) {
            hintFileBrowser()
            pickBackground.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
        } else {
            Sheet(this)
                .setTitle(R.string.greenscreen_remove_title)
                .setMessage(R.string.greenscreen_remove_msg)
                .setPositiveButton(R.string.remove) { _, _ ->
                    removeOverlay(bg.id)
                    updateOverlayButtons(null)
                    applyGreenscreenState()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    /** Kachel-Modus an/aus: Hintergrund-ID an den Renderer, Kamera-Kachel anlegen/entfernen, Knopf einfärben. */
    private fun applyGreenscreenState() {
        val on = greenscreenActive
        setToolActive(binding.greenscreenButton, on)
        compositor.backgroundOverlayId = if (on) overlayStore.videoOverlay()!!.id else 0L
        if (on && overlayStore.cameraOverlay() == null) {
            overlayStore.add(de.codinix.videoeditor.overlay.CameraOverlay(Overlay.newId()))
            overlayStore.selectedId = null
            // Kachel-Modus ist für Reaktionen gedacht: automatisch Frontkamera
            if (lensFacing != CameraSelector.LENS_FACING_FRONT && activeRecording == null) {
                lensFacing = CameraSelector.LENS_FACING_FRONT
                bindCamera()
            }
            showTip(getString(R.string.greenscreen_on), 6000, gesture = false)
        }
        if (!on) overlayStore.cameraOverlay()?.let { overlayStore.remove(it.id) }
        binding.gestureView.invalidate()
        updateOverlayButtons(overlayStore.selected())
    }

    private fun updateOverlayButtons(sel: Overlay?) {
        if (mosaicActive && mosaic.selected >= 0) return   // Kachel hat Vorrang, siehe updateTileButtons
        binding.removeOverlayButton.visibility = if (sel != null) android.view.View.VISIBLE else android.view.View.GONE
        binding.editTextButton.visibility = if (sel is TextOverlay) android.view.View.VISIBLE else android.view.View.GONE
        val cam = (sel as? de.codinix.videoeditor.overlay.CameraOverlay) ?: overlayStore.cameraOverlay()
        binding.shapeButton.visibility = if (cam != null) android.view.View.VISIBLE else android.view.View.GONE
        binding.borderButton.visibility = if (cam != null) android.view.View.VISIBLE else android.view.View.GONE
        cam?.let { binding.borderButton.alpha = if (it.border) 1f else 0.5f }
        // Die Kachel selbst hat kein X – sie geht nur mit dem Hintergrund
        if (cam != null) binding.removeOverlayButton.visibility = android.view.View.GONE
        // Hintergrundvideo ist nicht anwählbar – sein Lautstärke-Knopf ist immer sichtbar
        val video = (sel as? VideoOverlay) ?: overlayStore.videoOverlay()?.takeIf { it.isBackground }
        binding.soundButton.visibility = if (video != null) android.view.View.VISIBLE else android.view.View.GONE
        video?.let {
            binding.soundButton.setImageResource(if (it.soundOn) R.drawable.ic_overlay_volume else R.drawable.ic_overlay_volume_off)
            binding.soundButton.contentDescription = getString(if (it.soundOn) R.string.sound_on else R.string.sound_off)
        }
    }

    private fun removeOverlay(id: Long) {
        val o = overlayStore.items.firstOrNull { it.id == id }
        if (o is VideoOverlay) {
            val end = currentTotalMs()
            if (o.soundOn && o.durationMs > 0 && end > o.startOffsetMs) {
                audioHistory.add(AudioTrackEntry(o.file, o.startOffsetMs, end, o.volume, o.durationMs, o.rendererTimeline()))
            }
        }
        overlayStore.remove(id)
        if (o is VideoOverlay) {
            overlayPlayer?.release(); overlayPlayer = null
            compositor.releaseVideoLayer(o.id)
            if (!isFileReferenced(o.file)) o.file.delete()
        }
        persistSession()
    }

    private fun clearOverlays() {
        val hadBg = greenscreenActive
        overlayStore.items.map { it.id }.forEach { removeOverlay(it) }
        overlayStore.clear()
        if (hadBg) { compositor.backgroundOverlayId = 0L
            setToolActive(binding.greenscreenButton, false) }
        updateOverlayButtons(null)
    }

    private fun addVideoOverlay(uri: Uri, asBackground: Boolean = false) {
        if (asBackground && mosaicActive) { Toast.makeText(this, R.string.mosaic_first_off, Toast.LENGTH_SHORT).show(); return }
        if (overlayStore.videoOverlay() != null) {
            Toast.makeText(this, if (asBackground) R.string.greenscreen_conflict else R.string.only_one_video, Toast.LENGTH_LONG).show(); return
        }
        Toast.makeText(this, R.string.video_copying, Toast.LENGTH_SHORT).show()
        val raw = File(workDir, "overlay_video_${System.currentTimeMillis()}_raw.mp4")
        bgExecutor.execute {
            try {
                contentResolver.openInputStream(uri)?.use { input -> raw.outputStream().use { input.copyTo(it) } }
                    ?: throw UserFacingException(R.string.err_video_unreadable)
                val reason = Downscaler.transcodeReason(raw)
                main.post {
                    if (reason != null) {
                        // Nicht H.264/1080p/30fps/SDR: einmalig umwandeln, sonst kann der Decoder neben der Kamera streiken
                        val dest = File(workDir, "overlay_video_${System.currentTimeMillis()}.mp4")
                        val dialog: AlertDialog = MaterialAlertDialogBuilder(this).setTitle(R.string.add_video)
                            .setMessage(getString(R.string.video_transcode, reason, 0)).setCancelable(false).show()
                        Downscaler.run(this, raw, dest, 1080,
                            onProgress = { p -> dialog.setMessage(getString(R.string.video_transcode, reason, p)) },
                            onDone = { out ->
                                raw.delete(); dialog.dismiss()
                                if (out != null) installVideoOverlay(out, asBackground)
                                else Toast.makeText(this, getString(R.string.error, getString(R.string.label_conversion)), Toast.LENGTH_LONG).show()
                            })
                    } else installVideoOverlay(raw, asBackground)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Video-Overlay fehlgeschlagen", e)
                raw.delete()
                main.post { Toast.makeText(this, getString(R.string.error, errorText(e, R.string.label_video)), Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun installVideoOverlay(dest: File, asBackground: Boolean) {
        run {
            run {
                run {
                    // Einfügezeitpunkt = fertige Segmente + bereits laufende Aufnahme
                    val total = segments.sumOf { it.durationMs } + liveDurationMs
                    // Ton im Hintergrund vorab dekodieren, damit Review und Export nicht warten müssen
                    bgExecutor.execute { try { OverlayAudioRenderer.decode(dest, cacheDir) } catch (e: Exception) { Log.w(TAG, "Vorab-Dekodierung", e) } }
                    val overlay = VideoOverlay(Overlay.newId(), dest, startOffsetMs = total)
                    overlay.isBackground = asBackground
                    overlay.addEvent(total, 1f, true)
                    overlayStore.add(overlay)
                    attachVideoOverlay(overlay)
                    onVideoPresenceChanged()
                    if (asBackground) {
                        overlayStore.selectedId = null
                        updateOverlayButtons(null)
                        applyGreenscreenState()
                    } else {
                        updateOverlayButtons(overlay)
                        Toast.makeText(this, R.string.overlay_hint, Toast.LENGTH_SHORT).show()
                    }
                    binding.gestureView.invalidate()
                    persistSession()
                }
            }
        }
    }

    /**
     * Player mit kleinem Puffer. Der Standard puffert bis zu 50 s Material im Speicher –
     * bei 4K über 100 MB pro Player. Mit mehreren Playern und dem Export daneben
     * führt das zu OutOfMemory. Lokale Dateien brauchen keinen großen Puffer.
     */
    /** Fehler eines Video-Players als Meldung zeigen statt still stehen zu bleiben. */
    /** Localised text for an error toast; see [ErrorText]. */
    private fun errorText(e: Throwable, @androidx.annotation.StringRes fallback: Int): String =
        ErrorText.of(e, getString(fallback)) { id, args -> getString(id, *args) }

    private fun watchErrors(p: ExoPlayer, what: String) {
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                Log.e(TAG, "$what: ${error.errorCodeName} ${error.message}", error)
                Toast.makeText(this@MainActivity, getString(R.string.player_error, what, error.errorCodeName), Toast.LENGTH_LONG).show()
            }
        })
    }

    private fun newLeanPlayer(): ExoPlayer {
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(1500, 4000, 500, 1000)
            .setTargetBufferBytes(6 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        return ExoPlayer.Builder(this).setLoadControl(loadControl).build()
    }

    /** Player anlegen und in die GL-Textur des Overlays rendern lassen. */
    private fun attachVideoOverlay(overlay: VideoOverlay) {
        overlayPlayer?.release()
        val p = newLeanPlayer()
        watchErrors(p, getString(R.string.label_overlay_video))
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(overlay.file)))
        p.repeatMode = Player.REPEAT_MODE_ALL
        p.volume = previewVolume(overlay)  // Nur mit Kopfhörern hörbar, sonst Mikrofon-Übersprechen
        p.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val rot = videoSize.unappliedRotationDegrees
                    val w = if (rot == 90 || rot == 270) videoSize.height else videoSize.width
                    val h = if (rot == 90 || rot == 270) videoSize.width else videoSize.height
                    overlay.videoAspect = h.toFloat() / w.toFloat()
                    overlayStore.publish()
                    binding.gestureView.invalidate()
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && overlay.durationMs <= 0) {
                    overlay.durationMs = p.duration.coerceAtLeast(0)
                    syncOverlayPlayer()
                }
            }
        })
        p.prepare()
        p.playWhenReady = activeRecording != null
        overlayPlayer = p
        compositor.createVideoLayer(overlay.id) { surface -> main.post { overlayPlayer?.setVideoSurface(surface) } }
    }

    /** Vorschau-Lautstärke: nur wenn bewusst eingeschaltet, sonst nähme das Mikrofon den Lautsprecher auf. */
    private fun previewVolume(o: VideoOverlay): Float =
        if (previewSoundOn) Loudness.gain(o.volume).coerceIn(0f, 1f) else 0f

    private fun showMicDialog() {
        showSliderDialog(R.string.mic_volume_title, R.string.mic_hint, (micGain * 100).toInt()) { v ->
            micGain = v / 100f
        }
    }

    /** Einfacher Prozent-Regler 0–200 in einem Dialog. */
    private fun showSliderDialog(titleRes: Int, hintRes: Int, initial: Int, onChange: (Int) -> Unit) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val label = android.widget.TextView(this).apply {
            textSize = 18f
            text = getString(R.string.volume_percent, initial)
            gravity = android.view.Gravity.CENTER
        }
        val seek = android.widget.SeekBar(this).apply {
            max = 200
            progress = initial
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar, value: Int, fromUser: Boolean) {
                    label.text = getString(R.string.volume_percent, value)
                    onChange(value)
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
            })
        }
        val hint = android.widget.TextView(this).apply {
            textSize = 13f
            text = getString(hintRes)
            setPadding(0, pad / 2, 0, 0)
        }
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
            addView(label); addView(seek); addView(hint)
        }
        Sheet(this)
            .setTitle(titleRes)
            .setView(box)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    /** Kachel-Modus: Hintergrundvideo und Mikrofon in einem Dialog, klar beschriftet. */
    // ---------------------------------------------------------------- Hintergrundmusik

    /** Mithör-Lautstärke der Musik: nur mit eingeschaltetem Vorschau-Ton (Kopfhörer), sonst nähme das Mikrofon den Lautsprecher auf. */
    private fun musicPreviewVolume(m: MusicLoop): Float =
        if (previewSoundOn && m.playing) Loudness.gain(m.volume).coerceIn(0f, 1f) else 0f

    /**
     * Musik setzen oder entfernen. [record]: läuft die Aufnahme schon, bleibt die bisherige Musik als
     * Historienspur (bis jetzt) erhalten und die neue beginnt ab jetzt – wie beim Tausch eines Video-Overlays.
     */
    private fun setMusic(loop: MusicLoop?, record: Boolean = true) {
        val now = currentTotalMs()
        musicLoop?.let { old ->
            if (record && now > old.startOffsetMs && old.soundOn)
                audioHistory.add(AudioTrackEntry(old.file, old.startOffsetMs, now, old.volume, old.durationMs, old.rendererTimeline()))
        }
        musicPlayer?.release(); musicPlayer = null
        musicLoop = loop
        if (loop != null) {
            if (record) loop.startOffsetMs = now
            val p = newLeanPlayer()
            watchErrors(p, getString(R.string.music_title))
            p.setMediaItem(MediaItem.fromUri(Uri.fromFile(loop.file)))
            p.repeatMode = Player.REPEAT_MODE_ALL
            p.volume = musicPreviewVolume(loop)
            p.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY && loop.durationMs <= 0) loop.durationMs = p.duration.coerceAtLeast(0)
                }
            })
            p.prepare()
            if (activeRecording != null && loop.playing) p.play()
            musicPlayer = p
        }
        updateMusicButton()
        persistSession()
    }

    /** Neue Aufnahme: voreingestellte Musik automatisch anlegen (Einstellungen → Hintergrundmusik). */
    private fun ensureDefaultMusic() {
        if (musicLoop != null || !prefs.getBoolean("music_auto", false)) return
        val t = MusicLibrary.track(prefs.getString("music_track", null)) ?: return
        if (!t.free && !isPro) return
        if (!MusicLibrary.isCached(this, t)) { Toast.makeText(this, R.string.music_not_ready, Toast.LENGTH_SHORT).show(); bgExecutor.execute { MusicLibrary.download(this, t) }; return }
        setMusic(MusicLoop(t.id, t.title, MusicLibrary.file(this, t), t.durationMs, 0L, prefs.getInt("music_volume", 25) / 100f), record = false)
        if (!previewSoundOn) Toast.makeText(this, R.string.music_monitor_hint, Toast.LENGTH_LONG).show()
    }

    private fun updateMusicButton() {
        val on = musicLoop?.soundOn == true
        setToolActive(binding.musicButton, on)
        binding.musicButton.contentDescription = getString(R.string.tool_music)
    }

    /** Musik-Blatt: Titel aus der Bibliothek (3 frei, Rest Pro), Lautstärke (live gilt ab jetzt), Aus. */
    private fun showMusicSheet() {
        val sec = Sections(this)
        val lib = MusicLibrary.tracks
        val current = musicLoop
        sec.section(getString(R.string.music_title))
        if (lib.isEmpty()) {
            sec.note(getString(if (MusicLibrary.lastError != null) R.string.music_library_error else R.string.music_library_loading))
            bgExecutor.execute { if (MusicLibrary.refreshIndex(this)) main.post { showMusicSheet() } }
        }
        val names = listOf(getString(R.string.music_none)) + lib.map { it.title }
        val lockedIdx = if (isPro) emptySet() else lib.mapIndexedNotNull { i, t -> if (t.free) null else i + 1 }.toSet()
        val selected = if (current == null) 0 else (lib.indexOfFirst { it.id == current.trackId } + 1).coerceAtLeast(0)
        var dialog: com.google.android.material.bottomsheet.BottomSheetDialog? = null
        sec.choice(getString(R.string.music_track), names, selected, locked = lockedIdx, onLocked = { showProSheet() }) { pos ->
            if (pos == 0) { setMusic(null); dialog?.dismiss(); return@choice }
            val t = lib[pos - 1]
            if (current?.trackId == t.id) return@choice
            val vol = current?.volume ?: (prefs.getInt("music_volume", 25) / 100f)
            fun apply() {
                setMusic(MusicLoop(t.id, t.title, MusicLibrary.file(this, t), t.durationMs, currentTotalMs(), vol))
                if (!previewSoundOn) Toast.makeText(this, R.string.music_monitor_hint, Toast.LENGTH_LONG).show()
                dialog?.dismiss(); showMusicSheet()
            }
            if (MusicLibrary.isCached(this, t)) apply() else {
                val wait = MaterialAlertDialogBuilder(this).setTitle(R.string.music_title).setMessage(getString(R.string.music_downloading, 0)).setCancelable(false).show()
                bgExecutor.execute {
                    val ok = MusicLibrary.download(this, t) { p -> main.post { wait.setMessage(getString(R.string.music_downloading, p)) } }
                    main.post { wait.dismiss(); if (ok) apply() else Toast.makeText(this, R.string.music_library_error, Toast.LENGTH_LONG).show() }
                }
            }
        }
        if (current != null) {
            sec.slider(getString(R.string.music_volume), (current.volume * 100).toInt(), max = 200, onChange = { v ->
                current.volume = v / 100f
                if (activeRecording != null) current.addEvent(currentTotalMs(), current.volume, current.playing)
                else if (current.events.isNotEmpty()) {
                    val end = currentTotalMs()
                    if (current.events.last().atMs >= end) current.events[current.events.lastIndex] = current.events.last().copy(gain = current.volume)
                    else current.addEvent(end, current.volume, current.playing)
                }
                musicPlayer?.volume = musicPreviewVolume(current)
            }, onRelease = { updateMusicButton(); persistSession() })
            sec.note(getString(if (activeRecording != null) R.string.music_live_hint else R.string.music_later_hint))
        }
        sec.switch(getString(R.string.preview_sound), previewSoundOn, sub = getString(R.string.music_monitor_hint)) { on -> if (on != previewSoundOn) binding.previewSoundButton.performClick() }
        dialog = Sheet(this).setTitle(R.string.music_title).setSections(sec).show()
    }

    private fun showTileVolumeDialog(bg: VideoOverlay) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        fun section(title: String, initial: Int, onChange: (Int) -> Unit): List<android.view.View> {
            val label = android.widget.TextView(this).apply {
                textSize = 15f; text = "$title: " + getString(R.string.volume_percent, initial); setPadding(0, pad / 2, 0, 0)
            }
            val seek = android.widget.SeekBar(this).apply {
                max = 200; progress = initial
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: android.widget.SeekBar, v: Int, fromUser: Boolean) {
                        label.text = "$title: " + getString(R.string.volume_percent, v); onChange(v)
                    }
                    override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}
                    override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
                })
            }
            return listOf(label, seek)
        }
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            section(getString(R.string.tile_bg_volume), (bg.volume * 100).toInt()) { v ->
                bg.volume = v / 100f
                if (activeRecording != null) bg.addEvent(currentTotalMs(), bg.volume, bg.playing)
                else if (bg.events.isNotEmpty()) {
                    val end = currentTotalMs()
                    if (bg.events.last().atMs >= end) bg.events[bg.events.lastIndex] = bg.events.last().copy(gain = bg.volume)
                    else bg.addEvent(end, bg.volume, bg.playing)
                }
                overlayPlayer?.volume = previewVolume(bg)
                updateOverlayButtons(overlayStore.selected())
            }.forEach { addView(it) }
            section(getString(R.string.tile_mic_volume), (micGain * 100).toInt()) { v -> micGain = v / 100f }.forEach { addView(it) }
            addView(android.widget.TextView(this@MainActivity).apply {
                textSize = 12f; text = getString(R.string.tile_volume_hint); setPadding(0, pad / 2, 0, 0)
            })
        }
        Sheet(this)
            .setTitle(R.string.tile_volume_title)
            .setView(box)
            .setPositiveButton(R.string.ok) { _, _ -> persistSession() }
            .setOnDismissListener { persistSession() }
            .show()
    }

    private fun showVolumeDialog(o: VideoOverlay) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val label = android.widget.TextView(this).apply {
            textSize = 18f
            text = getString(R.string.volume_percent, (o.volume * 100).toInt())
            gravity = android.view.Gravity.CENTER
        }
        val seek = android.widget.SeekBar(this).apply {
            max = 200
            progress = (o.volume * 100).toInt()
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar, value: Int, fromUser: Boolean) {
                    o.volume = value / 100f
                    if (activeRecording != null) {
                        // Live: gilt ab jetzt
                        o.addEvent(currentTotalMs(), o.volume, o.playing)
                    } else if (o.events.isNotEmpty()) {
                        // Zwischen Segmenten: gilt ab dem Ende der Aufnahme (vorheriges bleibt)
                        val end = currentTotalMs()
                        if (o.events.last().atMs >= end) o.events[o.events.lastIndex] = o.events.last().copy(gain = o.volume)
                        else o.addEvent(end, o.volume, o.playing)
                    }
                    label.text = getString(R.string.volume_percent, value)
                    overlayPlayer?.volume = previewVolume(o)
                    tilePlayers[o.id]?.volume = previewVolume(o)
                    updateOverlayButtons(o)
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
            })
        }
        val hint = android.widget.TextView(this).apply {
            textSize = 13f
            text = getString(R.string.volume_hint)
            setPadding(0, pad / 2, 0, 0)
        }
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
            addView(label); addView(seek); addView(hint)
        }
        Sheet(this)
            .setTitle(R.string.overlay_volume_title)
            .setView(box)
            .setPositiveButton(R.string.ok) { _, _ -> persistSession() }
            .setOnDismissListener { persistSession() }
            .show()
    }

    /** Position des Overlay-Videos an die Gesamtlänge der Aufnahme angleichen. */
    /**
     * @param afterDelete true, wenn gerade ein Segment gelöscht wurde: liegt der Einfügezeitpunkt
     * jetzt hinter dem Ende der Aufnahme, wird er auf das Ende gezogen. In allen anderen Fällen
     * bleibt der Einfügezeitpunkt unangetastet.
     */
    private fun syncOverlayPlayer(afterDelete: Boolean = false) {
        val o = overlayStore.videoOverlay() ?: return
        val p = overlayPlayer ?: return
        val total = segments.sumOf { it.durationMs } + liveDurationMs
        if (afterDelete) {
            o.trimEvents(total)
            if (total < o.startOffsetMs) {
                o.startOffsetMs = total
                o.events.clear(); o.addEvent(total, o.volume, true)
            }
        }
        p.seekTo(o.sourcePositionAt(total))
    }

    /** Play/Pause des Overlay-Videos während der Aufnahme – als Protokolleintrag. */
    /** Tipp auf ein Video: nur dieses Video umschalten, Symbol in seiner Mitte einblenden. */
    private fun onVideoTapped(vo: VideoOverlay?, tileIdx: Int, background: Boolean) {
        val video: VideoOverlay = vo ?: (if (tileIdx >= 0) mosaic.tiles.getOrNull(tileIdx)?.video else null)
            ?: (if (background) overlayStore.videoOverlay()?.takeIf { it.isBackground } else null) ?: return
        val now = currentTotalMs()
        val playing = !video.playing
        video.addEvent(now, video.volume, playing)
        val player = if (vo != null || background) overlayPlayer else tilePlayers[video.id]
        if (activeRecording != null) { if (playing) player?.play() else player?.pause() }
        val rect = binding.gestureView.rectOf(if (background) null else vo, if (vo == null && !background) tileIdx else -1)
        binding.gestureView.showPlayIcon(rect, playing)
        persistSession()
        refreshUi()
    }

    private fun toggleOverlayPlayPause() {
        val now = currentTotalMs()
        val o = overlayStore.videoOverlay()
        val current = o?.playing ?: tileVideos().firstOrNull()?.playing ?: return
        val playing = !current
        o?.let { it.addEvent(now, it.volume, playing); if (playing) overlayPlayer?.play() else overlayPlayer?.pause() }
        tileVideos().forEach { v -> v.addEvent(now, v.volume, playing); tilePlayers[v.id]?.let { if (playing) it.play() else it.pause() } }
        refreshUi()
    }

    /**
     * Lädt ein Bild mit korrekt angewendeter EXIF-Drehung als Software-Bitmap (für OpenGL nötig),
     * auf maxEdge Pixel Kantenlänge begrenzt.
     */
    private fun loadBitmap(uri: Uri, maxEdge: Int): android.graphics.Bitmap {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = android.graphics.ImageDecoder.createSource(contentResolver, uri)
            return android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                var sample = 1
                while (maxOf(info.size.width, info.size.height) / sample > maxEdge) sample *= 2
                decoder.setTargetSampleSize(sample)
                decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
        // Android 8: BitmapFactory + manuelle EXIF-Drehung
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxEdge) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
        }
        val raw = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: throw UserFacingException(R.string.err_image_unreadable)
        val orientation = contentResolver.openInputStream(uri)?.use {
            androidx.exifinterface.media.ExifInterface(it)
                .getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                    androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL)
        } ?: androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL
        val m = android.graphics.Matrix()
        when (orientation) {
            androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            else -> return raw
        }
        return android.graphics.Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
    }

    // ---------------------------------------------------------------- Untertitel

    private val captionLanguages by lazy { listOf(
        null to getString(R.string.captions_auto), "de" to "Deutsch", "en" to "English", "tr" to "Türkçe",
        "fr" to "Français", "es" to "Español", "it" to "Italiano", "ru" to "Русский", "ar" to "العربية", "pl" to "Polski"
    ) }

    /** Sprachmodell einmalig im Hintergrund laden, damit die erste Erkennung nicht warten muss. */
    private fun prefetchCaptionModel() {
        val model = captionModel
        if (modelManager.isAvailable(model)) return
        Toast.makeText(this, getString(R.string.captions_prefetch, model.approxMb), Toast.LENGTH_LONG).show()
        whisperExecutor.execute {
            try {
                modelManager.download(model) { }
                main.post { Toast.makeText(this, R.string.captions_prefetch_done, Toast.LENGTH_SHORT).show() }
            } catch (e: Exception) {
                Log.w(TAG, "Modell-Vorabladen fehlgeschlagen", e)
            }
        }
    }

    private fun showCaptionsDialog() {
        if (transcribing) return
        val dp = resources.displayMetrics.density; val pad = (16 * dp).toInt()
        val sec = Sections(this)

        // Erkennung
        var langIdx = captionLanguages.indexOfFirst { it.first == prefs.getString("captions_lang", null) }.coerceAtLeast(0)
        var modelIdx = captionModelIndex()
        val models = de.codinix.videoeditor.whisper.ModelManager.Model.values()
        sec.section(getString(R.string.captions_title))
        sec.choice(getString(R.string.captions_language), captionLanguages.map { it.second }, langIdx) { langIdx = it }
        sec.choice(getString(R.string.captions_model),
            models.mapIndexed { i, it -> resources.getStringArray(R.array.model_labels)[i] + if (modelManager.isAvailable(it)) "" else " · ${it.approxMb} MB" },
            modelIdx, locked = if (isPro) emptySet() else setOf(1, 2), onLocked = { showProSheet() }) { modelIdx = it }
        sec.switch(getString(R.string.captions_always), prefs.getBoolean("captions_auto", false)) { on -> prefs.edit().putBoolean("captions_auto", on).apply() }

        // Stil
        sec.section(getString(R.string.captions_template))
        val cardW = (150 * dp).toInt(); val cardH = (84 * dp).toInt()
        val cardRow = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
        fun renderCards() {
            cardRow.removeAllViews()
            resources.getStringArray(R.array.caption_templates).forEachIndexed { idx, name ->
                val img = android.widget.ImageView(this).apply {
                    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                    setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
                    setImageBitmap(de.codinix.videoeditor.whisper.CaptionStyle.preview(idx, captionSettings.accentColor, 720, 720, getString(R.string.caption_preview_words)))
                }
                val label = android.widget.TextView(this).apply { text = name; textSize = 11f; gravity = android.view.Gravity.CENTER; setTextColor(0xFFFFFFFF.toInt()); setPadding(0, 0, 0, pad / 3) }
                val lockedTpl = !isPro && idx >= 3
                if (lockedTpl) label.text = "👑 " + name
                val card = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(cardW, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(pad / 4, 0, pad / 4, 0) }
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 10 * dp; setColor(0xFF1C1D26.toInt())
                        setStroke((2.5f * dp).toInt(), if (idx == captionSettings.template) captionSettings.accentColor else 0x00000000)
                    }
                    if (lockedTpl) alpha = 0.5f
                    addView(img, android.widget.LinearLayout.LayoutParams(cardW, cardH)); addView(label)
                    setOnClickListener {
                        if (lockedTpl) { showProSheet(); return@setOnClickListener }
                        captionSettings.template = idx
                        binding.review.captionView.settings = captionSettings
                        saveDefaultCaptionSettings(); persistSession(); renderCards()
                    }
                }
                cardRow.addView(card)
            }
        }
        renderCards()
        sec.custom(android.widget.HorizontalScrollView(this).apply { addView(cardRow); isHorizontalScrollBarEnabled = false; setPadding(0, pad / 2, 0, pad / 2) })
        val accentRow = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; setPadding(0, pad / 2, 0, pad / 2) }
        de.codinix.videoeditor.whisper.CaptionStyle.ACCENT_COLORS.forEach { c ->
            val size = (30 * dp).toInt()
            accentRow.addView(android.view.View(this).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(size, size).apply { setMargins(pad / 4, 0, pad / 4, 0) }
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(c)
                    setStroke((if (c == captionSettings.accentColor) 4 else 1) * dp.toInt().coerceAtLeast(1), 0xFFFFFFFF.toInt())
                }
                setOnClickListener {
                    captionSettings.accentColor = c
                    binding.review.captionView.settings = captionSettings
                    saveDefaultCaptionSettings(); persistSession(); renderCards()
                    for (i in 0 until accentRow.childCount) {
                        (accentRow.getChildAt(i).background as android.graphics.drawable.GradientDrawable)
                            .setStroke((if (de.codinix.videoeditor.whisper.CaptionStyle.ACCENT_COLORS[i] == c) 4 else 1) * dp.toInt().coerceAtLeast(1), 0xFFFFFFFF.toInt())
                    }
                }
            })
        }
        sec.custom(android.widget.HorizontalScrollView(this).apply { addView(accentRow); isHorizontalScrollBarEnabled = false })
        sec.switch(getString(R.string.captions_emojis), captionSettings.emojis && isPro, locked = !isPro, onLocked = { showProSheet() }) { on ->
            captionSettings.emojis = on; binding.review.captionView.settings = captionSettings; saveDefaultCaptionSettings(); persistSession()
        }
        sec.note(getString(R.string.captions_export_note))

        lateinit var dlg: android.app.Dialog
        if (captions.isNotEmpty()) {
            sec.section(null)
            sec.button(getString(R.string.captions_edit)) { dlg.dismiss(); showCaptionEditor(-1) }
            sec.button(getString(R.string.captions_remove), destructive = true) { captions.clear(); refreshCaptionUi(); persistSession(); dlg.dismiss() }
        }
        dlg = Sheet(this)
            .setTitle(R.string.captions)
            .setTall(true, selfScrolling = false)
            .setSections(sec)
            .setPositiveButton(if (captions.isEmpty()) R.string.captions_generate else R.string.captions_regenerate) { _, _ ->
                val lang = captionLanguages[langIdx].first
                prefs.edit().putString("captions_lang", lang).putInt("captions_model", modelIdx).apply()
                startTranscription(lang)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Untertitel-Editor: Liste aller Blöcke mit Zeit, Textfeld, Verschiebe-Pfeilen und Löschen.
     * Antippen der Zeit springt in der Review zum Block. [focusIdx] wird beim Öffnen fokussiert.
     */
    private fun showCaptionEditor(focusIdx: Int) {
        if (captions.isEmpty()) return
        player?.pause()
        val dp = resources.displayMetrics.density
        val pad = (10 * dp).toInt()
        val list = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(pad, 0, pad, 0) }
        val working = captions.toMutableList()
        var focusView: android.view.View? = null

        fun t(ms: Long) = "%d:%02d.%d".format(ms / 60000, (ms / 1000) % 60, (ms % 1000) / 100)

        fun rebuild() {
            list.removeAllViews()
            working.forEachIndexed { idx, c ->
                val row = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding(0, pad / 2, 0, pad / 2)
                }
                fun smallBtn(label: String, onClick: () -> Unit) = android.widget.Button(this, null, android.R.attr.borderlessButtonStyle).apply {
                    text = label; textSize = 13f; minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
                    setPadding(pad, pad / 2, pad, pad / 2)
                    setOnClickListener { onClick() }
                }
                fun seekTo(ms: Long) { player?.let { p ->
                    var rest = ms; var item = 0
                    for (seg in segments) { if (rest < seg.durationMs) break; rest -= seg.durationMs; item++ }
                    p.seekTo(item.coerceAtMost(segments.lastIndex), rest); p.play()
                } }
                // Zeile 1: Anfang ◀ ▶ | Ende ◀ ▶ | 🗑
                val head = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
                val segNo = run { var acc = 0L; var n = 1; for (seg in segments) { if (c.startMs < acc + seg.durationMs) break; acc += seg.durationMs; n++ }; n }
                val startLabel = android.widget.TextView(this).apply {
                    text = getString(R.string.seg_label, segNo) + " · " + getString(R.string.start_label, t(c.startMs)); textSize = 12f; alpha = 0.85f
                    setOnClickListener { seekTo(c.startMs) }
                }
                val endLabel = android.widget.TextView(this).apply {
                    text = getString(R.string.end_label, t(c.endMs)); textSize = 12f; alpha = 0.85f
                    setOnClickListener { seekTo((c.endMs - 1500).coerceAtLeast(c.startMs)) }
                }
                head.addView(startLabel, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                head.addView(smallBtn("◀") { shiftStart(working, idx, -250); rebuild() })
                head.addView(smallBtn("▶") { shiftStart(working, idx, +250); rebuild() })
                head.addView(endLabel, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                head.addView(smallBtn("◀") { shiftEnd(working, idx, -250); rebuild() })
                head.addView(smallBtn("▶") { shiftEnd(working, idx, +250); rebuild() })
                head.addView(smallBtn("🗑") { working.removeAt(idx); rebuild() })
                val edit = android.widget.EditText(this).apply {
                    setText(c.text)
                    textSize = 15f
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                    imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_ENTER_ACTION
                    addTextChangedListener(object : android.text.TextWatcher {
                        override fun afterTextChanged(t: android.text.Editable?) {
                            val newText = t?.toString()?.trim() ?: return
                            if (idx < working.size && working[idx].text != newText) working[idx] = retext(working[idx], newText)
                        }
                        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    })
                }
                if (idx == focusIdx) focusView = edit
                row.addView(head); row.addView(edit)
                list.addView(row)
            }
        }
        rebuild()
        val scroll = android.widget.ScrollView(this).apply { addView(list) }
        val dlg = Sheet(this)
            .setTitle(R.string.captions_edit_title)
            .setView(scroll)
            .setPositiveButton(R.string.ok) { _, _ ->
                captions.clear(); captions.addAll(working.sortedBy { it.startMs })
                refreshCaptionUi()
                persistSession()
                if (inReview) player?.play()
            }
            .setNegativeButton(R.string.cancel) { _, _ -> if (inReview) player?.play() }
            .setOnCancelListener { if (inReview) player?.play() }
            .create()
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dlg.show()
        focusView?.let { v -> v.requestFocus(); scroll.post { scroll.smoothScrollTo(0, (v.parent as android.view.View).top) } }
    }

    /**
     * Nur den ANFANG eines Blocks verschieben, das Ende bleibt. Nach vorn: der vorherige Block
     * wird gekürzt, damit nichts überlappt. Nach hinten: mindestens 0,3 s Anzeige bleiben.
     * Wörter werden proportional in die neue Dauer eingepasst.
     */
    private fun shiftStart(list: MutableList<de.codinix.videoeditor.whisper.Caption>, idx: Int, deltaMs: Long) {
        val c = list[idx]
        var newStart = (c.startMs + deltaMs).coerceAtLeast(0)
        if (newStart > c.endMs - 300) newStart = c.endMs - 300
        if (newStart == c.startMs) return
        val oldDur = (c.endMs - c.startMs).coerceAtLeast(1)
        val newDur = c.endMs - newStart
        val words = c.words.map { w ->
            val rs = (w.startMs - c.startMs).toDouble() / oldDur
            val re = (w.endMs - c.startMs).toDouble() / oldDur
            w.copy(startMs = newStart + (rs * newDur).toLong(), endMs = newStart + (re * newDur).toLong())
        }
        list[idx] = c.copy(startMs = newStart, words = words)
        if (deltaMs < 0 && idx > 0) {
            val prev = list[idx - 1]
            if (prev.endMs > newStart - 40) {
                val prevEnd = maxOf(newStart - 40, prev.startMs + 300)
                list[idx - 1] = prev.copy(endMs = prevEnd, words = prev.words.map { w -> w.copy(endMs = minOf(w.endMs, prevEnd)) })
            }
        }
    }

    /** Neuer Text: bei gleicher Wortzahl Zeiten behalten, sonst gleichmäßig über die Dauer verteilen. */
    private fun retext(c: de.codinix.videoeditor.whisper.Caption, text: String): de.codinix.videoeditor.whisper.Caption {
        val parts = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (parts.isEmpty()) return c.copy(text = text, words = emptyList())
        val words = if (parts.size == c.words.size) {
            c.words.mapIndexed { i, w -> w.copy(text = parts[i]) }
        } else {
            val dur = (c.endMs - c.startMs).coerceAtLeast(parts.size * 120L)
            val per = dur / parts.size
            parts.mapIndexed { i, w -> de.codinix.videoeditor.whisper.Word(c.startMs + i * per, c.startMs + (i + 1) * per - 20, w) }
        }
        return c.copy(text = parts.joinToString(" "), words = words)
    }

    /**
     * Nur das ENDE verschieben, Anfang bleibt. Nach hinten: der nächste Block beginnt später,
     * damit nichts überlappt. Nach vorn: mindestens 0,3 s Anzeige bleiben.
     */
    private fun shiftEnd(list: MutableList<de.codinix.videoeditor.whisper.Caption>, idx: Int, deltaMs: Long) {
        val c = list[idx]
        var newEnd = c.endMs + deltaMs
        if (newEnd < c.startMs + 300) newEnd = c.startMs + 300
        if (newEnd == c.endMs) return
        val oldDur = (c.endMs - c.startMs).coerceAtLeast(1)
        val newDur = newEnd - c.startMs
        val words = c.words.map { w ->
            val rs = (w.startMs - c.startMs).toDouble() / oldDur
            val re = (w.endMs - c.startMs).toDouble() / oldDur
            w.copy(startMs = c.startMs + (rs * newDur).toLong(), endMs = c.startMs + (re * newDur).toLong())
        }
        list[idx] = c.copy(endMs = newEnd, words = words)
        if (deltaMs > 0 && idx + 1 < list.size) {
            val next = list[idx + 1]
            if (next.startMs < newEnd + 40) {
                val nextStart = minOf(newEnd + 40, next.endMs - 300)
                val nd = (next.endMs - nextStart).coerceAtLeast(1); val od = (next.endMs - next.startMs).coerceAtLeast(1)
                list[idx + 1] = next.copy(startMs = nextStart, words = next.words.map { w ->
                    val rs = (w.startMs - next.startMs).toDouble() / od; val re = (w.endMs - next.startMs).toDouble() / od
                    w.copy(startMs = nextStart + (rs * nd).toLong(), endMs = nextStart + (re * nd).toLong())
                })
            }
        }
    }

    private fun startTranscription(language: String?) {
        if (transcribing || segments.isEmpty()) return
        transcribing = true
        val model = captionModel
        val dialog: AlertDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.captions_title)
            .setMessage(getString(R.string.captions_preparing, 0))
            .setCancelable(false)
            .show()
        player?.pause()
        val segs = segments.map { Triple(it.file, it.inMs, it.durationMs) }
        whisperExecutor.execute {
            var engine: de.codinix.videoeditor.whisper.WhisperEngine? = null
            try {
                if (!modelManager.isAvailable(model)) {
                    modelManager.download(model) { p ->
                        main.post { dialog.setMessage(getString(R.string.captions_model_download, model.approxMb, p)) }
                    }
                }
                val pcm = de.codinix.videoeditor.whisper.AudioPrep.prepareClips(segs, cacheDir) { p ->
                    main.post { dialog.setMessage(getString(R.string.captions_preparing, p)) }
                }
                val audioCheck = de.codinix.videoeditor.whisper.AudioPrep.lastDiagnostics
                main.post { dialog.setMessage(getString(R.string.captions_running, 0)) }
                engine = de.codinix.videoeditor.whisper.WhisperEngine.load(modelManager.file(model))

                // Jedes Segment einzeln erkennen: Whisper kann so kein Wort in ein Nachbarsegment legen.
                val rate = de.codinix.videoeditor.whisper.AudioPrep.RATE
                val sentences = ArrayList<List<de.codinix.videoeditor.whisper.Word>>()
                val sentenceStarts = ArrayList<Long>()
                var detected = "?"
                var lang = language
                var offsetMs = 0L
                var frameOffset = 0
                val totalFrames = pcm.size
                segs.forEachIndexed { si, (_, _, durMs) ->
                    val frames = (durMs * rate / 1000).toInt().coerceAtMost(totalFrames - frameOffset).coerceAtLeast(0)
                    if (frames > rate / 2) {   // unter 0,5 s lohnt keine Erkennung
                        val slice = pcm.copyOfRange(frameOffset, frameOffset + frames)
                        val base = si * 100 / segs.size; val span = 100 / segs.size
                        val r = engine.transcribe(slice, lang, object : de.codinix.videoeditor.whisper.WhisperEngine.Progress {
                            override fun onProgress(percent: Int) { main.post { dialog.setMessage(getString(R.string.captions_running, base + percent * span / 100)) } }
                        })
                        if (si == 0 || detected == "?") { detected = r.language; if (lang == null && r.language != "?" && r.language != "auto") lang = r.language }
                        val segEnd = offsetMs + durMs
                        r.rawSegments.forEach { seg ->
                            val ws = seg.words.map { w ->
                                de.codinix.videoeditor.whisper.Word((w.startMs + offsetMs).coerceIn(offsetMs, segEnd - 1),
                                    (w.endMs + offsetMs).coerceIn(offsetMs + 1, segEnd), w.text)
                            }
                            if (ws.isNotEmpty()) { sentences.add(ws); sentenceStarts.add((seg.startMs + offsetMs).coerceIn(offsetMs, segEnd - 1)) }
                        }
                    }
                    frameOffset += frames
                    offsetMs += durMs
                }
                val boundaries = ArrayList<Long>(); var acc = 0L
                segs.forEach { acc += it.third; boundaries.add(acc) }
                val chunks = de.codinix.videoeditor.whisper.Caption.chunkSentences(
                    sentences, sentenceStarts = sentenceStarts, boundariesMs = boundaries.dropLast(1))
                val result = object { val language = detected }
                main.post {
                    dialog.dismiss()
                    transcribing = false
                    captions.clear(); captions.addAll(chunks)
                    refreshCaptionUi()
                    persistSession()
                    Toast.makeText(this, if (chunks.isEmpty()) getString(R.string.captions_none)
                        else getString(R.string.captions_done, chunks.size, result.language) + "\n" + getString(R.string.captions_hint), Toast.LENGTH_LONG).show()
                    if (BuildConfig.DEBUG && audioCheck.isNotEmpty()) main.postDelayed({ Toast.makeText(this, "Ton-Kontrolle: $audioCheck", Toast.LENGTH_LONG).show() }, 3500)
                    if (inReview) player?.play()
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Transkription fehlgeschlagen", e)
                main.post {
                    dialog.dismiss(); transcribing = false
                    Toast.makeText(this, getString(R.string.error, errorText(e, R.string.label_speech_recognition)), Toast.LENGTH_LONG).show()
                    if (inReview) player?.play()
                }
            } finally {
                engine?.close()
                segs.forEach { OverlayAudioRenderer.evict(it.first, cacheDir) }
            }
        }
    }

    // ---------------------------------------------------------------- Segmente umordnen / löschen

    private fun reorderSegments(from: Int, to: Int) {
        segments[from].autoPos = 0   // von Hand verschoben: bleibt, wo es ist
        val order = (0 until segments.size).toMutableList()
        val item = order.removeAt(from)
        val insertAt = if (to > from) to - 1 else to
        order.add(insertAt.coerceIn(0, order.size), item)
        applySegmentOrder(order)
        Toast.makeText(this, R.string.segment_moved, Toast.LENGTH_SHORT).show()
    }

    /** Zustand vor einem Löschen – für „Rückgängig“ (15 s). */
    private class UndoState(
        val segments: List<Segment>,
        val captions: List<de.codinix.videoeditor.whisper.Caption>,
        val history: List<AudioTrackEntry>,
        val overlayEvents: Pair<Long, List<VideoOverlay.Event>>?,
        val tileEvents: Map<Long, Pair<Long, List<VideoOverlay.Event>>>,
        val removedFile: File?,
        val music: Pair<Long, List<VideoOverlay.Event>>? = null
    )
    private var undoState: UndoState? = null
    private val undoExpire = Runnable {
        undoState?.removedFile?.delete()
        undoState = null
        binding.review.undoButton.visibility = android.view.View.GONE
    }

    private fun confirmDeleteSegment(idx: Int) {
        if (segments.size <= 1) {
            Toast.makeText(this, R.string.segment_last_keep, Toast.LENGTH_SHORT).show(); return
        }
        // Vorherigen Undo-Zustand endgültig machen
        main.removeCallbacks(undoExpire); undoExpire.run()
        undoState = UndoState(
            segments.toList(), captions.toList(), audioHistory.toList(),
            overlayStore.videoOverlay()?.let { it.startOffsetMs to it.events.toList() },
            tileVideos().associate { it.id to (it.startOffsetMs to it.events.toList()) },
            segments[idx].file.takeIf { segments[idx].template == null },
            musicLoop?.let { it.startOffsetMs to it.events.toList() }
        )
        val hadCaptions = captions.isNotEmpty()
        removeSegmentAt(idx)
        rebuildReview(hadCaptions)
        binding.review.undoButton.visibility = android.view.View.VISIBLE
        binding.review.undoButton.setOnClickListener { undoDelete() }
        main.postDelayed(undoExpire, 15_000)
        Toast.makeText(this, R.string.segment_deleted, Toast.LENGTH_SHORT).show()
    }

    private fun undoDelete() {
        val u = undoState ?: return
        main.removeCallbacks(undoExpire)
        undoState = null
        binding.review.undoButton.visibility = android.view.View.GONE
        segments.clear(); segments.addAll(u.segments)
        captions.clear(); captions.addAll(u.captions)
        audioHistory.clear(); audioHistory.addAll(u.history)
        u.music?.let { (so, ev) -> musicLoop?.let { m -> m.startOffsetMs = so; m.events.clear(); m.events.addAll(ev) } }
        overlayStore.videoOverlay()?.let { v -> u.overlayEvents?.let { (so, ev) -> v.startOffsetMs = so; v.events.clear(); v.events.addAll(ev) } }
        tileVideos().forEach { v -> u.tileEvents[v.id]?.let { (so, ev) -> v.startOffsetMs = so; v.events.clear(); v.events.addAll(ev) } }
        main.removeCallbacks(playbackTicker)
        reviewOverlayPlayer?.release(); reviewOverlayPlayer = null
        buildPlayer()
        main.post(playbackTicker)
        refreshCaptionUi()
        persistSession()
    }

    /**
     * Neue Segmentreihenfolge anwenden (fehlende Indizes = gelöscht) und alles, was an der
     * Zeitachse hängt, umrechnen: Untertitel, Ton-Protokolle der Overlay- und Kachelvideos,
     * Ton-Historie. Danach Review neu aufbauen.
     */
    private fun applySegmentOrder(newOrder: List<Int>) {
        val hadCaptions = captions.isNotEmpty()
        remapSegments(newOrder)
        rebuildReview(hadCaptions)
    }

    private fun remapSegments(newOrder: List<Int>) {
        val remap = TimelineRemap(segments.map { it.durationMs }, newOrder)
        val reordered = newOrder.map { segments[it] }
        segments.clear(); segments.addAll(reordered)
        remapTimelines(remap)
    }

    /** Segment [idx] nicht zerstörend zuschneiden: neuer Startversatz [inMs] und Länge [durationMs] in der Datei. */
    private fun applyTrim(idx: Int, inMs: Long, durationMs: Long) {
        val seg = segments.getOrNull(idx) ?: return
        val cutStart = inMs - seg.inMs
        val cutEnd = seg.outMs - (inMs + durationMs)
        if (cutStart == 0L && cutEnd == 0L) return
        val remap = TimelineRemap.trim(segments.map { it.durationMs }, idx, cutStart, cutEnd)
        seg.inMs = inMs; seg.durationMs = durationMs
        val hadCaptions = captions.isNotEmpty()
        remapTimelines(remap)
        rebuildReview(hadCaptions)
    }

    // ---------------------------------------------------------------- Vorlagen (vorab aufgenommene Sequenzen, Pro)

    private fun templateIndices(): Set<Int> = segments.indices.filter { segments[it].template != null }.toSet()
    /** Erste eigene Aufnahme: gibt die Auflösung des fertigen Videos vor. */
    private fun referenceSegment(): Int = segments.indexOfFirst { it.template == null }.coerceAtLeast(0)
    private fun templateName(slot: Int) = templates.get(slot)?.name ?: getString(R.string.template_default_name, slot + 1)

    /** Nicht mehr benutzte Vorlagendateien löschen (ersetzte oder gelöschte Vorlagen, die in keinem Projekt stecken). */
    private fun cleanTemplates() {
        val inDrafts = drafts.usedTemplateFiles() ?: return
        val open = (segments + undoState?.segments.orEmpty()).filter { it.template != null }.map { it.file.name }
        templates.collectGarbage(inDrafts + open)
    }

    /** Segment [idx] entfernen und die Zeitachse zusammenrücken (Dateien bleiben). */
    private fun removeSegmentAt(idx: Int) {
        val seg = segments[idx]
        val at = segments.take(idx).sumOf { it.durationMs }
        remapSegments(segments.indices.filter { it != idx })
        if (seg.template != null) musicLoop?.removeGap(at, seg.durationMs)
    }

    /**
     * Vorlage als eigenes Segment einschieben. Alles Aufgenommene bleibt, wie es ist, und rückt nur nach hinten:
     * Overlay- und Kachelton pausiert in der Vorlage, Hintergrundmusik läuft durch.
     */
    private fun insertSegmentAt(idx: Int, seg: Segment) {
        val at = segments.take(idx).sumOf { it.durationMs }
        val len = seg.durationMs
        val moved = captions.map { c -> if (c.startMs < at) c else c.copy(startMs = c.startMs + len, endMs = c.endMs + len,
            words = c.words.map { it.copy(startMs = it.startMs + len, endMs = it.endMs + len) }) }
        captions.clear(); captions.addAll(moved)
        fun shift(v: VideoOverlay) {
            if (v.events.isEmpty() && v.startOffsetMs >= at) { v.startOffsetMs += len; return }
            val ev = TimelineRemap.insertGap(v.timeline(), at, len, continuous = false)
            v.events.clear(); v.events.addAll(ev); v.startOffsetMs = ev.first().atMs
        }
        overlayStore.videoOverlay()?.let { shift(it) }
        tileVideos().forEach { shift(it) }
        val history = audioHistory.map { e ->
            val music = MusicLibrary.isLibraryFile(this, e.file)
            val base = e.timeline.takeIf { it.isNotEmpty() }?.map { VideoOverlay.Event(it.fromMs, it.gain, it.playing, it.seekMs) }
                ?: listOf(VideoOverlay.Event(e.startOffsetMs, e.volume, true))
            val grows = if (music) e.endOffsetMs >= at else e.endOffsetMs > at
            if (!grows) e else {
                val ev = TimelineRemap.insertGap(base, at, len, continuous = music)
                e.copy(startOffsetMs = ev.first().atMs, endOffsetMs = e.endOffsetMs + len,
                    timeline = ev.map { OverlayAudioRenderer.Segment(it.atMs, it.gain, it.playing, it.seekMs) })
            }
        }
        audioHistory.clear(); audioHistory.addAll(history)
        musicLoop?.insertGap(at, len)
        segments.add(idx, seg)
    }

    /**
     * Beim Öffnen der Review: automatische Vorlagen einsetzen (einmal je Projekt) und nach weiteren Aufnahmen
     * wieder an ihre Position bringen. Ergebnis: hat sich etwas geändert?
     */
    private fun arrangeTemplates(): Boolean {
        if (templateSlot >= 0) return false
        val fresh = if (templatesApplied || !isPro) emptyList() else templates.all()
            .filter { it.position != TemplateStore.POS_OFF && VideoConcat.isPlayable(it.file) }
            .map { Segment(it.file, it.durationMs, template = it.name, autoPos = it.position) }
        templatesApplied = true
        val placed = segments.filter { it.template != null && it.autoPos != 0 }
        val auto = placed + fresh
        if (auto.isEmpty()) return false
        val own = segments.filter { s -> placed.none { it === s } }
        if (own.isEmpty()) return false
        val target = TemplateStore.arrange(own, auto.map { it to it.autoPos })
        if (target.size == segments.size && target.indices.all { target[it] === segments[it] }) return false
        for (i in segments.indices.reversed()) if (placed.any { it === segments[i] }) removeSegmentAt(i)
        target.forEachIndexed { i, s -> if (auto.any { it === s }) insertSegmentAt(i, s) }
        return true
    }

    /** Review: gespeicherte Vorlage hinter dem aktuellen Segment einfügen. */
    private fun showInsertTemplate() {
        if (templateSlot >= 0) return
        val all = templates.all()
        player?.pause()
        val sec = Sections(this)
        lateinit var dlg: android.app.Dialog
        sec.section(getString(R.string.template_insert_hint))
        if (all.isEmpty()) sec.note(getString(R.string.templates_none_yet))
        all.forEach { t -> sec.button(t.name, fmtMs(t.durationMs)) { dlg.dismiss(); insertTemplate(t) } }
        dlg = Sheet(this).setTitle(R.string.templates_title).setSections(sec).setOnCancelListener { player?.play() }.show()
    }

    private fun insertTemplate(t: TemplateStore.Template) {
        if (!VideoConcat.isPlayable(t.file)) { Toast.makeText(this, R.string.segments_unreadable_title, Toast.LENGTH_LONG).show(); return }
        main.removeCallbacks(undoExpire); undoExpire.run()
        val at = ((player?.currentMediaItemIndex ?: segments.lastIndex) + 1).coerceIn(0, segments.size)
        val hadCaptions = captions.isNotEmpty()
        insertSegmentAt(at, Segment(t.file, t.durationMs, template = t.name))
        rebuildReview(hadCaptions)
        Toast.makeText(this, R.string.template_inserted, Toast.LENGTH_LONG).show()
    }

    /** Menü: die drei Plätze. */
    private fun showTemplates() {
        if (!requirePro()) return
        val sec = Sections(this)
        lateinit var dlg: android.app.Dialog
        val positions = resources.getStringArray(R.array.template_positions)
        sec.section(getString(R.string.templates_hint))
        for (slot in 0 until TemplateStore.SLOTS) {
            val t = templates.get(slot)
            if (t == null) sec.button(getString(R.string.template_default_name, slot + 1), getString(R.string.template_empty)) { dlg.dismiss(); startTemplateRecording(slot) }
            else sec.button(t.name, fmtMs(t.durationMs) + " · " + positions[TemplateStore.POSITIONS.indexOf(t.position).coerceAtLeast(0)]) { dlg.dismiss(); showTemplate(slot) }
        }
        dlg = Sheet(this).setTitle(R.string.templates_title).setSections(sec).show()
    }

    private fun showTemplate(slot: Int) {
        val t = templates.get(slot) ?: return
        val sec = Sections(this)
        lateinit var dlg: android.app.Dialog
        val name = android.widget.EditText(this).apply {
            setText(t.name); setSingleLine(); textSize = 16f; setTextColor(android.graphics.Color.WHITE)
            filters = arrayOf(android.text.InputFilter.LengthFilter(24)); hint = getString(R.string.template_name)
        }
        sec.section(getString(R.string.template_name)); sec.custom(name)
        sec.section(getString(R.string.template_position))
        sec.choice(getString(R.string.template_position), resources.getStringArray(R.array.template_positions).toList(),
            TemplateStore.POSITIONS.indexOf(t.position).coerceAtLeast(0), sub = getString(R.string.template_position_hint)) { i ->
            templates.get(slot)?.let { templates.put(it.copy(position = TemplateStore.POSITIONS[i])) }
        }
        sec.section(null)
        sec.button(getString(R.string.template_preview), fmtMs(t.durationMs)) { previewTemplate(t) }
        sec.button(getString(R.string.template_rerecord)) { dlg.dismiss(); startTemplateRecording(slot) }
        sec.button(getString(R.string.delete), destructive = true) {
            Sheet(this).setTitle(t.name).setMessage(R.string.template_delete_msg)
                .setPositiveButton(R.string.delete) { _, _ -> templates.remove(slot); cleanTemplates(); dlg.dismiss() }
                .setNegativeButton(R.string.cancel, null).show()
        }
        dlg = Sheet(this).setTitle(t.name).setSections(sec).setPositiveButton(R.string.ok, null)
            .setOnDismissListener {
                val n = name.text.toString().trim()
                templates.get(slot)?.let { cur -> if (n.isNotEmpty() && n != cur.name) templates.put(cur.copy(name = n)) }
            }.show()
    }

    private fun previewTemplate(t: TemplateStore.Template) {
        val p = newLeanPlayer()
        val view = androidx.media3.ui.PlayerView(this).apply { player = p; useController = false; setOnClickListener { if (p.isPlaying) p.pause() else p.play() } }
        val box = android.widget.FrameLayout(this).apply {
            addView(view, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, (420 * resources.displayMetrics.density).toInt()))
        }
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(t.file))); p.repeatMode = Player.REPEAT_MODE_ALL; p.prepare(); p.play()
        Sheet(this).setTitle(t.name).setView(box).setOnDismissListener { p.release() }.show()
    }

    /** Ab jetzt nimmt die normale Aufnahme eine Vorlage auf (höchstens 60 s, ohne Hintergrundmusik). */
    private fun startTemplateRecording(slot: Int) {
        if (segments.isNotEmpty() || activeRecording != null) { Toast.makeText(this, R.string.templates_busy, Toast.LENGTH_LONG).show(); return }
        setMusic(null, record = false)
        templateSlot = slot
        refreshUi()
    }

    private fun leaveTemplateMode() {
        if (segments.isEmpty()) { templateSlot = -1; refreshUi(); return }
        Sheet(this).setTitle(R.string.discard_title).setMessage(getString(R.string.discard_msg, segments.size))
            .setPositiveButton(R.string.discard) { _, _ -> clearProject(); templateSlot = -1; refreshUi() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    /** Offenes Projekt samt Dateien verwerfen. */
    private fun clearProject() {
        main.removeCallbacks(undoExpire); undoExpire.run()
        segments.forEach { if (it.template == null) it.file.delete() }
        segments.clear()
        audioHistory.forEach { if (!MusicLibrary.isLibraryFile(this, it.file)) it.file.delete() }
        audioHistory.clear()
        captions.clear(); reviewTexts.clear()
        captionSettings = loadDefaultCaptionSettings()
        clearOverlays(); resetMosaic()
        clearSession()
    }

    /** Aufnahme als Vorlage ablegen: unverändert übernehmen oder einmal fertig rechnen (Overlay-Ton, Texte, Schnitte). */
    private fun saveTemplate() {
        val slot = templateSlot
        if (slot < 0 || segments.isEmpty()) return
        val bad = unreadableSegments()
        if (bad.isNotEmpty()) {
            if (reportUnreadable(bad)) applySegmentOrder(segments.indices.filter { it !in bad }) else exitReview()
            return
        }
        val dest = templates.newFile(slot)
        main.removeCallbacks(playbackTicker)
        player?.release(); player = null
        reviewOverlayPlayer?.release(); reviewOverlayPlayer = null
        binding.review.playerView.player = null
        val mixes = allAudioMixes()

        fun done(durationMs: Long) {
            val old = templates.get(slot)
            templates.put(TemplateStore.Template(slot, templateName(slot), dest, durationMs, old?.position ?: TemplateStore.POS_OFF))
            clearProject()
            templateSlot = -1
            setControlsEnabled(true)
            cleanTemplates()
            exitReview()
            Toast.makeText(this, R.string.template_saved, Toast.LENGTH_SHORT).show()
            showTemplate(slot)
        }
        fun failed(message: String) {
            dest.delete(); setControlsEnabled(true)
            buildPlayer(); main.post(playbackTicker)
            Sheet(this).setTitle(getString(R.string.error, "")).setMessage(message).setPositiveButton(R.string.ok, null).show()
        }

        val single = segments.singleOrNull()?.takeIf { !it.trimmed && kotlin.math.abs(it.micGain - 1f) < 0.01f && mixes.isEmpty() && reviewTexts.isEmpty() }
        if (single != null) {
            try { if (!single.file.renameTo(dest)) single.file.copyTo(dest, overwrite = true) }
            catch (e: Exception) { failed(errorText(e, R.string.err_save_failed)); return }
            done(single.durationMs); return
        }
        setControlsEnabled(false)
        val dialog = MaterialAlertDialogBuilder(this).setTitle(R.string.templates_title)
            .setMessage(getString(R.string.export_running, 0)).setCancelable(false).show()
        val ex = Exporter(this)
        ex.saveTo = dest
        ex.postOverlays = reviewTexts.map { it.spec() }
        ex.micGains = segments.map { it.micGain }
        exporter = ex
        val listener = object : Exporter.Listener {
            override fun onProgress(percent: Int) { dialog.setMessage(getString(R.string.export_running, percent)) }
            override fun onDone(uri: Uri) {
                dialog.dismiss(); ex.release(); exporter = null
                val ms = VideoConcat.durationUs(dest) / 1000
                if (ms > 0) done(ms) else failed(getString(R.string.segments_unreadable_title))
            }
            override fun onError(message: String) { dialog.dismiss(); ex.release(); exporter = null; failed(message) }
        }
        try { ex.exportClips(segments.map { it.clip() }, null, listener, mixes) }
        catch (e: Exception) { Log.e(TAG, "Vorlage speichern fehlgeschlagen", e); listener.onError(errorText(e, R.string.err_save_failed)) }
    }

    // ---------------------------------------------------------------- Zuschnitt (Anfang/Ende kürzen)

    /** Segment auswählen – alle gleich groß, egal wie lang sie sind (kein Zielen auf kleine Segmente). */
    private fun showTrimPicker() {
        if (segments.isEmpty()) return
        if (segments.size == 1) { showTrimSheet(0); return }
        player?.pause(); reviewOverlayPlayer?.pause()
        val current = player?.currentMediaItemIndex ?: 0
        val sec = Sections(this)
        sec.section(getString(R.string.trim_pick_hint))
        lateinit var dlg: android.app.Dialog
        segments.forEachIndexed { i, seg ->
            val label = (seg.template ?: getString(R.string.trim_segment_label, i + 1)) + if (i == current) "  ●" else ""
            val sub = fmtMs(seg.durationMs) + if (seg.trimmed) "  ✂ " + getString(R.string.trim_trimmed) else ""
            sec.button(label, sub) { dlg.dismiss(); showTrimSheet(i) }
        }
        dlg = Sheet(this).setTitle(R.string.trim_title).setSections(sec).setTall(true)
            .setOnCancelListener { player?.play() }.show()
    }

    private fun fmtMs(ms: Long): String { val s = ms / 1000; return "%d:%02d.%d".format(s / 60, s % 60, (ms % 1000) / 100) }

    /**
     * Zuschnitt-Sheet: Filmstreifen mit zwei Griffen; das Video oben zeigt live die Griffposition.
     * Währenddessen spielt der Player die ganze Datei (ohne Zuschnitt), damit man auch über den
     * aktuellen Schnitt hinaus sehen kann. Übernehmen rechnet Untertitel und Ton um.
     */
    private fun showTrimSheet(idx: Int, focusEnd: Boolean = false) {
        val seg = segments.getOrNull(idx) ?: return
        main.removeCallbacks(playbackTicker)
        reviewOverlayPlayer?.pause()
        val p = player ?: return
        // Vorschau: ganze Datei, Griffposition folgt dem Finger. Der Player läuft kurz an, bis das erste
        // Bild gerendert ist (sonst bleibt der Vorhang der PlayerView schwarz), und pausiert dann.
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(seg.file)), if (focusEnd) seg.outMs else seg.inMs)
        p.repeatMode = Player.REPEAT_MODE_OFF
        p.volume = 0f
        p.prepare()
        p.playWhenReady = true
        p.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() { p.pause(); p.volume = 1f; p.removeListener(this) }
        })
        binding.review.captionView.captions = emptyList()

        val dp = resources.displayMetrics.density; val pad = (16 * dp).toInt()
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        val bar = TrimBarView(this).apply {
            srcDurationMs = seg.srcDurationMs; inMs = seg.inMs; outMs = seg.outMs
            layoutParams = android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, (96 * dp).toInt())
        }
        val info = android.widget.TextView(this).apply {
            textSize = 13f; setTextColor(0xFFB7BBC8.toInt()); gravity = android.view.Gravity.CENTER
            setPadding(0, (10 * dp).toInt(), 0, 0); fontFeatureSettings = "tnum"
        }
        fun updateInfo() {
            info.text = getString(R.string.trim_keep, fmtMs(bar.outMs - bar.inMs), fmtMs(bar.inMs), fmtMs(seg.srcDurationMs - bar.outMs))
        }
        updateInfo()
        box.addView(bar); box.addView(info)
        box.addView(android.widget.TextView(this).apply {
            text = getString(R.string.trim_hint); textSize = 12f; setTextColor(0xFF8A8B96.toInt()); gravity = android.view.Gravity.CENTER
            setPadding(0, (6 * dp).toInt(), 0, 0)
        })

        var previewPlaying = false
        bar.onDragStart = { p.pause(); previewPlaying = false }
        bar.onChange = { i, o, which ->
            // Beim Ziehen pausiert spulen; falls noch kein Bild gerendert wurde, kurz stumm anlaufen lassen
            p.seekTo(if (which == 0) i else o); updateInfo()
            if (p.videoSize.height == 0) { p.volume = 0f; p.play(); main.postDelayed({ if (!previewPlaying) { p.pause(); p.volume = 1f } }, 120) }
        }
        bar.onDragEnd = { i, o ->
            // Kurz anspielen: Anfang ab Schnitt, Ende die letzten 2 Sekunden bis zum Schnitt
            val from = if (p.currentPosition >= o - 10) (o - 2000).coerceAtLeast(i) else i
            p.seekTo(from); p.play(); previewPlaying = true
            main.postDelayed({ if (previewPlaying && p.currentPosition >= o) p.pause() }, 2200)
        }
        // Vorschau am Schnittende anhalten
        val stopAtOut = object : Runnable { override fun run() { if (previewPlaying && p.currentPosition >= bar.outMs) { p.pause(); previewPlaying = false }; main.postDelayed(this, 100) } }
        main.post(stopAtOut)

        // Filmstreifen im Hintergrund laden
        bgExecutor.execute {
            val frames = ArrayList<android.graphics.Bitmap>()
            try {
                val r = android.media.MediaMetadataRetriever(); r.setDataSource(seg.file.absolutePath)
                val n = 8
                for (k in 0 until n) {
                    val atUs = seg.srcDurationMs * 1000 * (2 * k + 1) / (2 * n)
                    val bm = r.getFrameAtTime(atUs, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                    val h = 160; val w = (bm.width * h / bm.height.coerceAtLeast(1)).coerceAtLeast(1)
                    frames.add(android.graphics.Bitmap.createScaledBitmap(bm, w, h, true)); bm.recycle()
                }
                r.release()
            } catch (e: Exception) { Log.w(TAG, "Filmstreifen", e) }
            main.post { bar.thumbnails = frames }
        }

        fun restoreReview() {
            main.removeCallbacks(stopAtOut)
            buildPlayer(); refreshCaptionUi(); main.post(playbackTicker)
        }
        // Löschen direkt aus dem Kürzen-Fenster (Owner 23.12.): roter Textknopf unter dem Filmstreifen
        var trimDialog: android.app.Dialog? = null
        box.addView(android.widget.TextView(this).apply {
            text = getString(R.string.trim_delete_segment); textSize = 14f; setTextColor(0xFFFF3B4E.toInt())
            typeface = android.graphics.Typeface.DEFAULT_BOLD; gravity = android.view.Gravity.CENTER
            val padV = (12 * resources.displayMetrics.density).toInt(); setPadding(0, padV, 0, 0)
            setOnClickListener { trimDialog?.dismiss(); restoreReview(); confirmDeleteSegment(idx) }
        })
        trimDialog = Sheet(this).setTitle(getString(R.string.trim_segment_label, idx + 1)).setView(box)
            .setPositiveButton(R.string.trim_apply) { _, _ ->
                main.removeCallbacks(stopAtOut)
                if (bar.inMs != seg.inMs || bar.outMs != seg.outMs) {
                    rememberUndo(null)
                    applyTrim(idx, bar.inMs, bar.outMs - bar.inMs)
                    binding.review.undoButton.visibility = android.view.View.VISIBLE
                    binding.review.undoButton.setOnClickListener { undoDelete() }
                    main.postDelayed(undoExpire, 15_000)
                } else restoreReview()
            }
            .setNeutralButton(R.string.trim_reset) { _, _ ->
                main.removeCallbacks(stopAtOut)
                if (seg.trimmed) {
                    rememberUndo(null)
                    applyTrim(idx, 0L, seg.srcDurationMs)
                    binding.review.undoButton.visibility = android.view.View.VISIBLE
                    binding.review.undoButton.setOnClickListener { undoDelete() }
                    main.postDelayed(undoExpire, 15_000)
                } else restoreReview()
            }
            .setNegativeButton(R.string.cancel) { _, _ -> restoreReview() }
            .setOnCancelListener { restoreReview() }
            .show()
    }

    /** Aktuellen Stand für Rückgängig sichern (Segmente als Kopien, damit ein Zuschnitt sie nicht verändert). */
    private fun rememberUndo(removedFile: File?) {
        main.removeCallbacks(undoExpire); undoExpire.run()
        undoState = UndoState(
            segments.map { it.copy() }, captions.toList(), audioHistory.toList(),
            overlayStore.videoOverlay()?.let { it.startOffsetMs to it.events.toList() },
            tileVideos().associate { it.id to (it.startOffsetMs to it.events.toList()) },
            removedFile,
            musicLoop?.let { it.startOffsetMs to it.events.toList() }
        )
    }

    /** Zeitgebundene Daten (Untertitel, Overlay- und Kachel-Ton) umrechnen und die Review neu aufbauen. */
    private fun remapTimelines(remap: TimelineRemap) {
        val total = remap.totalMs

        val newCaptions = remap.captions(captions)
        captions.clear(); captions.addAll(newCaptions)

        fun remapVideo(v: VideoOverlay) {
            val ev = remap.timeline(v.timeline(), v.durationMs, null)
            v.events.clear(); v.events.addAll(ev)
            v.startOffsetMs = ev.firstOrNull()?.atMs ?: total
            if (ev.isEmpty()) v.addEvent(total, v.volume, true)   // erst ab jetzt wieder aktiv
        }
        overlayStore.videoOverlay()?.let { remapVideo(it) }
        tileVideos().forEach { remapVideo(it) }

        val newHistory = audioHistory.mapNotNull { e ->
            val base = e.timeline.takeIf { it.isNotEmpty() }?.map { VideoOverlay.Event(it.fromMs, it.gain, it.playing, it.seekMs) }
                ?: listOf(VideoOverlay.Event(e.startOffsetMs, e.volume, true))
            val ev = remap.timeline(base, e.durationMs, e.endOffsetMs)
            if (ev.none { it.playing }) { if (!isFileReferenced(e.file)) e.file.delete(); null }
            else e.copy(startOffsetMs = ev.first().atMs, endOffsetMs = total,
                timeline = ev.map { OverlayAudioRenderer.Segment(it.atMs, it.gain, it.playing, it.seekMs) })
        }
        audioHistory.clear(); audioHistory.addAll(newHistory)
    }

    /** Review nach einer Änderung an den Segmenten neu aufbauen. */
    private fun rebuildReview(hadCaptions: Boolean) {
        main.removeCallbacks(playbackTicker)
        reviewOverlayPlayer?.release(); reviewOverlayPlayer = null
        buildPlayer()
        main.post(playbackTicker)
        refreshCaptionUi()
        persistSession()
        regenerateCaptions(hadCaptions)
    }

    private fun regenerateCaptions(hadCaptions: Boolean) {
        // Untertitel nach dem Schnitt neu erkennen: Blöcke passen dann exakt zur neuen Reihenfolge.
        // (Die Umrechnung oben bleibt als Zwischenstand, bis die Erkennung fertig ist.)
        if (hadCaptions && !transcribing) {
            Toast.makeText(this, R.string.captions_regen_after_cut, Toast.LENGTH_SHORT).show()
            main.postDelayed({ if (inReview && !transcribing) startTranscription(prefs.getString("captions_lang", null)) }, 400)
        }
    }

    // ---------------------------------------------------------------- Ton in der Review

    /** Lautstärke [gain] für den Bereich [fromMs, toMs) in ein Protokoll schreiben; außerhalb bleibt alles. */
    private fun applyGainRange(events: List<VideoOverlay.Event>, fromMs: Long, toMs: Long, gain: Float): List<VideoOverlay.Event> {
        fun stateAt(t: Long) = events.lastOrNull { it.atMs <= t }
        val before = events.filter { it.atMs < fromMs }
        val inside = events.filter { it.atMs >= fromMs && it.atMs < toMs }.map { it.copy(gain = gain) }
        val after = events.filter { it.atMs >= toMs }
        val out = ArrayList<VideoOverlay.Event>(before)
        stateAt(fromMs)?.let { st -> if (inside.none { it.atMs == fromMs }) out.add(VideoOverlay.Event(fromMs, gain, st.playing)) }
        out.addAll(inside)
        stateAt(toMs)?.let { st -> if (after.none { it.atMs == toMs }) out.add(VideoOverlay.Event(toMs, st.gain, st.playing)) }
        out.addAll(after)
        return out.sortedBy { it.atMs }
    }

    private fun gainAt(events: List<VideoOverlay.Event>, t: Long, fallback: Float) = events.lastOrNull { it.atMs <= t }?.gain ?: fallback

    /** Ton-Übersicht der Review: Mikrofon und alle Overlay-Spuren, je Segment oder fürs ganze Video. */
    private fun showReviewSoundDialog() {
        val p = player ?: return
        if (segments.isEmpty()) return
        p.pause()
        val dp = resources.displayMetrics.density; val pad = (16 * dp).toInt()
        val segIdx = p.currentMediaItemIndex.coerceIn(0, segments.lastIndex)
        var segStart = 0L; for (i in 0 until segIdx) segStart += segments[i].durationMs
        val segEnd = segStart + segments[segIdx].durationMs
        val total = segments.sumOf { it.durationMs }
        var wholeVideo = false

        val sec = Sections(this)
        sec.section(getString(R.string.sound_scope_segment, segIdx + 1))
        sec.switch(getString(R.string.sound_scope_whole), false) { on -> wholeVideo = on }
        sec.section(getString(R.string.review_sound))

        fun rangeFrom() = if (wholeVideo) 0L else segStart
        fun rangeTo() = if (wholeVideo) total else segEnd
        var dirty = false
        fun row(label: String, initial: Int, onApply: (Float) -> Unit) {
            sec.slider(label, initial, max = 200, onChange = {}, onRelease = { v -> onApply(v / 100f); dirty = true })
        }

        // Mikrofon
        row(getString(R.string.tile_mic_volume), (segments[segIdx].micGain * 100).toInt()) { g ->
            if (wholeVideo) segments.forEach { it.micGain = g } else segments[segIdx].micGain = g
            p.volume = Loudness.gain(segments[p.currentMediaItemIndex.coerceIn(0, segments.lastIndex)].micGain).coerceIn(0f, 1f)
            persistSession()
        }
        // Aktuelles Overlay / Hintergrund
        overlayStore.videoOverlay()?.let { v ->
            val name = if (v.isBackground) getString(R.string.tile_bg_volume) else getString(R.string.sound_track_overlay)
            row(name, (gainAt(v.timeline(), segStart, v.volume) * 100).toInt()) { g ->
                val ev = applyGainRange(v.timeline(), rangeFrom(), rangeTo(), g)
                v.events.clear(); v.events.addAll(ev); if (wholeVideo) v.volume = g
            }
        }
        // Kachelvideos
        tileVideos().forEachIndexed { i, v ->
            row(getString(R.string.sound_track_tile, i + 1), (gainAt(v.timeline(), segStart, v.volume) * 100).toInt()) { g ->
                val ev = applyGainRange(v.timeline(), rangeFrom(), rangeTo(), g)
                v.events.clear(); v.events.addAll(ev); if (wholeVideo) v.volume = g
            }
        }
        // Hintergrundmusik
        musicLoop?.let { m ->
            row(getString(R.string.sound_track_music, m.title), (gainAt(m.timeline(), segStart, m.volume) * 100).toInt()) { g ->
                val ev = applyGainRange(m.timeline(), rangeFrom(), rangeTo(), g)
                m.events.clear(); m.events.addAll(ev); if (wholeVideo) m.volume = g
            }
        }
        // Historie (entfernte Videos)
        audioHistory.forEachIndexed { i, e ->
            if (e.startOffsetMs >= total) return@forEachIndexed
            val base = e.timeline.takeIf { it.isNotEmpty() }?.map { VideoOverlay.Event(it.fromMs, it.gain, it.playing, it.seekMs) }
                ?: listOf(VideoOverlay.Event(e.startOffsetMs, e.volume, true))
            row(getString(R.string.sound_track_removed, i + 1), (gainAt(base, segStart, e.volume) * 100).toInt()) { g ->
                val ev = applyGainRange(base, rangeFrom(), rangeTo(), g)
                val idx = audioHistory.indexOf(e)
                if (idx >= 0) audioHistory[idx] = e.copy(timeline = ev.map { OverlayAudioRenderer.Segment(it.atMs, it.gain, it.playing, it.seekMs) })
            }
        }
        sec.note(getString(R.string.tile_volume_hint))

        fun finish() {
            if (dirty && allAudioMixes().isNotEmpty()) {
                Toast.makeText(this, R.string.preparing_audio, Toast.LENGTH_SHORT).show()
                buildReviewOverlayPlayer()
            } else p.play()
            if (dirty) persistSession()
        }
        Sheet(this)
            .setTitle(R.string.review_sound)
            .setSections(sec)
            .setPositiveButton(R.string.ok) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    /** Text über das ganze Video (Review). existing == null: neu. */
    private fun showReviewTextDialog(existing: de.codinix.videoeditor.whisper.ReviewText?) {
        player?.pause()
        val dp = resources.displayMetrics.density; val pad = (16 * dp).toInt()
        val defColor = prefs.getInt("text_default_color", android.graphics.Color.WHITE)
        val defBg = if (prefs.contains("text_default_bg")) prefs.getInt("text_default_bg", 0) else null
        var textRgb = (existing?.colorArgb ?: defColor) or 0xFF000000.toInt()
        var textAlpha = existing?.let { android.graphics.Color.alpha(it.colorArgb) } ?: android.graphics.Color.alpha(defColor)
        var bgOn = if (existing != null) existing.bgColorArgb != null else defBg != null
        var bgRgb = (existing?.bgColorArgb ?: defBg ?: android.graphics.Color.BLACK) or 0xFF000000.toInt()
        var bgAlpha = existing?.bgColorArgb?.let { android.graphics.Color.alpha(it) } ?: defBg?.let { android.graphics.Color.alpha(it) } ?: 200
        fun textColor() = (textRgb and 0x00FFFFFF) or (textAlpha shl 24)
        fun bgColor(): Int? = if (bgOn) (bgRgb and 0x00FFFFFF) or (bgAlpha shl 24) else null
        val input = android.widget.EditText(this).apply {
            hint = getString(R.string.text_hint); setText(existing?.text ?: "")
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 2; maxLines = 5; gravity = android.view.Gravity.CENTER; textSize = 22f; setPadding(pad, pad, pad, pad)
        }
        val previewBg = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 12 * dp }
        fun refreshPreview() { input.setTextColor(textColor()); previewBg.setColor(bgColor() ?: 0x22888888); input.background = previewBg }
        fun hideKeyboard() { getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0) }
        fun label(res: Int) = android.widget.TextView(this).apply { text = getString(res); textSize = 13f; setPadding(0, pad, 0, pad / 4) }
        fun swatches(selected: () -> Int, onPick: (Int) -> Unit): android.view.View {
            val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
            val views = mutableListOf<Pair<Int, android.view.View>>()
            fun refresh() { views.forEach { (c, v) -> v.scaleX = if (c == (selected() or 0xFF000000.toInt())) 1.2f else 1f; v.scaleY = v.scaleX } }
            TextRenderer.COLORS.forEach { c ->
                val size = (34 * dp).toInt()
                val v = android.view.View(this).apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(size, size).apply { setMargins(pad / 3, pad / 4, pad / 3, pad / 4) }
                    background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(c); setStroke(3, 0xFF888888.toInt()) }
                    setOnClickListener { hideKeyboard(); onPick(c); refresh(); refreshPreview() }
                }
                views.add(c to v); row.addView(v)
            }
            refresh()
            return android.widget.HorizontalScrollView(this).apply { addView(row); isHorizontalScrollBarEnabled = false }
        }
        fun slider(initial: Int, onChange: (Int) -> Unit) = android.widget.SeekBar(this).apply {
            max = 100; progress = initial
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar, v: Int, fromUser: Boolean) { onChange(v); refreshPreview() }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar) { hideKeyboard() }
                override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
            })
        }
        val sec = Sections(this)
        sec.section(getString(R.string.text_dialog_title))
        sec.custom(input)
        sec.section(getString(R.string.text_color))
        sec.custom(swatches({ textRgb }) { textRgb = it })
        sec.slider(getString(R.string.text_opacity), textAlpha * 100 / 255, onChange = { textAlpha = it * 255 / 100; refreshPreview() })
        sec.section(getString(R.string.text_background))
        val bgCard = Sections(this)
        bgCard.section(null)
        bgCard.custom(swatches({ bgRgb }) { bgRgb = it })
        bgCard.slider(getString(R.string.bg_opacity), bgAlpha * 100 / 255, onChange = { bgAlpha = it * 255 / 100; refreshPreview() })
        bgCard.root.visibility = if (bgOn) android.view.View.VISIBLE else android.view.View.GONE
        sec.switch(getString(R.string.text_background), bgOn) { on -> bgOn = on; bgCard.root.visibility = if (on) android.view.View.VISIBLE else android.view.View.GONE; refreshPreview() }
        sec.root.addView(bgCard.root)
        val box = sec.root
        refreshPreview()
        val b = Sheet(this)
            .setTitle(R.string.text_dialog_title)
            .setSections(sec)
            .setPositiveButton(R.string.ok) { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) {
                    if (existing == null) reviewTexts.add(de.codinix.videoeditor.whisper.ReviewText(System.nanoTime(), text, textColor(), bgColor(),
                        cx = prefs.getFloat("review_text_cx", 0.5f), cy = prefs.getFloat("review_text_cy", 0.5f),
                        widthFrac = prefs.getFloat("text_default_width", 0.6f), rotationDeg = prefs.getFloat("review_text_rot", 0f)))
                    else { existing.text = text; existing.colorArgb = textColor(); existing.bgColorArgb = bgColor(); existing.rerender() }
                    rememberTextStyle(textColor(), bgColor())
                    binding.review.captionView.invalidate(); persistSession()
                }
                if (inReview) player?.play()
            }
            .setNegativeButton(R.string.cancel) { _, _ -> if (inReview) player?.play() }
            .setOnCancelListener { if (inReview) player?.play() }
        if (existing != null) b.setNeutralButton(R.string.delete) { _, _ ->
            reviewTexts.remove(existing); binding.review.captionView.invalidate(); persistSession(); if (inReview) player?.play()
        }
        val dlg = b.create()
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dlg.show(); input.requestFocus()
    }

    /** Bild-/Text-Overlays, die nach Aufnahmebeginn hinzukamen: für den Zeitraum davor nachträglich auflegen. */
    private fun postOverlaySpecs(): List<de.codinix.videoeditor.whisper.PostOverlaySpec> = overlayStore.items.mapNotNull { o ->
        val bmp = when (o) { is ImageOverlay -> o.bitmap; is TextOverlay -> o.bitmap; else -> null } ?: return@mapNotNull null
        if (o.createdAtMs <= 0L) return@mapNotNull null
        de.codinix.videoeditor.whisper.PostOverlaySpec(bmp, o.cx, o.cy, o.widthFrac, o.rotationDeg, o.createdAtMs)
    }

    /** Review an Gesamtposition [ms] setzen (Segment und Position in der Playlist berechnen). */
    private fun seekReviewTo(ms: Long, play: Boolean) {
        val p = player ?: return
        var rest = ms.coerceAtLeast(0); var item = 0
        for (seg in segments) { if (rest < seg.durationMs) break; rest -= seg.durationMs; item++ }
        p.seekTo(item.coerceAtMost(segments.lastIndex.coerceAtLeast(0)), rest)
        if (play) { p.play(); binding.review.playIcon.visibility = android.view.View.GONE }
        binding.review.captionView.setTime(ms)
    }

    private fun refreshCaptionUi() {
        binding.review.captionView.captions = captions
        binding.review.captionsEditButton.visibility =
            if (captions.isNotEmpty()) android.view.View.VISIBLE else android.view.View.GONE
    }

    /** Nach dem Löschen von Segmenten: Untertitel hinter dem neuen Ende verwerfen. */
    private fun trimCaptions(totalMs: Long) {
        captions.removeAll { it.startMs >= totalMs }
        refreshCaptionUi()
    }

    // ---------------------------------------------------------------- Review

    /** Segmente, deren Datei fehlt oder nicht lesbar ist. */
    private fun unreadableSegments(): List<Int> = segments.indices.filter { !VideoConcat.isPlayable(segments[it].file) }

    /** Meldet unlesbare Segmente. Ist kein lesbares übrig, wird das Projekt geleert; Ergebnis: geht es weiter? */
    private fun reportUnreadable(bad: List<Int>): Boolean {
        bad.forEach { i -> val f = segments[i].file
            CrashLog.note(this, "unreadable segment ${i + 1}/${segments.size} exists=${f.exists()} bytes=${f.length()} durationMs=${segments[i].durationMs} ${f.name}") }
        Sheet(this).setTitle(getString(R.string.segments_unreadable_title))
            .setMessage(getString(R.string.segments_unreadable, bad.size)).setPositiveButton(R.string.ok, null).show()
        if (bad.size < segments.size) return true
        main.removeCallbacks(undoExpire); undoExpire.run()
        segments.clear(); captions.clear(); reviewTexts.clear()
        trimAudioHistory(0)
        persistSession()
        return false
    }

    private fun enterReview() {
        val bad = unreadableSegments()
        if (bad.isNotEmpty() && !reportUnreadable(bad)) { refreshUi(); return }
        val hadCaptions = captions.isNotEmpty()
        if (bad.isNotEmpty()) remapSegments(segments.indices.filter { it !in bad })
        val changed = arrangeTemplates() || bad.isNotEmpty()
        if (changed) persistSession()
        inReview = true
        binding.review.saveDraftButton.visibility = if (templateSlot >= 0) android.view.View.INVISIBLE else android.view.View.VISIBLE
        cameraProvider?.unbindAll()          // Kamera freigeben, spart Akku und Decoder
        overlayPlayer?.stop()                // Puffer des Vorschau-Overlay-Players freigeben
        tilePlayers.values.forEach { it.stop() }
        binding.review.root.visibility = android.view.View.VISIBLE
        binding.previewView.visibility = android.view.View.INVISIBLE
        binding.gestureView.visibility = android.view.View.GONE
        binding.review.playIcon.visibility = android.view.View.GONE
        binding.review.captionView.settings = captionSettings
        refreshCaptionUi()
        binding.review.captionView.onSettingsChanged = { persistSession(); saveDefaultCaptionSettings() }
        binding.review.captionView.onEditRequested = { idx -> showCaptionEditor(idx) }
        buildPlayer()
        if (changed) regenerateCaptions(hadCaptions)
        if (templateSlot < 0 && prefs.getBoolean("captions_auto", false) && captions.isEmpty() && !transcribing) {
            main.postDelayed({ if (inReview) startTranscription(prefs.getString("captions_lang", null)) }, 300)
        }
        main.removeCallbacks(playbackTicker); main.post(playbackTicker)
    }

    private fun buildPlayer() {
        player?.release()
        val p = newLeanPlayer()
        watchErrors(p, "Review")
        p.setMediaItems(segments.map { it.clip().mediaItem() })
        p.repeatMode = Player.REPEAT_MODE_ALL
        p.prepare()
        p.playWhenReady = true
        binding.review.playerView.player = p
        // Mikrofon-Lautstärke je Segment (Anhebung über 100 % kann ein Player nicht)
        fun applyMicVolume() { p.volume = Loudness.gain(segments.getOrNull(p.currentMediaItemIndex)?.micGain ?: 1f).coerceIn(0f, 1f) }
        applyMicVolume()
        p.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                applyMicVolume()
                // Schleife: Video springt auf Segment 1 zurück → Overlay-Ton sofort mit, sonst
                // läuft er am Spurende leer und der Abgleich "tickt" beim Nachziehen.
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT || (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && p.currentMediaItemIndex == 0)) {
                    reviewOverlayPlayer?.let { o -> o.seekTo(0); if (!o.playWhenReady) o.play(); lastOverlaySeekAt = System.currentTimeMillis() }
                }
            }
        })
        player = p
        buildReviewOverlayPlayer()
    }

    private var reviewWavGeneration = 0

    /**
     * Rendert die Overlay-Tonspur genau so, wie sie der Export mischen wird (Stille bis zum
     * Einfügezeitpunkt, Schleife, Lautstärke eingerechnet) und spielt DIESE Datei in der Review.
     * Damit ist die Review per Konstruktion identisch mit dem Ergebnis.
     */
    private fun buildReviewOverlayPlayer() {
        reviewOverlayPlayer?.release(); reviewOverlayPlayer = null
        val mixes = allAudioMixes()
        if (mixes.isEmpty()) return
        val totalMs = segments.sumOf { it.durationMs }
        if (totalMs <= 0) return
        val gen = ++reviewWavGeneration
        bgExecutor.execute {
            try {
                val wav = File(cacheDir, "review_ovl_$gen.wav")
                TempFiles.purgeReviewMixes(cacheDir)   // Player der vorigen Fassung ist oben schon freigegeben
                if (!Exporter.renderMixWav(this, mixes, totalMs, wav)) {
                    main.post { reviewWaitingForAudio = false; player?.play() }
                    return@execute
                }
                main.post {
                    if (gen != reviewWavGeneration || !inReview) { wav.delete(); return@post }
                    val p = newLeanPlayer()
                    p.setMediaItem(MediaItem.fromUri(Uri.fromFile(wav)))
                    p.repeatMode = Player.REPEAT_MODE_OFF
                    p.prepare()
                    p.playWhenReady = false
                    reviewOverlayPlayer = p
                    lastOverlaySeekAt = 0L
                    reviewWaitingForAudio = false
                    // Jetzt gemeinsam von vorn starten
                    player?.let { it.seekTo(0, 0); it.play() }
                    binding.review.playIcon.visibility = android.view.View.GONE
                }
            } catch (e: Exception) {
                Log.e(TAG, "Review-Tonspur fehlgeschlagen", e)
                main.post { reviewWaitingForAudio = false; player?.play() }
            }
        }
        // Bild anhalten, bis der Ton bereit ist – sonst ist der Anfang stumm
        reviewWaitingForAudio = true
        player?.pause()
        binding.review.reviewStatus.text = getString(R.string.preparing_audio)
    }

    private var reviewWaitingForAudio = false

    private var lastOverlaySeekAt = 0L

    /**
     * Hält den Overlay-Ton in der Review am Abspielstand: vor dem Einfügezeitpunkt still,
     * danach an der passenden Stelle (Schleife eingerechnet). Weicht der Player mehr als
     * eine Viertelsekunde ab, wird nachgezogen.
     */
    private fun syncReviewOverlayAudio(reviewPosMs: Long, mainPlaying: Boolean) {
        val p = reviewOverlayPlayer ?: return
        if (!mainPlaying) {
            if (p.playWhenReady) p.pause()
            return
        }
        // Die Review-Tonspur ist bereits die fertige Mischung: Position = Videoposition
        val target = reviewPosMs
        val now = System.currentTimeMillis()
        val drift = kotlin.math.abs(p.currentPosition - target)
        // Nur nachziehen, wenn die Abweichung groß ist und der letzte Sprung lange genug her ist –
        // sonst entsteht eine Rückkopplung aus Springen und Anlaufen.
        val wasPlaying = p.playWhenReady
        if (p.playbackState == Player.STATE_ENDED) {
            // Spur zu Ende, Video läuft weiter (Schleife): einmal sauber neu aufsetzen
            if (now - lastOverlaySeekAt > 300) { p.seekTo(target); lastOverlaySeekAt = now }
            if (!wasPlaying) p.play()
            return
        }
        if (drift > 700 && now - lastOverlaySeekAt > 1500 && p.playbackState == Player.STATE_READY) {
            p.seekTo(target)
            lastOverlaySeekAt = now
        }
        if (!wasPlaying) {
            // Beim (Wieder-)Start exakt positionieren
            if (drift > 150 && p.playbackState == Player.STATE_READY) { p.seekTo(target); lastOverlaySeekAt = now }
            p.play()
        }
    }

    private fun exitReview() {
        main.removeCallbacks(undoExpire); undoExpire.run()
        inReview = false
        main.removeCallbacks(playbackTicker)
        player?.release(); player = null
        reviewOverlayPlayer?.release(); reviewOverlayPlayer = null
        reviewWavGeneration++   // laufendes Rendern verwerfen
        reviewWaitingForAudio = false
        bgExecutor.execute { TempFiles.purgeReviewMixes(cacheDir) }
        binding.review.playerView.player = null
        binding.review.root.visibility = android.view.View.GONE
        binding.previewView.visibility = android.view.View.VISIBLE
        binding.gestureView.visibility = android.view.View.VISIBLE
        disarmDelete()
        bindCamera()
        // Vorschau-Overlay-Player wieder vorbereiten (in der Review gestoppt)
        overlayPlayer?.let { if (it.playbackState == Player.STATE_IDLE) { it.prepare(); syncOverlayPlayer() } }
        syncTilePlayers()
        refreshUi()
    }

    private fun togglePlayback() {
        if (reviewWaitingForAudio) return
        val p = player ?: return
        if (p.isPlaying) {
            p.pause(); reviewOverlayPlayer?.pause()
            binding.review.playIcon.visibility = android.view.View.VISIBLE
        } else {
            p.play(); binding.review.playIcon.visibility = android.view.View.GONE
        }
    }

    /** Gesamtposition = Dauer aller vorherigen Segmente + Position im aktuellen. */
    private fun updateReviewPosition() {
        val p = player ?: return
        val idx = p.currentMediaItemIndex.coerceIn(0, (segments.size - 1).coerceAtLeast(0))
        val before = segments.take(idx).sumOf { it.durationMs }
        val pos = before + p.currentPosition.coerceAtLeast(0)
        val total = segments.sumOf { it.durationMs }
        syncReviewOverlayAudio(pos, p.isPlaying)
        binding.review.reviewBar.templates = templateIndices()
        binding.review.scrubBar.templateNames = segments.map { it.template }
        binding.review.reviewBar.updatePlayback(segments.map { it.durationMs }, pos, deleteArmed)
        binding.review.scrubBar.segmentsMs = segments.map { it.durationMs }
        binding.review.scrubBar.positionMs = pos
        binding.review.captionView.setTime(pos)
        if (!deleteArmed && !reviewWaitingForAudio) {
            val vol = overlayStore.videoOverlay()?.let { " · Overlay ${(it.volume * 100).toInt()} %" } ?: ""
            binding.review.reviewStatus.text = fmt(pos) + " / " + fmt(total) + " · " + resources.getQuantityString(R.plurals.segments, segments.size, segments.size) + vol
        }
    }

    private fun showExportDialog() {
        if (segments.isEmpty()) return
        disarmDelete()
        player?.pause()
        val bad = unreadableSegments()
        if (bad.isNotEmpty()) {
            if (reportUnreadable(bad)) {
                main.removeCallbacks(undoExpire); undoExpire.run()
                applySegmentOrder(segments.indices.filter { it !in bad })
            } else exitReview()
            return
        }
        val info = VideoConcat.inspect(segments[referenceSegment()].file)
        val recordedHeight = if (info.rotation == 90 || info.rotation == 270) info.width else info.height
        val totalSec = segments.sumOf { it.durationMs } / 1000.0
        var selectedIdxInit = 0
        val needsReencode = allAudioMixes().isNotEmpty() || captions.isNotEmpty() || reviewTexts.isNotEmpty() || segments.any { kotlin.math.abs(it.micGain - 1f) >= 0.01f } || segments.any { it.trimmed } || !isPro
        fun sizeText(bytes: Double) = if (bytes >= 1e9) "≈ %.1f GB".format(Locale.getDefault(), bytes / 1e9) else "≈ %.0f MB".format(Locale.getDefault(), bytes / 1e6)
        fun estimate(height: Int) = (Exporter.videoBitrateFor(height) + Exporter.AUDIO_BITRATE) / 8.0 * totalSec
        val originalSize = if (needsReencode) estimate(recordedHeight) else segments.sumOf { it.file.length() }.toDouble()
        val options = mutableListOf<Pair<String, Int?>>()
        val lockedIdx = HashSet<Int>()
        // Ohne Pro: alles wird neu kodiert (Wasserzeichen), höchstens 1080p
        if (isPro) options.add((getString(R.string.export_original) + "  " + sizeText(originalSize)) to null)
        listOf(2160 to "4K (2160p)", 1440 to "2K (1440p)", 1080 to "1080p", 720 to "720p", 480 to "480p")
            .filter { it.first <= recordedHeight && (isPro || it.first < recordedHeight || it.first <= 1080) }
            .forEach { (h, name) ->
                options.add((name + "  " + sizeText(estimate(h))) to h)
                if (!isPro && h > 1080) lockedIdx.add(options.lastIndex)
            }
        if (!isPro) {
            // Vorauswahl: erste freie Stufe
            selectedIdxInit = options.indexOfFirst { it.second != null && it.second!! <= 1080 }.coerceAtLeast(0)
        }

        val pad = (20 * resources.displayMetrics.density).toInt()
        var selectedIdx = selectedIdxInit
        val sec = Sections(this)
        sec.section(getString(R.string.export_resolution))
        val listView = android.widget.FrameLayout(this)
        lateinit var exportDlg: android.app.Dialog
        fun renderList() {
            listView.removeAllViews()
            listView.addView(Sections.radioList(this, options.map { it.first }, selectedIdx, lockedIdx, { exportDlg.dismiss(); showProSheet() }) { i -> selectedIdx = i; renderList() })
        }
        renderList()
        sec.custom(listView)
        sec.note(if (!isPro) getString(R.string.export_watermark_note) else getString(R.string.captions_export_note).takeIf { captions.isNotEmpty() } ?: getString(R.string.export_size_note))
        if (!isPro) sec.lockedRow(getString(R.string.export_no_watermark)) { exportDlg.dismiss(); showProSheet() }
        exportDlg = Sheet(this)
            .setTitle(R.string.export_title)
            .setSections(sec)
            .setPositiveButton(R.string.save) { _, _ ->
                val idx = selectedIdx
                runExport(options[idx].second, micGain)
            }
            .setNegativeButton(R.string.cancel) { _, _ -> player?.play() }
            .setOnCancelListener { player?.play() }
            .show()
    }

    /** Tatsächliche Dateigröße des exportierten Videos (für den Speichern-Dialog). */
    private fun exportedSizeLine(uri: Uri): String = try {
        contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            val bytes = pfd.statSize
            if (bytes > 0) "\n" + getString(R.string.export_actual_size, if (bytes >= 1e9) String.format(Locale.getDefault(), "%.2f GB", bytes / 1e9) else String.format(Locale.getDefault(), "%.0f MB", bytes / 1e6)) else ""
        } ?: ""
    } catch (_: Exception) { "" }

    /** Wasserzeichen „Made with BabaCut“ unten rechts (nur ohne Pro). */
    private fun watermarkSpec(): de.codinix.videoeditor.whisper.PostOverlaySpec? {
        if (isPro) return null
        val bmp = TextRenderer.render("Made with BabaCut", 0xE6FFFFFF.toInt(), 0x66000000)
        return de.codinix.videoeditor.whisper.PostOverlaySpec(bmp, 0.80f, 0.955f, 0.30f, 0f, Long.MAX_VALUE)
    }

    private fun runExport(targetHeight: Int?, micGain: Float = 1f) {
        val dialog: AlertDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.export_title)
            .setMessage(getString(R.string.export_running, 0))
            .setCancelable(false)
            .show()
        setControlsEnabled(false)
        // Speicher für den Export freimachen: Player der Review komplett freigeben
        main.removeCallbacks(playbackTicker)
        player?.release(); player = null
        reviewOverlayPlayer?.release(); reviewOverlayPlayer = null
        binding.review.playerView.player = null

        val ex = Exporter(this)
        ex.captions = captions.toList()
        ex.captionSettings = captionSettings.copy()
        ex.postOverlays = reviewTexts.map { it.spec() } + listOfNotNull(watermarkSpec())
        ex.micGains = segments.map { it.micGain }
        ex.hasTemplates = segments.any { it.template != null }
        ex.referenceIndex = referenceSegment()
        exporter = ex
        val audioMix = allAudioMixes()
        val progressRes = if (audioMix.isEmpty() && segments.all { kotlin.math.abs(it.micGain - 1f) < 0.01f })
            R.string.export_running else R.string.export_running_mix
        val listener = object : Exporter.Listener {
            override fun onProgress(percent: Int) {
                dialog.setMessage(getString(progressRes, percent))
            }
            override fun onDone(uri: Uri) {
                dialog.dismiss()
                ex.release(); exporter = null
                val keep = prefs.getInt("auto_backups", 3).let { if (isPro) it else minOf(it, 1) }
                val backedUp = keep > 0 && saveProjectAsDraft(auto = true)
                if (backedUp) {
                    drafts.pruneAuto(keep)
                } else {
                    segments.forEach { if (it.template == null) it.file.delete() }
                    segments.clear()
                    audioHistory.forEach { if (!MusicLibrary.isLibraryFile(this@MainActivity, it.file)) it.file.delete() }
                    audioHistory.clear()
                    captions.clear()
                    reviewTexts.clear()
                    captionSettings = loadDefaultCaptionSettings()
                    clearOverlays()
                    resetMosaic()
                }
                setControlsEnabled(true)
                if (inReview) exitReview() else refreshUi()
                Sheet(this@MainActivity)
                    .setTitle(R.string.saved_title)
                    .setMessage(getString(R.string.saved_msg) + exportedSizeLine(uri) + if (backedUp) "\n\n" + getString(R.string.backup_kept) else "")
                    .setPositiveButton(R.string.share) { _, _ -> shareVideo(uri) }
                    .setNegativeButton(R.string.ok, null)
                    .show()
            }
            override fun onError(message: String) {
                dialog.dismiss()
                ex.release(); exporter = null
                setControlsEnabled(true)
                if (inReview) { buildPlayer(); main.post(playbackTicker) }
                Sheet(this@MainActivity)
                    .setTitle(getString(R.string.error, ""))
                    .setMessage(message)
                    .setPositiveButton(R.string.ok, null)
                    .show()
            }
        }
        try { ex.exportClips(segments.map { it.clip() }, targetHeight, listener, audioMix, micGain) }
        catch (e: Exception) {
            Log.e(TAG, "Export starten fehlgeschlagen", e)
            CrashLog.note(this, "export start failed: $e")
            listener.onError(errorText(e, R.string.err_save_failed))
        }
    }

    private fun shareVideo(uri: Uri) {
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(android.content.Intent.createChooser(intent, getString(R.string.share)))
    }

    private fun confirmDiscard() {
        Sheet(this)
            .setTitle(R.string.discard_title)
            .setMessage(getString(R.string.discard_msg, segments.size))
            .setPositiveButton(R.string.discard) { _, _ ->
                activeRecording?.stop(); activeRecording = null
                segments.forEach { if (it.template == null) it.file.delete() }
                segments.clear()
                audioHistory.forEach { if (!MusicLibrary.isLibraryFile(this@MainActivity, it.file)) it.file.delete() }
                audioHistory.clear()
                captions.clear()
                reviewTexts.clear()
                captionSettings = loadDefaultCaptionSettings()
                resetMosaic()
                clearSession()
                clearOverlays()
                refreshUi()
            }
            .setNeutralButton(R.string.save_draft) { _, _ -> saveDraft() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---------------------------------------------------------------- Absturzschutz

    private val sessionFile by lazy { File(workDir, "session.json") }
    private val sessionImgDir by lazy { File(workDir, "session_img").apply { mkdirs() } }

    /**
     * Schreibt den Arbeitsstand (Segmente, Overlays, Kameraeinstellung) in eine Datei.
     * Nach einem Absturz wird daraus beim nächsten Start ein Entwurf.
     */
    private fun persistSession() {
        try {
            if (segments.isEmpty()) { sessionFile.delete(); return }
            val segs = org.json.JSONArray()
            segments.forEach { segs.put(org.json.JSONObject().put("path", it.file.absolutePath).put("durationMs", it.durationMs).put("micGain", it.micGain.toDouble())
                .put("inMs", it.inMs).put("srcDurationMs", it.srcDurationMs).put("template", it.template ?: "").put("autoPos", it.autoPos)) }
            val ovs = org.json.JSONArray()
            overlayStore.items.forEach { o ->
                val j = org.json.JSONObject()
                    .put("cx", o.cx.toDouble()).put("cy", o.cy.toDouble())
                    .put("widthFrac", o.widthFrac.toDouble()).put("rotationDeg", o.rotationDeg.toDouble())
                    .put("createdAtMs", o.createdAtMs)
                when (o) {
                    is ImageOverlay -> {
                        val png = File(sessionImgDir, "img_${o.id}.png")
                        if (!png.exists()) png.outputStream().use { o.bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                        j.put("type", "image").put("path", png.absolutePath)
                    }
                    is de.codinix.videoeditor.overlay.CameraOverlay -> j.put("type", "camera")
                        .put("shape", o.shape).put("border", o.border)
                    is TextOverlay -> j.put("type", "text").put("text", o.text)
                        .put("color", o.colorArgb).put("background", o.background)
                        .put("bgColor", o.bgColorArgb ?: org.json.JSONObject.NULL)
                    is VideoOverlay -> j.put("type", "video").put("path", o.file.absolutePath)
                        .put("volume", o.volume.toDouble()).put("startOffsetMs", o.startOffsetMs)
                        .put("isBackground", o.isBackground)
                        .put("events", eventsJson(o.events))
                }
                ovs.put(j)
            }
            val tracks = org.json.JSONArray()
            audioHistory.forEach { t ->
                tracks.put(org.json.JSONObject().put("path", t.file.absolutePath)
                    .put("startOffsetMs", t.startOffsetMs).put("endOffsetMs", t.endOffsetMs)
                    .put("volume", t.volume.toDouble()).put("durationMs", t.durationMs)
                    .put("events", eventsJson(t.timeline.map { VideoOverlay.Event(it.fromMs, it.gain, it.playing, it.seekMs) })))
            }
            val mosaicJson = if (mosaicActive) mosaic.toJson(mosaic.tiles.mapIndexed { i, t ->
                t.video?.file?.absolutePath ?: t.bitmap?.let { b ->
                    val png = File(sessionImgDir, "tile_${i}_${System.identityHashCode(b)}.png")
                    if (!png.exists()) png.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    png.absolutePath
                }
            }) else null
            val root = org.json.JSONObject()
                .put("templatesApplied", templatesApplied)
                .put("segments", segs).put("overlays", ovs).put("audioTracks", tracks)
                .put("music", musicLoop?.toJson() ?: org.json.JSONObject.NULL)
                .put("colorFilter", compositor.colorFilter)
                .put("mosaic", mosaicJson ?: org.json.JSONObject.NULL)
                .put("captions", de.codinix.videoeditor.whisper.Caption.listToJson(captions))
                .put("captionSettings", captionSettings.toJson())
                .put("reviewTexts", de.codinix.videoeditor.whisper.ReviewText.listToJson(reviewTexts))
                .put("lensFacing", lensFacing)
                .put("quality", preferredQuality?.let { label(it) } ?: org.json.JSONObject.NULL)
            sessionFile.writeText(root.toString())
        } catch (e: Exception) { Log.w(TAG, "Sitzung sichern fehlgeschlagen", e) }
    }

    private fun eventsJson(events: List<VideoOverlay.Event>): org.json.JSONArray {
        val a = org.json.JSONArray()
        events.forEach { a.put(org.json.JSONObject().put("atMs", it.atMs).put("gain", it.gain.toDouble()).put("playing", it.playing).put("seek", it.seekMs ?: org.json.JSONObject.NULL)) }
        return a
    }

    private fun clearSession() {
        sessionFile.delete()
        sessionImgDir.listFiles()?.forEach { it.delete() }
    }

    private fun recoverSessionIfAny() {
        try {
            // bis 1.3.2 lag die Sitzung im cacheDir
            val source = listOf(sessionFile, File(cacheDir, "session.json")).firstOrNull { it.exists() }
            if (source != null) {
                val info = drafts.recoverFromSession(org.json.JSONObject(source.readText()))
                if (info != null) Toast.makeText(this, R.string.recovered, Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) { Log.w(TAG, "Wiederherstellung fehlgeschlagen", e) }
        clearSession()
        // Was jetzt noch herumliegt, gehört niemandem mehr
        workDir.walkBottomUp().filter { it.isFile }.forEach { it.delete() }
        listOf("segments", "session_img", "overlay_videos").forEach { File(cacheDir, it).deleteRecursively() }
        File(cacheDir, "session.json").delete()
        cleanTemplates()
    }

    private fun showCrashReportIfAny() {
        val report = CrashLog.takeLast(this)?.let { CrashLog.localised(this, it) } ?: return
        val view = android.widget.ScrollView(this).apply {
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, 0, pad, 0)
            addView(android.widget.TextView(this@MainActivity).apply {
                text = report; textSize = 11f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextIsSelectable(true)
            })
        }
        Sheet(this)
            .setTitle(R.string.crash_title)
            .setMessage(R.string.crash_msg)
            .setView(view)
            .setPositiveButton(R.string.copy) { _, _ ->
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("crash", report))
                Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.ok, null)
            .show()
    }

    // ---------------------------------------------------------------- Entwürfe

    private fun saveDraft() {
        if (activeRecording != null) return
        if (segments.isEmpty()) {
            Toast.makeText(this, R.string.no_segments, Toast.LENGTH_SHORT).show(); return
        }
        if (saveProjectAsDraft(auto = false)) {
            Toast.makeText(this, R.string.draft_saved, Toast.LENGTH_SHORT).show()
            if (inReview) exitReview() else refreshUi()
        }
    }

    /**
     * Projekt vollständig in einen Entwurf verschieben (Segmente, Overlays, Ton, Untertitel, Mosaik,
     * Review-Texte) und den Arbeitszustand leeren. [auto] = Export-Sicherung.
     */
    private fun saveProjectAsDraft(auto: Boolean): Boolean {
        try {
            drafts.save(
                segments.map { it.file to it.durationMs },
                overlayStore.items.toList(),
                lensFacing,
                preferredQuality?.let { label(it) },
                audioHistory.map { DraftStore.AudioTrack(it.file, it.startOffsetMs, it.endOffsetMs, it.volume, it.durationMs,
                    it.timeline.map { t -> VideoOverlay.Event(t.fromMs, t.gain, t.playing, t.seekMs) }) },
                captions.toList(), captionSettings,
                if (mosaicActive) mosaic else null,
                reviewTexts.toList(),
                segments.map { it.micGain },
                auto,
                segments.map { DraftStore.Trim(it.inMs, it.srcDurationMs) },
                musicLoop?.toJson(),
                segments.map { s -> s.template?.let { DraftStore.TemplateRef(it, s.autoPos) } },
                templatesApplied
            )
            captions.clear(); reviewTexts.clear()
            segments.clear()   // vor allem anderen: die Dateien liegen jetzt im Entwurf
            setMusic(null, record = false)
            resetMosaic()
            audioHistory.clear()
            // Dateien der Video-Overlays wurden in den Entwurf verschoben – nur Player/Textur freigeben
            overlayStore.items.filterIsInstance<VideoOverlay>().forEach {
                overlayPlayer?.release(); overlayPlayer = null
                compositor.releaseVideoLayer(it.id)
            }
            overlayStore.clear()
            compositor.backgroundOverlayId = 0L
            setToolActive(binding.greenscreenButton, false)
            updateOverlayButtons(null)
            captionSettings = loadDefaultCaptionSettings()
            clearSession()
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Entwurf speichern fehlgeschlagen", e)
            Toast.makeText(this, getString(R.string.error, errorText(e, R.string.label_draft)), Toast.LENGTH_LONG).show()
            return false
        }
    }

    private fun showDrafts() {
        if (activeRecording != null || segments.isNotEmpty()) return
        val all = drafts.list()
        if (all.isEmpty()) {
            Toast.makeText(this, R.string.no_drafts, Toast.LENGTH_SHORT).show(); return
        }
        val manual = all.filter { !it.auto }
        val history = all.filter { it.auto }
        val fmtDate = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault())
        val dp = resources.displayMetrics.density
        val pad = (12 * dp).toInt()
        var current: List<DraftStore.Info> = if (manual.isNotEmpty() || history.isEmpty()) manual else history
        lateinit var dlg: android.app.Dialog

        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = current.size
            override fun getItem(i: Int) = current[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, convert: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                val info = current[i]
                val row = (convert as? android.widget.LinearLayout) ?: android.widget.LinearLayout(this@MainActivity).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(pad, pad / 2, pad, pad / 2)
                    addView(android.widget.ImageView(this@MainActivity).apply {
                        scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                        layoutParams = android.widget.LinearLayout.LayoutParams((54 * dp).toInt(), (96 * dp).toInt())
                        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 8 * dp; setColor(0xFF333340.toInt()) }
                        clipToOutline = true
                    })
                    addView(android.widget.LinearLayout(this@MainActivity).apply {
                        orientation = android.widget.LinearLayout.VERTICAL
                        setPadding(pad, 0, 0, 0)
                        addView(android.widget.TextView(this@MainActivity).apply { textSize = 16f })
                        addView(android.widget.TextView(this@MainActivity).apply { textSize = 13f; alpha = 0.7f })
                    })
                }
                val img = row.getChildAt(0) as android.widget.ImageView
                val texts = row.getChildAt(1) as android.widget.LinearLayout
                if (info.thumb.exists()) img.setImageBitmap(BitmapFactory.decodeFile(info.thumb.absolutePath)) else img.setImageDrawable(null)
                (texts.getChildAt(0) as android.widget.TextView).text = fmtDate.format(info.createdAt)
                val base = resources.getQuantityString(R.plurals.segments, info.segmentCount, info.segmentCount) + " · " + fmt(info.durationMs)
                (texts.getChildAt(1) as android.widget.TextView).text = if (info.auto) {
                    val daysLeft = (7 - (System.currentTimeMillis() - info.createdAt) / 86_400_000L).coerceAtLeast(0)
                    base + " · " + String.format(Locale.getDefault(), "%.1f GB", info.sizeBytes / 1e9) + " · " + getString(R.string.backup_days_left, daysLeft)
                } else base
                return row
            }
        }
        val listView = android.widget.ListView(this).apply {
            this.adapter = adapter
            divider = null
            setOnItemClickListener { _, _, which, _ -> dlg.dismiss(); askDraftAction(current[which]) }
        }
        val empty = android.widget.TextView(this).apply {
            text = getString(R.string.history_empty); textSize = 14f; alpha = 0.7f; gravity = android.view.Gravity.CENTER
            setPadding(pad, pad * 3, pad, pad * 3); visibility = android.view.View.GONE
        }
        val tabs = com.google.android.material.tabs.TabLayout(this).apply {
            addTab(newTab().setIcon(R.drawable.ic_save).setText(R.string.drafts))
            addTab(newTab().setIcon(R.drawable.ic_history).setText(R.string.history))
            tabGravity = com.google.android.material.tabs.TabLayout.GRAVITY_FILL
            setSelectedTabIndicatorColor(Sheet.ACCENT)
            setTabTextColors(0xFF9A9BA6.toInt(), 0xFFFFFFFF.toInt())
            tabIconTint = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()), intArrayOf(0xFFFFFFFF.toInt(), 0xFF9A9BA6.toInt()))
            setBackgroundColor(0x00000000)
            addOnTabSelectedListener(object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab) {
                    current = if (tab.position == 0) manual else history
                    adapter.notifyDataSetChanged()
                    empty.visibility = if (current.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
                    empty.text = getString(if (tab.position == 0) R.string.no_drafts else R.string.history_empty)
                    listView.visibility = if (current.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
                }
                override fun onTabUnselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}
                override fun onTabReselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}
            })
        }
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(tabs)
            addView(listView, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(empty)
        }
        dlg = Sheet(this)
            .setTitle(R.string.drafts)
            .setTall(true)
            .setView(box)
            .create()
        dlg.show()
        if (current === history) tabs.selectTab(tabs.getTabAt(1)) else { empty.visibility = if (manual.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE }
    }

    private fun askDraftAction(info: DraftStore.Info) {
        Sheet(this)
            .setTitle(R.string.drafts)
            .setMessage(getString(R.string.draft_item,
                java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(info.createdAt),
                info.segmentCount, fmt(info.durationMs)))
            .setPositiveButton(R.string.open) { _, _ -> loadDraft(info) }
            .setNeutralButton(R.string.delete) { _, _ -> drafts.delete(info) }
            .setNegativeButton(if (info.auto) R.string.backup_keep else R.string.cancel) { _, _ ->
                if (info.auto) { drafts.keep(info); Toast.makeText(this, R.string.backup_kept_toast, Toast.LENGTH_SHORT).show() }
            }
            .show()
    }

    private fun loadDraft(info: DraftStore.Info) {
        try {
            val loaded = drafts.load(info, segmentDir)
            segments.clear()
            loaded.segments.forEachIndexed { i, (f, d) ->
                val t = loaded.trims.getOrNull(i)
                segments.add(Segment(f, d, loaded.micGains.getOrNull(i) ?: 1f, t?.inMs ?: 0L, t?.srcDurationMs ?: d,
                    loaded.templates.getOrNull(i)?.name, loaded.templates.getOrNull(i)?.autoPos ?: 0))
            }
            templatesApplied = loaded.templatesApplied
            clearOverlays()
            loaded.overlays.forEach { overlayStore.add(it) }
            captions.clear(); captions.addAll(loaded.captions)
            reviewTexts.clear(); reviewTexts.addAll(loaded.reviewTexts)
            captionSettings = clampCaptionSettings(loaded.captionSettings)
            mosaic = loaded.mosaic ?: de.codinix.videoeditor.overlay.Mosaic(de.codinix.videoeditor.overlay.Mosaic.LAYOUT_NONE)
            binding.tileVideoButton.setOnClickListener {
            if (mosaic.selected >= 0 && requirePro()) { hintFileBrowser(); pickTileVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }
        }
        binding.tileVideoButton.setOnLongClickListener { if (mosaic.selected >= 0 && requirePro()) openVideoDocument(VideoTarget.TILE); true }
        binding.addVideoButton.setOnLongClickListener { openVideoDocument(VideoTarget.OVERLAY); true }
        binding.greenscreenButton.setOnLongClickListener {
            if (!greenscreenActive && !mosaicActive && activeRecording == null && requirePro()) openVideoDocument(VideoTarget.BACKGROUND); true
        }
        binding.tileSoundButton.setOnClickListener {
            mosaic.tiles.getOrNull(mosaic.selected)?.video?.let { showVolumeDialog(it) }
        }
        binding.gestureView.mosaic = mosaic
            publishMosaic(); updateTileButtons()
            audioHistory.clear()
            loaded.audioTracks.forEach { audioHistory.add(AudioTrackEntry(it.file, it.startOffsetMs, it.endOffsetMs, it.volume, it.durationMs,
                it.events.map { e -> OverlayAudioRenderer.Segment(e.atMs, e.gain, e.playing, e.seekMs) })) }
            overlayStore.selectedId = null
            overlayStore.videoOverlay()?.let { attachVideoOverlay(it) }
            applyGreenscreenState()
            updateOverlayButtons(null)
            setMusic(MusicLoop.fromJson(loaded.music), record = false)

            // Kameraeinstellungen wiederherstellen, damit neue Segmente zu den alten passen
            lensFacing = loaded.lensFacing
            preferredQuality = QUALITY_ORDER.firstOrNull { label(it) == loaded.qualityLabel }
            bindCamera()

            binding.gestureView.invalidate()
            refreshUi()
            persistSession()
            Toast.makeText(this, R.string.draft_loaded, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.e(TAG, "Entwurf laden fehlgeschlagen", e)
            Toast.makeText(this, getString(R.string.error, errorText(e, R.string.label_draft)), Toast.LENGTH_LONG).show()
        }
    }

    // ---------------------------------------------------------------- UI

    private fun setControlsEnabled(enabled: Boolean) {
        listOf(binding.recordButton, binding.flipButton, binding.qualityButton,
            binding.deleteButton, binding.finishButton).forEach {
            it.isEnabled = enabled
            it.alpha = if (enabled) 1f else 0.4f
        }
    }

    private fun refreshUi() {
        if (inReview) return
        val recording = activeRecording != null
        binding.recordButton.isSelected = recording
        binding.recordButton.contentDescription = getString(if (recording) R.string.stop else R.string.record)

        val total = segments.sumOf { it.durationMs } + liveDurationMs
        binding.statusText.text = when {
            recording -> getString(R.string.recording, fmt(total))
            segments.isEmpty() -> getString(R.string.ready)
            else -> getString(R.string.paused_label) + " · " + resources.getQuantityString(R.plurals.segments, segments.size, segments.size) + " · " + fmt(total)
        }
        binding.segmentBar.templates = templateIndices()
        binding.segmentBar.update(segments.map { it.durationMs }, liveDurationMs, deleteArmed)
        if (templateSlot >= 0 && !recording) binding.statusText.text =
            getString(R.string.template_rec_status, templateName(templateSlot), fmt(total)) + "   ✕"
        binding.segmentBar.limitMs = maxTotalMs
        val remaining = maxTotalMs - currentTotalMs()
        binding.segmentBar.warnLevel = when { remaining <= 30_000 -> 2; remaining <= 60_000 -> 1; else -> 0 }

        binding.draftsButton.visibility =
            if (segments.isEmpty() && !recording && templateSlot < 0) android.view.View.VISIBLE else android.view.View.GONE

        // Während der Aufnahme sind Auflösung, Löschen und Fertig gesperrt (Kamera-Wechsel nicht).
        listOf(binding.qualityButton, binding.deleteButton, binding.finishButton).forEach {
            it.alpha = if (recording) 0.35f else 1f
        }
        // Während der Aufnahme wird die Löschtaste zum Play/Pause-Knopf fürs Overlay-Video
        val vo = overlayStore.videoOverlay()
        binding.deleteButton.setImageResource(R.drawable.ic_backspace)
        binding.deleteButton.contentDescription = getString(R.string.delete_last)
        binding.gestureView.showIdleMarkers = !recording && anyLiveVideo()
    }

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        return String.format(Locale.getDefault(), "%d:%02d", s / 60, s % 60)
    }

    private fun label(q: Quality) = when (q) {
        Quality.UHD -> "4K"
        Quality.FHD -> "1080p"
        Quality.HD -> "720p"
        Quality.SD -> "480p"
        else -> "?"
    }

    override fun onStop() {
        super.onStop()
        // Laufende Aufnahme beim Verlassen beenden; das Segment bleibt erhalten.
        if (activeRecording != null) stoppedInBackground = true
        activeRecording?.stop()
        activeRecording = null
        player?.pause()
        reviewOverlayPlayer?.pause()
        overlayPlayer?.pause()
        musicPlayer?.pause()
        tilePlayers.values.forEach { it.pause() }
    }

    private var stoppedInBackground = false

    override fun onStart() {
        super.onStart()
        if (videoCapture == null && hasAllPermissions()) { binding.statusText.text = getString(R.string.ready); startCamera() }
        if (stoppedInBackground) { stoppedInBackground = false; Toast.makeText(this, R.string.recording_paused_background, Toast.LENGTH_LONG).show() }
        if (!inReview) {
            overlayPlayer?.let { if (it.playbackState == Player.STATE_IDLE) it.prepare() }
            tilePlayers.values.forEach { if (it.playbackState == Player.STATE_IDLE) it.prepare() }
            overlayStore.videoOverlay()?.let { o -> overlayPlayer?.seekTo(o.sourcePositionAt(currentTotalMs())) }
            syncTilePlayers()
            musicLoop?.let { m -> musicPlayer?.let { if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.seekTo(m.sourcePositionAt(currentTotalMs())) } }
        }
        if (inReview) { player?.play(); binding.review.playIcon.visibility = android.view.View.GONE }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!::compositor.isInitialized) return   // doppelte Instanz, siehe onCreate
        main.removeCallbacks(playbackTicker)
        player?.release(); player = null
        reviewOverlayPlayer?.release(); reviewOverlayPlayer = null
        exporter?.release()
        overlayPlayer?.release(); overlayPlayer = null
        musicPlayer?.release(); musicPlayer = null
        tilePlayers.values.forEach { it.release() }; tilePlayers.clear()
        pro.release()
        compositor.release()
        whisperExecutor.shutdown()
        bgExecutor.shutdown()
    }

    companion object {
        private const val TAG = "VideoEditor"
        /** Gesamtlänge einer Aufnahme (Produktlimit, wie TikTok-Kurzvideos). */
        const val MAX_TOTAL_MS = 10 * 60_000L
        private val QUALITY_ORDER = listOf(Quality.UHD, Quality.FHD, Quality.HD, Quality.SD)
    }
}
