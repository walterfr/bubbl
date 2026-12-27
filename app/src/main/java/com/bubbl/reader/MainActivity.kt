package com.bubbl.reader

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var loadingBox: View
    private lateinit var progressText: TextView
    private lateinit var btnOpenFile: Button
    private lateinit var btnOpenFolder: Button
    private lateinit var recentSection: View
    private lateinit var recentList: RecyclerView
    private lateinit var recentAdapter: RecentAdapter
    private val coverBitmaps = mutableMapOf<String, Bitmap?>()
    private var coverJob: Job? = null
    private var loadJob: Job? = null

    private val pickFile = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { open(it, folder = false) } }

    private val pickFolder = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri -> uri?.let { open(it, folder = true) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        // tema sempre escuro: ícones claros mesmo com o sistema no tema claro
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<View>(R.id.root).padForInsets()
        loadingBox = findViewById(R.id.loadingBox)
        progressText = findViewById(R.id.progressText)
        btnOpenFile = findViewById(R.id.btnOpenFile)
        btnOpenFolder = findViewById(R.id.btnOpenFolder)
        recentSection = findViewById(R.id.recentSection)
        recentList = findViewById(R.id.recentList)

        val span = resources.getInteger(R.integer.recent_columns)
        recentList.layoutManager = GridLayoutManager(this, span)
        if (span > 1) {
            val gap = (8 * resources.displayMetrics.density).toInt()
            recentList.addItemDecoration(GridGapDecoration(span, gap))
        }
        recentAdapter = RecentAdapter(
            onClick = { e -> if (loadJob?.isActive != true) load(Uri.parse(e.key), e.folder, e) },
            onLongClick = { e -> removeRecent(e) }
        )
        recentList.adapter = recentAdapter

        btnOpenFile.setOnClickListener {
            // MIME amplo; muitos comics não têm MIME registrado, então */*
            pickFile.launch(arrayOf("*/*"))
        }
        btnOpenFolder.setOnClickListener {
            pickFolder.launch(null)
        }
        findViewById<Button>(R.id.btnCancel).setOnClickListener {
            // a carga para no próximo item; some já, sem toast de erro
            loadJob?.cancel()
            showLoading(false)
        }
        findViewById<android.widget.ImageButton>(R.id.btnAbout).setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java))
        }
        if (savedInstanceState == null) {
            if (intent.action == Intent.ACTION_MAIN && !splashShown) showSplash()
            handleViewIntent(intent)
        }
    }

    /** Arte de abertura, só na partida a frio pelo ícone; um toque dispensa. */
    private fun showSplash() {
        splashShown = true
        val splash = ImageView(this).apply {
            setImageResource(R.drawable.splash)
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val dismiss = Runnable {
            splash.animate().alpha(0f).setDuration(SPLASH_FADE_MS)
                .withEndAction { (splash.parent as? ViewGroup)?.removeView(splash) }
        }
        splash.setOnClickListener { splash.removeCallbacks(dismiss); dismiss.run() }
        addContentView(splash, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        splash.postDelayed(dismiss, SPLASH_MS)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleViewIntent(intent)
    }

    /** "Abrir com…": arquivo vindo de outro app via ACTION_VIEW. */
    private fun handleViewIntent(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_VIEW) return
        // reaberto pelo histórico de recentes: não reabrir o mesmo arquivo
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
        val uri = intent.data ?: return
        open(uri, folder = false)
    }

    override fun onResume() {
        super.onResume()
        refreshRecents()
    }

    // ---- Continuar lendo ----

    private fun refreshRecents() {
        val items = ReadingStore.all(this)
        recentSection.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        coverJob?.cancel()
        if (items.isEmpty()) {
            coverBitmaps.clear()
            recentAdapter.submit(items, coverBitmaps)
            return
        }
        val activeKeys = items.map { it.key }.toSet()
        coverBitmaps.keys.retainAll(activeKeys)
        recentAdapter.submit(items, coverBitmaps)

        val missing = items.filter { coverBitmaps[it.key] == null }
        if (missing.isEmpty()) return
        coverJob = lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                missing.associate { e ->
                    val f = CoverStore.fileFor(this@MainActivity, e.key)
                    e.key to if (f.isFile) BitmapFactory.decodeFile(f.path) else null
                }
            }
            for ((k, bmp) in loaded) {
                if (bmp != null) coverBitmaps[k] = bmp
            }
            recentAdapter.submit(items, coverBitmaps)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        coverJob?.cancel()
        coverJob = null
        recentList.adapter = null
        val old = coverBitmaps.values.toList()
        coverBitmaps.clear()
        old.forEach { it?.recycle() }
    }

    /** Remove com "Desfazer"; só solta a permissão do Uri se não desfizer. */
    private fun removeRecent(e: BookEntry) {
        ReadingStore.remove(this, e.key)
        refreshRecents()
        var undone = false
        Snackbar.make(findViewById<View>(R.id.root), getString(R.string.recent_removed, e.title), Snackbar.LENGTH_LONG)
            .setAction(R.string.undo) {
                undone = true
                ReadingStore.upsert(this, e)
                refreshRecents()
            }
            .addCallback(object : Snackbar.Callback() {
                override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                    // reaberto nesse meio-tempo? então a permissão ainda é usada
                    if (!undone && ReadingStore.get(this@MainActivity, e.key) == null) {
                        ReadingStore.releasePermission(this@MainActivity, e.key)
                        CoverStore.deleteFor(this@MainActivity, e.key)
                        coverBitmaps.remove(e.key)
                    }
                }
            })
            .show()
    }

    /** Recente que não abre mais (movido/apagado/permissão perdida): oferece remover. */
    private fun recentFailed(e: BookEntry) {
        MaterialAlertDialogBuilder(this)
            .setTitle(e.title)
            .setMessage(R.string.recent_unavailable)
            .setPositiveButton(R.string.remove) { _, _ ->
                ReadingStore.remove(this, e.key)
                ReadingStore.releasePermission(this, e.key)
                CoverStore.deleteFor(this, e.key)
                coverBitmaps.remove(e.key)
                refreshRecents()
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    // ---- abertura ----

    private fun open(uri: Uri, folder: Boolean) = load(uri, folder, recent = null)

    /** [recent] != null: aberto pela lista; falha vira o diálogo de remover. */
    private fun load(uri: Uri, folder: Boolean, recent: BookEntry?) {
        // mantém o acesso após reiniciar p/ reabrir dos recentes
        ReadingStore.takePermission(this, uri)
        val previous = loadJob
        previous?.cancel()
        // o PageLoader apaga o cache do livro anterior: não deixa páginas órfãs no holder
        BookHolder.pages = emptyList()
        BookHolder.source = null
        showLoading(true)
        loadJob = lifecycleScope.launch {
            val job = coroutineContext[Job]
            // espera a carga anterior parar: as duas usariam o mesmo dir de cache
            previous?.join()
            try {
                val pages = withContext(Dispatchers.IO) {
                    val onProgress: LoadProgress = { done, total ->
                        runOnUiThread {
                            if (loadJob === job && job?.isActive == true) showProgress(done, total)
                        }
                    }
                    if (folder) PageLoader.loadFolder(this@MainActivity, uri, onProgress)
                    else PageLoader.load(this@MainActivity, uri, onProgress)
                }
                if (pages.isEmpty()) {
                    toast(getString(R.string.no_pages))
                } else {
                    BookHolder.pages = pages
                    BookHolder.source = uri.toString()
                    ReadingStore.opened(this@MainActivity, uri.toString(), folder, BookHolder.title, pages.size)
                    withContext(Dispatchers.IO) {
                        CoverStore.saveIfMissing(this@MainActivity, uri.toString(), pages.first())
                    }
                    startActivity(ReaderActivity.intent(this@MainActivity, uri, folder))
                }
            } catch (e: CancellationException) {
                throw e // cancelado pelo usuário (ou Activity destruída): sem erro
            } catch (e: Throwable) {
                if (recent != null) recentFailed(recent)
                else toast((e as? PageLoader.UnsupportedFormat)?.message ?: getString(R.string.open_failed))
            } finally {
                if (loadJob === job) showLoading(false)
            }
        }
    }

    private fun showLoading(show: Boolean) {
        loadingBox.visibility = if (show) View.VISIBLE else View.GONE
        btnOpenFile.isEnabled = !show
        btnOpenFolder.isEnabled = !show
        if (show) progressText.setText(R.string.opening)
    }

    private fun showProgress(done: Int, total: Int?) {
        progressText.text =
            if (total != null) getString(R.string.opening_progress, done, total)
            else getString(R.string.opening_count, done)
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    private companion object {
        const val SPLASH_MS = 1200L
        const val SPLASH_FADE_MS = 250L
        var splashShown = false // por processo: voltar à Home não repete a arte
    }

    private class RecentAdapter(
        private val onClick: (BookEntry) -> Unit,
        private val onLongClick: (BookEntry) -> Unit
    ) : RecyclerView.Adapter<RecentAdapter.Holder>() {

        private var items: List<BookEntry> = emptyList()
        private var covers: Map<String, Bitmap?> = emptyMap()

        fun submit(newItems: List<BookEntry>, newCovers: Map<String, Bitmap?>) {
            items = newItems
            covers = newCovers.toMap()
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_recent, parent, false)
            return Holder(v)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val e = items[position]
            val ctx = holder.itemView.context
            val cover = covers[e.key]
            holder.icon.clipToOutline = true
            if (cover != null) {
                holder.icon.scaleType = ImageView.ScaleType.CENTER_CROP
                holder.icon.setImageBitmap(cover)
            } else {
                holder.icon.scaleType = ImageView.ScaleType.CENTER
                holder.icon.setImageResource(if (e.folder) R.drawable.ic_folder else R.drawable.ic_file)
            }
            holder.title.text = e.title
            holder.progress.text = ctx.getString(R.string.recent_progress, e.page + 1, e.total)
            val max = e.total.coerceAtLeast(1)
            holder.progressBar.max = max
            holder.progressBar.progress = if (e.total > 0) (e.page + 1).coerceIn(1, max) else 0
            holder.itemView.setOnClickListener { onClick(e) }
            holder.itemView.setOnLongClickListener { onLongClick(e); true }
        }

        class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.recentIcon)
            val title: TextView = v.findViewById(R.id.recentTitle)
            val progress: TextView = v.findViewById(R.id.recentProgress)
            val progressBar: LinearProgressIndicator = v.findViewById(R.id.recentProgressBar)
        }
    }

    private class GridGapDecoration(private val span: Int, private val gap: Int) : RecyclerView.ItemDecoration() {
        override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
            val pos = parent.getChildAdapterPosition(view)
            if (pos == RecyclerView.NO_POSITION) return
            val col = pos % span
            outRect.left = col * gap / span
            outRect.right = gap - (col + 1) * gap / span
        }
    }
}
