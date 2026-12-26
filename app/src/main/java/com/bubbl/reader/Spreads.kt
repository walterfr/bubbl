package com.bubbl.reader

/**
 * Agrupamento de páginas para exibição em página dupla (spreads).
 *
 * Regras:
 * - Quando [shift] é `true`, a página 0 fica sozinha (capa isolada).
 * - Páginas largas (`isWide[i] == true`, paisagem) ficam sempre sozinhas.
 * - Demais páginas são pareadas consecutivamente, permitindo uma página final avulsa.
 */
object Spreads {

    fun build(isWide: List<Boolean>, shift: Boolean): List<IntArray> {
        if (isWide.isEmpty()) return emptyList()
        val result = ArrayList<IntArray>((isWide.size + 1) / 2 + 1)
        var i = 0
        if (shift) {
            result.add(intArrayOf(0))
            i = 1
        }
        while (i < isWide.size) {
            if (isWide[i]) {
                result.add(intArrayOf(i))
                i += 1
            } else if (i + 1 < isWide.size && !isWide[i + 1]) {
                result.add(intArrayOf(i, i + 1))
                i += 2
            } else {
                result.add(intArrayOf(i))
                i += 1
            }
        }
        return result
    }

    /** Índice do spread em [spreads] que contém [page] (clamped nos extremos). */
    fun spreadIndexOf(page: Int, spreads: List<IntArray>): Int {
        if (spreads.isEmpty() || page <= 0) return 0
        for (i in spreads.indices) {
            if (page in spreads[i]) return i
        }
        return spreads.lastIndex
    }

    /** Primeira página (menor índice) contida em [spreadIndex]. */
    fun firstPageOf(spreadIndex: Int, spreads: List<IntArray>): Int {
        if (spreads.isEmpty()) return 0
        val idx = spreadIndex.coerceIn(0, spreads.lastIndex)
        return spreads[idx].firstOrNull() ?: 0
    }
}
