package com.bubbl.reader

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Point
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
import android.view.accessibility.AccessibilityManager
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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.decoder.CompatDecoderFactory
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageDecoder
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageRegionDecoder
import com.google.android.material.bottomsheet.BottomSheetBehavior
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
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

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

        @SuppressLint("ClickableViewAccessibility")
        private fun configurePagedView(
            view: SubsamplingScaleImageView,
            onTap: (SubsamplingScaleImageView, Uri, Float, Float) -> Unit
        ) {
            view.setOnImageEventListener(object : SubsamplingScaleImageView.DefaultOnImageEventListener() {
                override fun onReady() {
                    view.maxScale = view.minScale * 5f
                    view.setDoubleTapZoomScale(view.minScale * 2.8f)
                }
            })

            val detector = GestureDetector(
                view.context,
                object : GestureDetector.SimpleOnGestureListener() {
                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                        if (!view.isReady) return false
                        val p: PointF = view.viewToSourceCoord(e.x, e.y) ?: return false
                        val uri = view.tag as? Uri ?: return false
                        onTap(view, uri, p.x, p.y)
                        return true
                    }
                }
            )

            view.setOnTouchListener { _, ev -> detector.onTouchEvent(ev); false }
        }

        private fun bindPagedView(
            view: SubsamplingScaleImageView,
            pages: List<Uri>,
            index: Int,
            cropBorders: Boolean
        ) {
            val uri = pages[index]
            val total = pages.size
            view.recycle()
            view.tag = uri
            view.setRegionDecoderFactory(
                CompatDecoderFactory(
                    if (cropBorders) CroppingRegionDecoder::class.java
                    else SkiaImageRegionDecoder::class.java
                )
            )
            view.setBitmapDecoderFactory(
                CompatDecoderFactory(
                    if (cropBorders) CroppingImageDecoder::class.java
                    else SkiaImageDecoder::class.java
                )
            )
            view.contentDescription = view.context.getString(R.string.recent_progress, index + 1, total)
            view.setImage(ImageSource.uri(uri))
        }
    }

    private enum class DisplayMode { SINGLE, DOUBLE, WEBTOON }

    private lateinit var pager: ViewPager2
    private lateinit var webtoonList: RecyclerView
    private var webtoonLayoutManager: LinearLayoutManager? = null
    private var webtoonAdapter: WebtoonAdapter? = null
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
    private var activeWebtoonView: ImageView? = null
    private var activeWebtoonSrcW = 0
    private var activeWebtoonSrcH = 0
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
    private var currentPage = 0
    private var activeMode = DisplayMode.SINGLE
    private var lastOrientation = Configuration.ORIENTATION_UNDEFINED
    private var pageIsWide: List<Boolean>? = null
    private var spreads: List<IntArray> = emptyList()
    private val fullSizeCache = ConcurrentHashMap<String, Point>()
    private var modeJob: Job? = null
    private var isBindingMode = false
    private var isProgrammaticWebtoonScroll = false
    /** Fração da página a restaurar assim que a imagem dela carregar; null = nada pendente. */
    private var pendingWebtoonOffset: Float? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_reader)
        goImmersive()

        lastOrientation = resources.configuration.orientation
        pager = findViewById(R.id.pager)
        webtoonList = findViewById(R.id.webtoonList)
        webtoonLayoutManager = LinearLayoutManager(this, RecyclerView.VERTICAL, false).also {
            webtoonList.layoutManager = it
        }
        webtoonList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    isProgrammaticWebtoonScroll = false
                    pendingWebtoonOffset = null
                    if (overlay.visibility == View.VISIBLE) hideBalloon()
                    clearActiveBalloonTarget()
                    if (chromeVisible) scheduleAutoHide()
                }
            }

            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (activeMode != DisplayMode.WEBTOON) return
                if (dy == 0 || isDraggingSlider || isProgrammaticWebtoonScroll) return
                val first = webtoonLayoutManager?.findFirstVisibleItemPosition() ?: RecyclerView.NO_POSITION
                if (first != RecyclerView.NO_POSITION && first != currentPage) {
                    currentPage = first
                    updateChrome(first)
                    savePage(first)
                    if (chromeVisible) scheduleAutoHide()
                }
            }
        })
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

                // deslizar com o balão aberto: fecha e, nos modos paginados, troca de página
                override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                    hideBalloon()
                    if (activeMode != DisplayMode.WEBTOON && abs(vx) > abs(vy)) {
                        stepPage(if ((vx < 0) != rtl) 1 else -1, smooth = true)
                    }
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
        pageIsWide = null
        fullSizeCache.clear()
        CropBorders.clear()
        val entry = key?.let { ReadingStore.get(this, it) }
        setTitleText(BookHolder.title.ifEmpty { entry?.title.orEmpty() })
        val start = Recents.clampPage(entry?.page ?: 0, pages.size)
        currentPage = start
        pendingWebtoonOffset = entry?.offset
        rtl = entry?.rtl ?: false
        // direção antes do adapter: o ViewPager2 já nasce no sentido certo
        pager.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        updateDirectionButton()
        btnDirection.visibility = View.VISIBLE
        btnDirection.setOnClickListener {
            toggleDirection()
            if (chromeVisible) scheduleAutoHide()
        }

        if (pages.size < 2) {
            slider.visibility = View.GONE
        } else {
            slider.setLabelFormatter { getString(R.string.recent_progress, it.toInt(), pages.size) }
            slider.valueFrom = 1f
            slider.valueTo = pages.size.toFloat()
            slider.value = PageSlider.valueFor(start, pages.size)
            slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {
                    isDraggingSlider = true
                    cancelAutoHide()
                    positionPreviewBox()
                    loadSliderPreview(PageSlider.indexFor(slider.value, pages.size))
                }

                override fun onStopTrackingTouch(slider: Slider) {
                    isDraggingSlider = false
                    hideSliderPreview()
                    if (chromeVisible) scheduleAutoHide()
                }
            })
            slider.addOnChangeListener { _, value, fromUser ->
                if (fromUser) {
                    val target = PageSlider.indexFor(value, pages.size)
                    goToPage(target, smooth = false, updateSlider = false)
                    if (isDraggingSlider) loadSliderPreview(target)
                }
            }
        }

        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                if (isBindingMode || activeMode == DisplayMode.WEBTOON) return
                if (overlay.visibility == View.VISIBLE) hideBalloon()
                clearActiveBalloonTarget()

                val page = when (activeMode) {
                    DisplayMode.DOUBLE -> {
                        // Mantém a página exata se o spread não mudou (ex.: rotação ou slider)
                        if (position == Spreads.spreadIndexOf(currentPage, spreads)) currentPage
                        else Spreads.firstPageOf(position, spreads)
                    }
                    DisplayMode.SINGLE -> position
                    DisplayMode.WEBTOON -> return
                }
                currentPage = page
                updateChrome(page)
                savePage(page)
                if (chromeVisible && !isDraggingSlider) scheduleAutoHide()
            }
        })
        updateChrome(start)
        applyDisplayMode(start)
        scheduleAutoHide()
    }

    private fun updateChrome(position: Int) {
        label.text = getString(R.string.page_counter, position + 1, pages.size)
        if (pages.size >= 2) slider.value = PageSlider.valueFor(position, pages.size)
    }

    /** Alterna LTR/RTL (mangá), persistido por livro; mantém a página atual. */
    private fun toggleDirection() {
        rtl = !rtl
        key?.let { ReadingStore.setRtl(this, it, rtl) }
        val current = currentPageIndex()
        val pagerPos = pager.currentItem
        pager.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        // força o RecyclerView interno a refazer o layout no novo sentido, na mesma página/spread
        (pager.getChildAt(0) as? RecyclerView)?.let { rv ->
            rv.layoutDirection = pager.layoutDirection
            rv.scrollToPosition(pagerPos)
            rv.requestLayout()
        }
        // a lombada muda de lado: recarrega o par para realinhar as páginas
        if (activeMode == DisplayMode.DOUBLE) pager.adapter?.notifyDataSetChanged()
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
        slider.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        btnDirection.contentDescription =
            getString(if (rtl) R.string.direction_rtl else R.string.direction_ltr)
    }

    private fun currentPageIndex(): Int = when (activeMode) {
        DisplayMode.WEBTOON -> {
            val pos = webtoonLayoutManager?.findFirstVisibleItemPosition() ?: RecyclerView.NO_POSITION
            if (pos != RecyclerView.NO_POSITION) pos else currentPage
        }
        DisplayMode.DOUBLE, DisplayMode.SINGLE -> currentPage
    }

    private fun goToPage(target: Int, smooth: Boolean = false, updateSlider: Boolean = true) {
        if (pages.isEmpty()) return
        val page = Recents.clampPage(target, pages.size)
        if (overlay.visibility == View.VISIBLE) hideBalloon()
        currentPage = page
        pendingWebtoonOffset = null
        label.text = getString(R.string.page_counter, page + 1, pages.size)
        if (updateSlider && pages.size >= 2) {
            slider.value = PageSlider.valueFor(page, pages.size)
        }
        savePage(page)

        when (activeMode) {
            DisplayMode.WEBTOON -> {
                isProgrammaticWebtoonScroll = true
                webtoonLayoutManager?.scrollToPositionWithOffset(page, 0)
                webtoonList.post { isProgrammaticWebtoonScroll = false }
            }
            DisplayMode.DOUBLE -> {
                val spreadIdx = Spreads.spreadIndexOf(page, spreads)
                if (pager.currentItem != spreadIdx) pager.setCurrentItem(spreadIdx, smooth)
            }
            DisplayMode.SINGLE -> {
                if (pager.currentItem != page) pager.setCurrentItem(page, smooth)
            }
        }
    }

    private fun savePage(position: Int = currentPageIndex()) {
        val k = key ?: return
        if (pages.isEmpty()) return
        ReadingStore.savePage(this, k, position, webtoonOffset())
    }

    /** Quanto da primeira página visível já rolou (0..1); 0 fora do modo webtoon. */
    private fun webtoonOffset(): Float {
        pendingWebtoonOffset?.let { return it }
        if (activeMode != DisplayMode.WEBTOON) return 0f
        val lm = webtoonLayoutManager ?: return 0f
        val v = lm.findViewByPosition(lm.findFirstVisibleItemPosition()) ?: return 0f
        return if (v.height > 0) (-v.top.toFloat() / v.height).coerceIn(0f, 1f) else 0f
    }

    private fun setTitleText(t: String) {
        findViewById<TextView>(R.id.title).text = t
    }

    override fun onPause() {
        super.onPause()
        savePage()
    }

    private fun clearActiveBalloonTarget() {
        activePageView = null
        activeWebtoonView = null
        activeWebtoonSrcW = 0
        activeWebtoonSrcH = 0
        activePageUri = null
        activeBalloonRect = null
    }

    /** Toque numa página (única ou spread): tenta isolar o balão; sem balão, alterna chrome. */
    private fun onTap(view: SubsamplingScaleImageView, uri: Uri, sx: Float, sy: Float) {
        activePageView = view
        activeWebtoonView = null
        activeWebtoonSrcW = 0
        activeWebtoonSrcH = 0
        activePageUri = uri
        val croppedW = view.sWidth
        val croppedH = view.sHeight
        val useCrop = ReaderPrefs.cropBorders(this)
        lifecycleScope.launch {
            val off = if (useCrop) CropBorders.offsetFor(uri) else Point(0, 0)
            val fullSize = if (useCrop) withContext(Dispatchers.IO) { decodeBounds(uri) } else null
            val fullW = fullSize?.x ?: croppedW
            val fullH = fullSize?.y ?: croppedH
            val det = withContext(Dispatchers.Default) {
                BalloonDetector.detect(contentResolver, uri, sx + off.x, sy + off.y, fullW, fullH)
            }
            val bmp: Bitmap? = if (det != null) {
                try {
                    withContext(Dispatchers.IO) {
                        val b = BalloonDetector.shapedCrop(contentResolver, uri, det)
                        if (!isActive) {
                            b?.recycle()
                            return@withContext null
                        }
                        b
                    }
                } catch (e: CancellationException) {
                    det.mask.recycle()
                    throw e
                }
            } else null

            // Ignora resultado se o usuário já mudou de página, reciclou a view ou mudou de modo
            if (activePageUri != uri || activePageView !== view ||
                !view.isAttachedToWindow || view.tag != uri || !view.isReady ||
                activeMode == DisplayMode.WEBTOON
            ) {
                bmp?.recycle()
                return@launch
            }

            // Toque único amplia o balão; sem balão alterna o chrome do leitor.
            // Zoom normal do documento = toque duplo (tratado pelo SubsamplingScaleImageView).
            if (bmp != null && det != null) {
                activeBalloonRect = det.rect
                showPagedBalloon(view, det.rect, off, bmp)
            } else {
                toggleChrome()
            }
        }
    }

    /** Toque em uma tira webtoon: detecta balão nas dimensões originais ou alterna chrome. */
    private fun onWebtoonTap(
        view: ImageView,
        uri: Uri,
        srcX: Float,
        srcY: Float,
        srcW: Int,
        srcH: Int
    ) {
        if (srcW <= 0 || srcH <= 0) {
            toggleChrome()
            return
        }
        activeWebtoonView = view
        activePageView = null
        activeWebtoonSrcW = srcW
        activeWebtoonSrcH = srcH
        activePageUri = uri
        lifecycleScope.launch {
            val det = withContext(Dispatchers.Default) {
                BalloonDetector.detect(contentResolver, uri, srcX, srcY, srcW, srcH)
            }
            val bmp: Bitmap? = if (det != null) {
                try {
                    withContext(Dispatchers.IO) {
                        val b = BalloonDetector.shapedCrop(contentResolver, uri, det)
                        if (!isActive) {
                            b?.recycle()
                            return@withContext null
                        }
                        b
                    }
                } catch (e: CancellationException) {
                    det.mask.recycle()
                    throw e
                }
            } else null

            if (activePageUri != uri || activeWebtoonView !== view ||
                !view.isAttachedToWindow || view.tag != uri ||
                activeMode != DisplayMode.WEBTOON
            ) {
                bmp?.recycle()
                return@launch
            }

            if (bmp != null && det != null) {
                activeBalloonRect = det.rect
                showWebtoonBalloon(view, det.rect, srcW, srcH, bmp)
            } else {
                toggleChrome()
            }
        }
    }

    /** Toque com overlay aberto: pula direto p/ outro balão ou fecha se tocar no atual/vazio. */
    private fun onOverlayTap(vx: Float, vy: Float) {
        if (isInsideBalloonImage(vx, vy)) {
            hideBalloon()
            return
        }
        if (activeMode == DisplayMode.WEBTOON) {
            onWebtoonOverlayTap(vx, vy)
            return
        }
        val view = activePageView
        val uri = activePageUri
        if (view == null || uri == null || !view.isReady) {
            hideBalloon()
            return
        }
        val viewOff = viewOffsetInOverlay(view)
        val localX = vx - viewOff.x
        val localY = vy - viewOff.y
        if (localX < 0f || localX > view.width || localY < 0f || localY > view.height) {
            hideBalloon()
            return
        }
        val pt = view.viewToSourceCoord(localX, localY)
        if (pt == null) {
            hideBalloon()
            return
        }
        val croppedW = view.sWidth
        val croppedH = view.sHeight
        val useCrop = ReaderPrefs.cropBorders(this)
        val currentRect = activeBalloonRect
        lifecycleScope.launch {
            val off = if (useCrop) CropBorders.offsetFor(uri) else Point(0, 0)
            val fullSize = if (useCrop) withContext(Dispatchers.IO) { decodeBounds(uri) } else null
            val fullW = fullSize?.x ?: croppedW
            val fullH = fullSize?.y ?: croppedH
            val det = withContext(Dispatchers.Default) {
                BalloonDetector.detect(contentResolver, uri, pt.x + off.x, pt.y + off.y, fullW, fullH)
            }
            if (det != null && det.rect != currentRect) {
                val bmp = try {
                    withContext(Dispatchers.IO) {
                        val b = BalloonDetector.shapedCrop(contentResolver, uri, det)
                        if (!isActive) {
                            b?.recycle()
                            return@withContext null
                        }
                        b
                    }
                } catch (e: CancellationException) {
                    det.mask.recycle()
                    throw e
                }
                if (bmp != null) {
                    if (activePageUri == uri && activePageView === view &&
                        view.isAttachedToWindow && view.tag == uri && view.isReady &&
                        activeMode != DisplayMode.WEBTOON
                    ) {
                        activeBalloonRect = det.rect
                        showPagedBalloon(view, det.rect, off, bmp)
                    } else {
                        bmp.recycle()
                    }
                    return@launch
                }
            } else {
                det?.mask?.recycle()
            }
            hideBalloon()
        }
    }

    private fun onWebtoonOverlayTap(vx: Float, vy: Float) {
        val view = activeWebtoonView
        val uri = activePageUri
        val srcW = activeWebtoonSrcW
        val srcH = activeWebtoonSrcH
        if (view == null || uri == null || srcW <= 0 || srcH <= 0 || !view.isAttachedToWindow) {
            hideBalloon()
            return
        }
        val viewOff = viewOffsetInOverlay(view)
        val localX = vx - viewOff.x
        val localY = vy - viewOff.y
        if (localX < 0f || localX > view.width || localY < 0f || localY > view.height) {
            hideBalloon()
            return
        }
        val contentW = (view.width - view.paddingLeft - view.paddingRight).coerceAtLeast(1)
        val contentH = (view.height - view.paddingTop - view.paddingBottom).coerceAtLeast(1)
        val clampedX = (localX - view.paddingLeft).coerceIn(0f, contentW.toFloat())
        val clampedY = (localY - view.paddingTop).coerceIn(0f, contentH.toFloat())
        val srcX = clampedX / contentW * srcW
        val srcY = clampedY / contentH * srcH
        val currentRect = activeBalloonRect
        lifecycleScope.launch {
            val det = withContext(Dispatchers.Default) {
                BalloonDetector.detect(contentResolver, uri, srcX, srcY, srcW, srcH)
            }
            if (det != null && det.rect != currentRect) {
                val bmp = try {
                    withContext(Dispatchers.IO) {
                        val b = BalloonDetector.shapedCrop(contentResolver, uri, det)
                        if (!isActive) {
                            b?.recycle()
                            return@withContext null
                        }
                        b
                    }
                } catch (e: CancellationException) {
                    det.mask.recycle()
                    throw e
                }
                if (bmp != null) {
                    if (activePageUri == uri && activeWebtoonView === view &&
                        view.isAttachedToWindow && view.tag == uri &&
                        activeMode == DisplayMode.WEBTOON
                    ) {
                        activeBalloonRect = det.rect
                        showWebtoonBalloon(view, det.rect, srcW, srcH, bmp)
                    } else {
                        bmp.recycle()
                    }
                    return@launch
                }
            } else {
                det?.mask?.recycle()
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

    private fun viewOffsetInOverlay(view: View): PointF {
        val viewLoc = IntArray(2)
        val overlayLoc = IntArray(2)
        view.getLocationInWindow(viewLoc)
        // O pai do overlay é sempre visível e tem a mesma origem (match_parent) mesmo no 1º balão
        val ref = (overlay.parent as? View) ?: overlay
        ref.getLocationInWindow(overlayLoc)
        return PointF(
            (viewLoc[0] - overlayLoc[0]).toFloat(),
            (viewLoc[1] - overlayLoc[1]).toFloat()
        )
    }

    /** Posiciona o balão sobre onde ele está na página SSIV (descontando crop se ativo). */
    private fun showPagedBalloon(
        view: SubsamplingScaleImageView,
        rect: Rect,
        cropOffset: Point,
        bmp: Bitmap
    ) {
        val tl = view.sourceToViewCoord(
            (rect.left - cropOffset.x).toFloat(),
            (rect.top - cropOffset.y).toFloat()
        )
        val br = view.sourceToViewCoord(
            (rect.right - cropOffset.x).toFloat(),
            (rect.bottom - cropOffset.y).toFloat()
        )
        if (tl == null || br == null) { bmp.recycle(); return }
        val viewOff = viewOffsetInOverlay(view)
        showBalloonAt(
            tl.x + viewOff.x, tl.y + viewOff.y,
            br.x + viewOff.x, br.y + viewOff.y,
            bmp, view.width, view.height
        )
    }

    /** Posiciona o balão sobre uma tira webtoon mapeando linearmente do espaço fonte para a view. */
    private fun showWebtoonBalloon(
        view: ImageView,
        rect: Rect,
        srcW: Int,
        srcH: Int,
        bmp: Bitmap
    ) {
        if (srcW <= 0 || srcH <= 0 || view.width <= 0 || view.height <= 0) {
            bmp.recycle()
            return
        }
        val contentW = (view.width - view.paddingLeft - view.paddingRight).coerceAtLeast(1)
        val contentH = (view.height - view.paddingTop - view.paddingBottom).coerceAtLeast(1)
        val viewOff = viewOffsetInOverlay(view)
        val tlX = viewOff.x + view.paddingLeft + rect.left.toFloat() / srcW * contentW
        val tlY = viewOff.y + view.paddingTop + rect.top.toFloat() / srcH * contentH
        val brX = viewOff.x + view.paddingLeft + rect.right.toFloat() / srcW * contentW
        val brY = viewOff.y + view.paddingTop + rect.bottom.toFloat() / srcH * contentH
        showBalloonAt(tlX, tlY, brX, brY, bmp, view.width, view.height)
    }

    private fun showBalloonAt(
        tlX: Float,
        tlY: Float,
        brX: Float,
        brY: Float,
        bmp: Bitmap,
        fallbackW: Int,
        fallbackH: Int
    ) {
        val ref = overlay.parent as? View
        val containerW = overlay.width.takeIf { it > 0 } ?: ref?.width?.takeIf { it > 0 } ?: fallbackW
        val containerH = overlay.height.takeIf { it > 0 } ?: ref?.height?.takeIf { it > 0 } ?: fallbackH
        val p = BalloonLayout.place(tlX, tlY, brX, brY, containerW, containerH)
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

    private fun hideBalloonImmediate() {
        activeBalloonRect = null
        overlay.animate().cancel()
        balloonImage.animate().cancel()
        overlay.visibility = View.GONE
        overlay.alpha = 0f
        balloonImage.scaleX = 1f
        balloonImage.scaleY = 1f
        balloonImage.translationX = 0f
        balloonImage.translationY = 0f
        balloonImage.setImageDrawable(null)
        balloonBmp?.recycle()
        balloonBmp = null
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (pages.isNotEmpty()) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    if (overlay.visibility == View.VISIBLE) hideBalloon()
                    stepPage(1)
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    if (overlay.visibility == View.VISIBLE) hideBalloon()
                    stepPage(-1)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun stepPage(delta: Int, smooth: Boolean = false) {
        if (activeMode == DisplayMode.DOUBLE && spreads.isNotEmpty()) {
            val curSpread = Spreads.spreadIndexOf(currentPageIndex(), spreads)
            val nextSpread = (curSpread + delta).coerceIn(0, spreads.lastIndex)
            goToPage(Spreads.firstPageOf(nextSpread, spreads), smooth)
        } else {
            goToPage(currentPageIndex() + delta, smooth)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        goImmersive()
        if (overlay.visibility == View.VISIBLE) hideBalloonImmediate()
        if (isDraggingSlider) positionPreviewBox()
        if (newConfig.orientation != lastOrientation) {
            lastOrientation = newConfig.orientation
            if (pages.isNotEmpty()) applyDisplayMode(currentPageIndex())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive()
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelAutoHide()
        modeJob?.cancel()
        modeJob = null
        releaseWebtoon()
        pager.adapter = null
        clearActiveBalloonTarget()
        settingsDialog?.dismiss()
        settingsDialog = null
        previewJob?.cancel()
        previewJob = null
        previewImage.setImageDrawable(null)
        previewBmp?.recycle()
        previewBmp = null
        balloonImage.setImageDrawable(null)
        balloonBmp?.recycle()
        balloonBmp = null
        CropBorders.clear()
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
        // com leitor de tela os controles não podem sumir no meio da navegação
        if (getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled) return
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
        fun enableBrightness(on: Boolean) {
            sliderBrightness.isEnabled = on
            sliderBrightness.alpha = if (on) 1f else 0.4f
        }
        enableBrightness(!isAuto)
        sliderBrightness.value = if (isAuto) 0.5f else currentBrightness.coerceIn(
            ReaderPrefs.MIN_BRIGHTNESS,
            ReaderPrefs.MAX_BRIGHTNESS
        )
        switchAuto.setOnCheckedChangeListener { _, checked ->
            enableBrightness(!checked)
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
        // em paisagem abriria recolhido, mostrando só a primeira opção
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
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
            // Em modo webtoon, crop/página dupla/deslocar não mudam o layout atual.
            if (id == R.id.switchWebtoon || activeMode != DisplayMode.WEBTOON) {
                onDisplayModeChanged()
            }
        }
    }

    private fun onDisplayModeChanged() {
        if (pages.isNotEmpty()) applyDisplayMode(currentPageIndex())
    }

    private fun resolveDisplayMode(): DisplayMode = when {
        ReaderPrefs.webtoon(this) -> DisplayMode.WEBTOON
        ReaderPrefs.doublePage(this) &&
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE -> DisplayMode.DOUBLE
        else -> DisplayMode.SINGLE
    }

    private fun applyDisplayMode(targetPage: Int) {
        modeJob?.cancel()
        modeJob = null
        pendingWebtoonOffset = webtoonOffset()
        hideBalloonImmediate()
        clearActiveBalloonTarget()

        val clamped = Recents.clampPage(targetPage, pages.size)
        val nextMode = resolveDisplayMode()
        if (nextMode == DisplayMode.DOUBLE && pageIsWide == null) {
            loading.visibility = View.VISIBLE
            modeJob = lifecycleScope.launch {
                val isWide = ensurePageIsWide()
                loading.visibility = View.GONE
                if (resolveDisplayMode() == DisplayMode.DOUBLE) {
                    bindResolvedMode(DisplayMode.DOUBLE, Recents.clampPage(currentPage, pages.size), isWide)
                }
            }
            return
        }
        loading.visibility = View.GONE
        bindResolvedMode(nextMode, clamped, pageIsWide)
    }

    private fun bindResolvedMode(
        mode: DisplayMode,
        targetPage: Int,
        isWide: List<Boolean>?
    ) {
        activeMode = mode
        currentPage = targetPage
        val cropBorders = ReaderPrefs.cropBorders(this)

        when (mode) {
            DisplayMode.WEBTOON -> {
                pager.adapter = null
                pager.visibility = View.GONE
                releaseWebtoon()
                webtoonList.visibility = View.VISIBLE
                val adapter = WebtoonAdapter(pages, ::onWebtoonTap, lifecycleScope) { position, aspect ->
                    val offset = pendingWebtoonOffset
                    if (offset != null && position == currentPage) {
                        pendingWebtoonOffset = null
                        // largura lida agora: numa rotação, a do bind ainda era a antiga
                        val height = webtoonList.width * aspect
                        webtoonLayoutManager?.scrollToPositionWithOffset(position, -(offset * height).toInt())
                    }
                }
                webtoonAdapter = adapter
                webtoonList.adapter = adapter
                isProgrammaticWebtoonScroll = true
                webtoonLayoutManager?.scrollToPositionWithOffset(targetPage, 0)
                webtoonList.post { isProgrammaticWebtoonScroll = false }
            }

            DisplayMode.DOUBLE -> {
                releaseWebtoon()
                webtoonList.visibility = View.GONE
                pager.visibility = View.VISIBLE
                val built = Spreads.build(isWide ?: List(pages.size) { false }, ReaderPrefs.spreadShift(this))
                spreads = built
                val spreadIndex = Spreads.spreadIndexOf(targetPage, built)
                isBindingMode = true
                try {
                    pager.adapter = SpreadAdapter(built, pages, cropBorders, ::onTap)
                    pager.setCurrentItem(spreadIndex, false)
                } finally {
                    isBindingMode = false
                }
            }

            DisplayMode.SINGLE -> {
                releaseWebtoon()
                webtoonList.visibility = View.GONE
                pager.visibility = View.VISIBLE
                spreads = emptyList()
                isBindingMode = true
                try {
                    pager.adapter = PageAdapter(pages, cropBorders, ::onTap)
                    pager.setCurrentItem(targetPage, false)
                } finally {
                    isBindingMode = false
                }
            }
        }
        updateChrome(targetPage)
        savePage(targetPage)
    }

    private fun releaseWebtoon() {
        webtoonAdapter?.release()
        webtoonAdapter = null
        webtoonList.adapter = null
    }

    private suspend fun ensurePageIsWide(): List<Boolean> {
        pageIsWide?.let { return it }
        val computed = withContext(Dispatchers.IO) {
            pages.map { uri ->
                val size = decodeBounds(uri)
                size != null && size.x > size.y
            }
        }
        pageIsWide = computed
        return computed
    }

    private fun decodeBounds(uri: Uri): Point? {
        fullSizeCache[uri.toString()]?.let { return it }
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
            Point(opts.outWidth, opts.outHeight).also { fullSizeCache[uri.toString()] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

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
                val b = decodeSampledBitmap(uri, targetSize)
                if (!isActive) {
                    b?.recycle()
                    return@withContext null
                }
                b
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
                BitmapFactory.decodeStream(it, null, bounds) // só dimensões: devolve sempre null
            }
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
        private val cropBorders: Boolean,
        private val onTap: (SubsamplingScaleImageView, Uri, Float, Float) -> Unit
    ) : RecyclerView.Adapter<PageAdapter.VH>() {

        class VH(val image: SubsamplingScaleImageView) : RecyclerView.ViewHolder(image)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_page, parent, false) as SubsamplingScaleImageView
            configurePagedView(v, onTap)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            bindPagedView(holder.image, pages, position, cropBorders)
        }

        override fun getItemCount() = pages.size

        override fun onViewRecycled(holder: VH) {
            holder.image.recycle()
            holder.image.tag = null
        }
    }

    private class SpreadAdapter(
        private val spreads: List<IntArray>,
        private val pages: List<Uri>,
        private val cropBorders: Boolean,
        private val onTap: (SubsamplingScaleImageView, Uri, Float, Float) -> Unit
    ) : RecyclerView.Adapter<SpreadAdapter.VH>() {

        class VH(root: View) : RecyclerView.ViewHolder(root) {
            val pageA: SubsamplingScaleImageView = root.findViewById(R.id.pageA)
            val pageB: SubsamplingScaleImageView = root.findViewById(R.id.pageB)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_spread, parent, false)
            return VH(v).also {
                configurePagedView(it.pageA, onTap)
                configurePagedView(it.pageB, onTap)
            }
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val spread = spreads[position]
            // o SSIV alinha pela proporção do padding: 1px no lado de fora encosta a página na lombada
            holder.pageA.setPaddingRelative(if (spread.size > 1) 1 else 0, 0, 0, 0)
            holder.pageB.setPaddingRelative(0, 0, 1, 0)
            bindPagedView(holder.pageA, pages, spread[0], cropBorders)
            if (spread.size > 1) {
                holder.pageB.visibility = View.VISIBLE
                bindPagedView(holder.pageB, pages, spread[1], cropBorders)
            } else {
                holder.pageB.recycle()
                holder.pageB.tag = null
                holder.pageB.visibility = View.GONE
            }
        }

        override fun getItemCount() = spreads.size

        override fun onViewRecycled(holder: VH) {
            holder.pageA.recycle()
            holder.pageA.tag = null
            holder.pageB.recycle()
            holder.pageB.tag = null
        }
    }
}
