package com.bubbl.reader

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PointF
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ReaderActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_SOURCE = "com.bubbl.reader.SOURCE"
        private const val EXTRA_FOLDER = "com.bubbl.reader.FOLDER"
        private const val CHROME_FADE_MS = 180L
        private const val CHROME_HIDE_DELAY_MS = 2500L

        /** Uri de origem e flag de pasta vão no Intent p/ reabrir após a morte do processo. */
        fun intent(ctx: Context, source: Uri, folder: Boolean): Intent =
            Intent(ctx, ReaderActivity::class.java)
                .putExtra(EXTRA_SOURCE, source.toString())
                .putExtra(EXTRA_FOLDER, folder)
    }

    private lateinit var pager: ViewPager2
    private lateinit var chromeTop: View
    private lateinit var chromeBottom: View
    private lateinit var dimmerOverlay: View
    private lateinit var previewBox: View
    private lateinit var previewImage: ImageView
    private lateinit var label: TextView
    private lateinit var slider: Slider
    private lateinit var btnDirection: ImageButton
    private lateinit var loading: View
    private lateinit var overlay: View
    private lateinit var balloonImage: ImageView
    private var balloonBmp: Bitmap? = null
    private var activePageView: SubsamplingScaleImageView? = null
    private var activePageUri: Uri? = null
    private var activeBalloonRect: Rect? = null

    private var chromeVisible = true
    private var hideChromeJob: Job? = null
    private var isDraggingSlider = false
    private var previewJob: Job? = null
    private var previewBmp: Bitmap? = null
    private var settingsDialog: BottomSheetDialog? = null

    private var key: String? = null
    private var pages: List<Uri> = emptyList()
    private var rtl = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_reader)
        goImmersive()

        pager = findViewById(R.id.pager)
        chromeTop = findViewById(R.id.chromeTop)
        chromeBottom = findViewById(R.id.chromeBottom)
        dimmerOverlay = findViewById(R.id.dimmerOverlay)
        previewBox = findViewById(R.id.previewBox)
        previewImage = findViewById(R.id.previewImage)
        label = findViewById(R.id.pageLabel)
        slider = findViewById(R.id.pageSlider)
        btnDirection = findViewById(R.id.btnDirection)
        loading = findViewById(R.id.loading)
        overlay = findViewById(R.id.balloonOverlay)
        balloonImage = findViewById(R.id.balloonImage)
        // barras escondidas, mas o recorte da câmera ainda pode cobrir o chrome
        val cutout = WindowInsetsCompat.Type.displayCutout()
        chromeTop.padForInsets(cutout, bottom = false)
        chromeBottom.padForInsets(cutout, top = false)
        applyDisplaySettings()
        val overlayDetector = GestureDetector(this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    onOverlayTap(e.x, e.y)
                    return true
                }
            })
        overlay.setOnTouchListener { _, ev -> overlayDetector.onTouchEvent(ev) }
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.btnSettings).setOnClickListener { showSettingsSheet() }

        // Back fecha o overlay antes de sair
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (overlay.visibility == View.VISIBLE) hideBalloon()
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
            }
        })

        val source = intent.getStringExtra(EXTRA_SOURCE)
        val folder = intent.getBooleanExtra(EXTRA_FOLDER, false)
        key = source
        val held = BookHolder.pages
        when {
            held.isNotEmpty() && (source == null || source == BookHolder.source) -> setup(held)
            source != null -> reload(Uri.parse(source), folder)
            else -> finish()
        }
    }

    /** Processo morreu (BookHolder vazio): recarrega o livro a partir dos extras. */
    private fun reload(source: Uri, folder: Boolean) {
        key?.let { k -> ReadingStore.get(this, k)?.let { setTitleText(it.title) } }
        loading.visibility = View.VISIBLE
        lifecycleScope.launch {
            val loaded = try {
                withContext(Dispatchers.IO) {
                    if (folder) PageLoader.loadFolder(this@ReaderActivity, source)
                    else PageLoader.load(this@ReaderActivity, source)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                null
            }
            loading.visibility = View.GONE
            if (loaded.isNullOrEmpty()) {
                Toast.makeText(this@ReaderActivity, R.string.reopen_failed, Toast.LENGTH_LONG).show()
                finish()
                return@launch
            }
            BookHolder.pages = loaded
            BookHolder.source = source.toString()
            setup(loaded)
        }
    }

    private fun setup(pages: List<Uri>) {
        this.pages = pages
        val entry = key?.let { ReadingStore.get(this, it) }
        setTitleText(BookHolder.title.ifEmpty { entry?.title.orEmpty() })
        val start = Recents.clampPage(entry?.page ?: 0, pages.size)
        rtl = entry?.rtl ?: false
        // direção antes do adapter: o ViewPager2 já nasce no sentido certo
        pager.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        updateDirectionButton()
        btnDirection.visibility = View.VISIBLE
        btnDirection.setOnClickListener {
            toggleDirection()
            if (chromeVisible) scheduleAutoHide()
        }

        pager.adapter = PageAdapter(pages) { view, uri, sx, sy -> onTap(view, uri, sx, sy) }

        if (pages.size < 2) {
            slider.visibility = View.GONE
        } else {
            slider.valueFrom = 1f
            slider.valueTo = pages.size.toFloat()
            slider.value = PageSlider.valueFor(start, pages.size, rtl)
            slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {
                    isDraggingSlider = true
                    cancelAutoHide()
                    positionPreviewBox()
                    loadSliderPreview(PageSlider.indexFor(slider.value, pages.size, rtl))
                }

                override fun onStopTrackingTouch(slider: Slider) {
                    isDraggingSlider = false
                    hideSliderPreview()
                    if (chromeVisible) scheduleAutoHide()
                }
            })
            slider.addOnChangeListener { _, value, fromUser ->
                if (fromUser) {
                    val target = PageSlider.indexFor(value, pages.size, rtl)
                    pager.setCurrentItem(target, false)
                    if (isDraggingSlider) loadSliderPreview(target)
                }
            }
        }

        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                if (overlay.visibility == View.VISIBLE) hideBalloon()
                activePageView = null
                activePageUri = null
                activeBalloonRect = null
                updateChrome(position)
                savePage(position)
                if (chromeVisible && !isDraggingSlider) scheduleAutoHide()
            }
        })
        pager.setCurrentItem(start, false)
        updateChrome(start)
        scheduleAutoHide()
    }

    private fun updateChrome(position: Int) {
        label.text = getString(R.string.page_counter, position + 1, pages.size)
        if (pages.size >= 2) slider.value = PageSlider.valueFor(position, pages.size, rtl)
    }

    /** Alterna LTR/RTL (mangá), persistido por livro; mantém a página atual. */
    private fun toggleDirection() {
        rtl = !rtl
        key?.let { ReadingStore.setRtl(this, it, rtl) }
        val current = pager.currentItem
        pager.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        // força o RecyclerView interno a refazer o layout no novo sentido, na mesma página
        (pager.getChildAt(0) as? RecyclerView)?.scrollToPosition(current)
        updateChrome(current)
        updateDirectionButton()
        Toast.makeText(
            this,
            if (rtl) R.string.direction_changed_rtl else R.string.direction_changed_ltr,
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun updateDirectionButton() {
        // o ícone aponta para a direita; em RTL é espelhado
        btnDirection.scaleX = if (rtl) -1f else 1f
        btnDirection.contentDescription =
            getString(if (rtl) R.string.direction_rtl else R.string.direction_ltr)
    }

    private fun savePage(position: Int = pager.currentItem) {
        val k = key ?: return
        if (pages.isEmpty()) return
        ReadingStore.savePage(this, k, position)
    }

    private fun setTitleText(t: String) {
        findViewById<TextView>(R.id.title).text = t
    }

    override fun onPause() {
        super.onPause()
        savePage()
    }

    /** Toque numa página: tenta isolar o balão; se não achar, zoom no ponto. */
    private fun onTap(view: SubsamplingScaleImageView, uri: Uri, sx: Float, sy: Float) {
        activePageView = view
        activePageUri = uri
        val srcW = view.sWidth
        val srcH = view.sHeight
        lifecycleScope.launch {
            val det = withContext(Dispatchers.Default) {
                BalloonDetector.detect(contentResolver, uri, sx, sy, srcW, srcH)
            }
            val bmp: Bitmap? = if (det != null) withContext(Dispatchers.IO) {
                BalloonDetector.shapedCrop(contentResolver, uri, det)
            } else null

            // Ignora resultado se o usuário já mudou de página durante a detecção
            if (activePageUri != uri) {
                bmp?.recycle()
                return@launch
            }

            // Toque único amplia o balão; sem balão alterna o chrome do leitor.
            // Zoom normal do documento = toque duplo (tratado pelo SubsamplingScaleImageView).
            if (bmp != null && det != null) {
                activeBalloonRect = det.rect
                showBalloon(view, det.rect, bmp)
            } else {
                toggleChrome()
            }
        }
    }

    /** Toque com overlay aberto: pula direto p/ outro balão ou fecha se tocar no atual/vazio. */
    private fun onOverlayTap(vx: Float, vy: Float) {
        val view = activePageView
        val uri = activePageUri
        if (view == null || uri == null || !view.isReady || isInsideBalloonImage(vx, vy)) {
            hideBalloon()
            return
        }
        val pt = view.viewToSourceCoord(vx, vy)
        if (pt == null) {
            hideBalloon()
            return
        }
        val srcW = view.sWidth
        val srcH = view.sHeight
        val currentRect = activeBalloonRect
        lifecycleScope.launch {
            val det = withContext(Dispatchers.Default) {
                BalloonDetector.detect(contentResolver, uri, pt.x, pt.y, srcW, srcH)
            }
            if (det != null && det.rect != currentRect) {
                val bmp = withContext(Dispatchers.IO) {
                    BalloonDetector.shapedCrop(contentResolver, uri, det)
                }
                if (bmp != null) {
                    activeBalloonRect = det.rect
                    showBalloon(view, det.rect, bmp)
                    return@launch
                }
            }
            hideBalloon()
        }
    }

    private fun isInsideBalloonImage(vx: Float, vy: Float): Boolean {
        val cx = balloonImage.left + balloonImage.width / 2f + balloonImage.translationX
        val cy = balloonImage.top + balloonImage.height / 2f + balloonImage.translationY
        val halfW = balloonImage.width * balloonImage.scaleX / 2f
        val halfH = balloonImage.height * balloonImage.scaleY / 2f
        return vx in (cx - halfW)..(cx + halfW) && vy in (cy - halfH)..(cy + halfH)
    }

    /** Posiciona o balão sobre onde ele está na página e infla ~2x mantendo dentro da tela. */
    private fun showBalloon(view: SubsamplingScaleImageView, rect: Rect, bmp: Bitmap) {
        val tl = view.sourceToViewCoord(rect.left.toFloat(), rect.top.toFloat())
        val br = view.sourceToViewCoord(rect.right.toFloat(), rect.bottom.toFloat())
        if (tl == null || br == null) { bmp.recycle(); return }

        val p = BalloonLayout.place(
            tl.x, tl.y, br.x, br.y,
            overlay.width.takeIf { it > 0 } ?: view.width,
            overlay.height.takeIf { it > 0 } ?: view.height
        )
        val lp = balloonImage.layoutParams as FrameLayout.LayoutParams
        lp.gravity = Gravity.TOP or Gravity.START
        lp.width = p.width
        lp.height = p.height
        lp.leftMargin = p.left
        lp.topMargin = p.top
        balloonImage.layoutParams = lp

        balloonBmp?.recycle()
        balloonBmp = bmp
        balloonImage.setImageBitmap(bmp)
        balloonImage.scaleX = 1f
        balloonImage.scaleY = 1f
        balloonImage.translationX = 0f
        balloonImage.translationY = 0f

        overlay.animate().cancel()
        balloonImage.animate().cancel()
        val wasVisible = overlay.visibility == View.VISIBLE && overlay.alpha > 0.5f
        overlay.visibility = View.VISIBLE
        if (!wasVisible) {
            overlay.alpha = 0f
            overlay.animate().alpha(1f).setDuration(120).start()
        } else {
            overlay.alpha = 1f
        }
        // infla no centro do próprio balão e desloca se encostar na borda da tela
        balloonImage.animate()
            .scaleX(p.scale).scaleY(p.scale)
            .translationX(p.translationX).translationY(p.translationY)
            .setDuration(260).setInterpolator(OvershootInterpolator(1.4f)).start()
    }

    private fun hideBalloon() {
        activeBalloonRect = null
        balloonImage.animate()
            .scaleX(1f).scaleY(1f)
            .translationX(0f).translationY(0f)
            .setDuration(150).withEndAction {
                overlay.visibility = View.GONE
                balloonImage.setImageDrawable(null)
                balloonBmp?.recycle()
                balloonBmp = null
            }.start()
        overlay.animate().alpha(0f).setDuration(150).start()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (pages.isNotEmpty()) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    if (overlay.visibility == View.VISIBLE) hideBalloon()
                    pager.currentItem = (pager.currentItem + 1).coerceAtMost(pages.lastIndex)
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    if (overlay.visibility == View.VISIBLE) hideBalloon()
                    pager.currentItem = (pager.currentItem - 1).coerceAtLeast(0)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive()
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelAutoHide()
        settingsDialog?.dismiss()
        settingsDialog = null
        previewJob?.cancel()
        previewJob = null
        previewImage.setImageDrawable(null)
        previewBmp?.recycle()
        previewBmp = null
        balloonBmp?.recycle()
        balloonBmp = null
    }

    private fun toggleChrome() = setChromeVisible(!chromeVisible)

    private fun setChromeVisible(visible: Boolean) {
        chromeVisible = visible
        cancelAutoHide()
        if (visible) {
            showBar(chromeTop)
            showBar(chromeBottom)
            scheduleAutoHide()
        } else {
            hideBar(chromeTop)
            hideBar(chromeBottom)
        }
    }

    private fun showBar(v: View) {
        v.animate().cancel()
        if (v.visibility != View.VISIBLE) {
            v.alpha = 0f
            v.visibility = View.VISIBLE
        }
        v.animate().alpha(1f).setDuration(CHROME_FADE_MS).start()
    }

    private fun hideBar(v: View) {
        v.animate().cancel()
        if (v.visibility != View.VISIBLE) return
        v.animate().alpha(0f).setDuration(CHROME_FADE_MS).withEndAction {
            v.visibility = View.GONE
        }.start()
    }

    private fun scheduleAutoHide() {
        cancelAutoHide()
        hideChromeJob = lifecycleScope.launch {
            delay(CHROME_HIDE_DELAY_MS)
            if (!isDraggingSlider && settingsDialog?.isShowing != true) {
                setChromeVisible(false)
            }
        }
    }

    private fun cancelAutoHide() {
        hideChromeJob?.cancel()
        hideChromeJob = null
    }

    /** Aplica brilho da janela, filtro escuro e manutenção de tela ligada. */
    private fun applyDisplaySettings() {
        val brightness = ReaderPrefs.brightness(this)
        val lp = window.attributes
        if (lp.screenBrightness != brightness) {
            lp.screenBrightness = brightness
            window.attributes = lp
        }
        // Espelha no diálogo aberto para pré-visualizar o brilho ao vivo
        settingsDialog?.window?.let { w ->
            val wlp = w.attributes
            if (wlp.screenBrightness != brightness) {
                wlp.screenBrightness = brightness
                w.attributes = wlp
            }
        }

        val dimmer = ReaderPrefs.dimmer(this)
        dimmerOverlay.alpha = dimmer
        dimmerOverlay.visibility = if (dimmer > 0f) View.VISIBLE else View.GONE

        if (ReaderPrefs.keepScreenOn(this)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun showSettingsSheet() {
        cancelAutoHide()
        settingsDialog?.dismiss()

        val dialog = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.sheet_reader_settings, null)
        dialog.setContentView(view)

        val switchRtl = view.findViewById<MaterialSwitch>(R.id.switchRtl)
        switchRtl.isEnabled = pages.isNotEmpty()
        switchRtl.isChecked = rtl
        switchRtl.setOnCheckedChangeListener { _, checked ->
            if (checked != rtl && pages.isNotEmpty()) toggleDirection()
        }

        val switchAuto = view.findViewById<MaterialSwitch>(R.id.switchAutoBrightness)
        val sliderBrightness = view.findViewById<Slider>(R.id.sliderBrightness)
        val currentBrightness = ReaderPrefs.brightness(this)
        val isAuto = currentBrightness < 0f
        switchAuto.isChecked = isAuto
        sliderBrightness.isEnabled = !isAuto
        sliderBrightness.value = if (isAuto) 0.5f else currentBrightness.coerceIn(
            ReaderPrefs.MIN_BRIGHTNESS,
            ReaderPrefs.MAX_BRIGHTNESS
        )
        switchAuto.setOnCheckedChangeListener { _, checked ->
            sliderBrightness.isEnabled = !checked
            val next = if (checked) ReaderPrefs.BRIGHTNESS_AUTO else sliderBrightness.value
            ReaderPrefs.setBrightness(this, next)
            applyDisplaySettings()
        }
        sliderBrightness.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                if (switchAuto.isChecked) switchAuto.isChecked = false
                ReaderPrefs.setBrightness(this, value)
                applyDisplaySettings()
            }
        }

        val sliderDimmer = view.findViewById<Slider>(R.id.sliderDimmer)
        sliderDimmer.value = ReaderPrefs.dimmer(this)
        sliderDimmer.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                ReaderPrefs.setDimmer(this, value)
                applyDisplaySettings()
            }
        }

        val switchKeepScreenOn = view.findViewById<MaterialSwitch>(R.id.switchKeepScreenOn)
        switchKeepScreenOn.isChecked = ReaderPrefs.keepScreenOn(this)
        switchKeepScreenOn.setOnCheckedChangeListener { _, checked ->
            ReaderPrefs.setKeepScreenOn(this, checked)
            applyDisplaySettings()
        }

        bindDisplaySwitch(view, R.id.switchCropBorders, ReaderPrefs::cropBorders, ReaderPrefs::setCropBorders)
        bindDisplaySwitch(view, R.id.switchDoublePage, ReaderPrefs::doublePage, ReaderPrefs::setDoublePage)
        bindDisplaySwitch(view, R.id.switchSpreadShift, ReaderPrefs::spreadShift, ReaderPrefs::setSpreadShift)
        bindDisplaySwitch(view, R.id.switchWebtoon, ReaderPrefs::webtoon, ReaderPrefs::setWebtoon)

        dialog.setOnDismissListener {
            if (settingsDialog === dialog) settingsDialog = null
            if (chromeVisible) scheduleAutoHide()
        }
        settingsDialog = dialog
        dialog.show()
        applyDisplaySettings()
    }

    private fun bindDisplaySwitch(
        root: View,
        id: Int,
        getter: (Context) -> Boolean,
        setter: (Context, Boolean) -> Unit
    ) {
        val sw = root.findViewById<MaterialSwitch>(id)
        sw.isChecked = getter(this)
        sw.setOnCheckedChangeListener { _, checked ->
            setter(this, checked)
            onDisplayModeChanged()
        }
    }

    private fun onDisplayModeChanged() { /* integrado na fase 2 */ }

    private fun positionPreviewBox() {
        val lp = previewBox.layoutParams as FrameLayout.LayoutParams
        val bottomPad = (chromeBottom.height - dp(8)).coerceAtLeast(dp(16))
        if (lp.bottomMargin != bottomPad) {
            lp.bottomMargin = bottomPad
            previewBox.layoutParams = lp
        }
    }

    private fun loadSliderPreview(index: Int) {
        val uri = pages.getOrNull(index) ?: return
        previewJob?.cancel()
        val targetSize = dp(160)
        previewJob = lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                decodeSampledBitmap(uri, targetSize)
            }
            if (!isActive || !isDraggingSlider) {
                bmp?.recycle()
                return@launch
            }
            if (bmp != null) {
                val old = previewBmp
                previewImage.setImageBitmap(bmp)
                previewBmp = bmp
                old?.recycle()
                previewBox.visibility = View.VISIBLE
            }
        }
    }

    private fun hideSliderPreview() {
        previewJob?.cancel()
        previewJob = null
        previewBox.visibility = View.GONE
        previewImage.setImageDrawable(null)
        previewBmp?.recycle()
        previewBmp = null
    }

    private fun decodeSampledBitmap(uri: Uri, targetSize: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            } ?: return null
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val opts = BitmapFactory.Options().apply {
                inSampleSize = ReaderPrefs.calculateInSampleSize(
                    bounds.outWidth,
                    bounds.outHeight,
                    targetSize,
                    targetSize
                )
            }
            contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun goImmersive() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private class PageAdapter(
        private val pages: List<Uri>,
        private val onTap: (SubsamplingScaleImageView, Uri, Float, Float) -> Unit
    ) : RecyclerView.Adapter<PageAdapter.VH>() {

        class VH(val image: SubsamplingScaleImageView) : RecyclerView.ViewHolder(image)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_page, parent, false) as SubsamplingScaleImageView
            attachTap(v)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.image.recycle()
            holder.image.tag = pages[position]
            holder.image.setImage(ImageSource.uri(pages[position]))
        }

        override fun getItemCount() = pages.size

        override fun onViewRecycled(holder: VH) {
            holder.image.recycle()
        }

        @SuppressLint("ClickableViewAccessibility")
        private fun attachTap(view: SubsamplingScaleImageView) {
            view.setOnImageEventListener(object : SubsamplingScaleImageView.DefaultOnImageEventListener() {
                override fun onReady() {
                    view.maxScale = view.minScale * 5f
                    view.setDoubleTapZoomScale(view.minScale * 2.8f)
                }
            })

            val detector = GestureDetector(view.context,
                object : GestureDetector.SimpleOnGestureListener() {
                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                        if (!view.isReady) return false
                        val p: PointF = view.viewToSourceCoord(e.x, e.y) ?: return false
                        val uri = view.tag as? Uri ?: return false
                        onTap(view, uri, p.x, p.y)
                        return true
                    }
                })

            view.setOnTouchListener { _, ev -> detector.onTouchEvent(ev); false }
        }
    }
}
