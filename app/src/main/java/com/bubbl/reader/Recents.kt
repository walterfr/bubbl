package com.bubbl.reader

/**
 * Estado de leitura de um livro. Puro Kotlin (sem Android) p/ ser testável em JVM.
 * [key] é a string do Uri de origem (arquivo ou árvore de pasta); [page] é 0-based.
 */
data class BookEntry(
    val key: String,
    val folder: Boolean,
    val title: String,
    val page: Int,
    val total: Int,
    val rtl: Boolean,
    val lastOpened: Long,
    /** Webtoon: fração (0..1) da página já rolada além do topo. */
    val offset: Float = 0f
)

/** Regras da lista de recentes: mais recente primeiro, sem chave repetida, no máximo [MAX]. */
object Recents {

    const val MAX = 10

    /** Ordena por último acesso (desc), mantém só a entrada mais recente por chave e corta em [max]. */
    fun normalize(list: List<BookEntry>, max: Int = MAX): List<BookEntry> =
        list.sortedByDescending { it.lastOpened }
            .distinctBy { it.key }
            .take(max)

    /** Insere/substitui [entry]; em empate de timestamp, a nova vence a antiga. */
    fun upsert(list: List<BookEntry>, entry: BookEntry, max: Int = MAX): List<BookEntry> =
        normalize(listOf(entry) + list.filterNot { it.key == entry.key }, max)

    fun remove(list: List<BookEntry>, key: String): List<BookEntry> =
        list.filterNot { it.key == key }

    /**
     * Entrada para um livro recém-aberto: preserva página e direção de [existing]
     * (se houver), atualiza título/total/timestamp e garante a página dentro do livro.
     */
    fun opened(
        existing: BookEntry?,
        key: String,
        folder: Boolean,
        title: String,
        total: Int,
        now: Long
    ): BookEntry = BookEntry(
        key = key,
        folder = folder,
        title = title,
        page = clampPage(existing?.page ?: 0, total),
        total = total,
        rtl = existing?.rtl ?: false,
        lastOpened = now,
        offset = if (existing != null && existing.page < total) existing.offset else 0f
    )

    /** Página válida (0-based) para um livro de [total] páginas. */
    fun clampPage(page: Int, total: Int): Int =
        if (total <= 0) 0 else page.coerceIn(0, total - 1)
}

/**
 * Mapeamento índice de página (0-based) ↔ valor do slider (1..total).
 * O valor é sempre o número real da página; em RTL quem espelha é o próprio Slider
 * (`layoutDirection`), então preenchimento e leitor de tela também ficam certos.
 */
object PageSlider {

    fun valueFor(index: Int, total: Int): Float = (Recents.clampPage(index, total) + 1).toFloat()

    fun indexFor(value: Float, total: Int): Int = Recents.clampPage(Math.round(value) - 1, total)
}

/** Posição, escala e deslocamento p/ manter o balão inflado dentro da tela. */
data class ClampedPlacement(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
    val scale: Float,
    val translationX: Float,
    val translationY: Float
)

/**
 * Calcula o layout do balão ampliado sobre a página garantindo que o retângulo
 * escalado pelo centro não ultrapasse as bordas do container (respeitando [margin]).
 */
object BalloonLayout {

    fun place(
        tlX: Float,
        tlY: Float,
        brX: Float,
        brY: Float,
        containerW: Int,
        containerH: Int,
        targetScale: Float = 2f,
        margin: Int = 12
    ): ClampedPlacement {
        val left = tlX.toInt()
        val top = tlY.toInt()
        val width = (brX - tlX).toInt().coerceAtLeast(1)
        val height = (brY - tlY).toInt().coerceAtLeast(1)

        val maxAvailW = (containerW - 2 * margin).coerceAtLeast(1)
        val maxAvailH = (containerH - 2 * margin).coerceAtLeast(1)
        val scale = minOf(
            targetScale,
            maxAvailW.toFloat() / width,
            maxAvailH.toFloat() / height
        ).coerceAtLeast(1f)

        val cx = left + width / 2f
        val cy = top + height / 2f
        val scaledHalfW = width * scale / 2f
        val scaledHalfH = height * scale / 2f
        val scaledLeft = cx - scaledHalfW
        val scaledRight = cx + scaledHalfW
        val scaledTop = cy - scaledHalfH
        val scaledBottom = cy + scaledHalfH

        val tx = when {
            scaledLeft < margin -> margin - scaledLeft
            scaledRight > containerW - margin -> (containerW - margin) - scaledRight
            else -> 0f
        }
        val ty = when {
            scaledTop < margin -> margin - scaledTop
            scaledBottom > containerH - margin -> (containerH - margin) - scaledBottom
            else -> 0f
        }

        return ClampedPlacement(
            left = left,
            top = top,
            width = width,
            height = height,
            scale = scale,
            translationX = tx,
            translationY = ty
        )
    }
}

