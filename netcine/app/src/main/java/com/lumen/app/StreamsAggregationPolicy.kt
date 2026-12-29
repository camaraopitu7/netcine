package com.lumen.app

/**
 * Agrega as respostas dos add-ons de fontes em uma sequência estável.
 *
 * Antes, cada add-on publicava o próprio snapshot fora de ordem: um ranking
 * antigo podia sobrescrever um mais novo e um lote não-final podia chegar depois
 * do lote final. Aqui cada chamada a [record] avança uma única sequência; o
 * chamador serializa as chamadas (e o envio do resultado), de modo que o
 * ranking só cresce e o último lote é sempre o mais completo.
 */
internal class StreamsAggregation<T>(
    private val askedAddons: Int,
    private val adAddons: Int,
    private val rank: (List<T>) -> List<StreamItem>,
) {
    data class Emission(
        val result: Repository.StreamsResult,
        val first: Boolean,
        val last: Boolean,
    )

    private val raw = ArrayList<T>()
    private var ranked: List<StreamItem> = emptyList()
    private var rankedRawSize = 0
    private var done = 0
    private var torrents = 0
    private var others = 0
    private var failed = 0
    private var adDone = 0
    private var finished = false

    /**
     * Registra o resultado de um add-on. [items] nulo representa falha/timeout;
     * lista vazia representa resposta sem fontes (não conta como falha, mas
     * também não altera o ranking). Retorna nulo se o lote final já saiu.
     */
    @Synchronized
    fun record(
        items: List<T>?,
        torrentsDelta: Int = 0,
        othersDelta: Int = 0,
        isAd: Boolean = false,
    ): Emission? {
        if (finished) return null
        if (items == null) {
            failed++
        } else {
            if (items.isNotEmpty()) raw += items
            torrents += torrentsDelta.coerceAtLeast(0)
            others += othersDelta.coerceAtLeast(0)
        }
        if (isAd) adDone++
        done++
        if (raw.size != rankedRawSize) {
            ranked = rank(raw.toList())
            rankedRawSize = raw.size
        }
        val last = done >= askedAddons
        if (last) finished = true
        return Emission(
            result = Repository.StreamsResult(
                items = ranked,
                askedAddons = askedAddons,
                torrents = torrents,
                failedAddons = failed,
                others = others,
                final = last,
                pendingAd = (adAddons - adDone).coerceAtLeast(0),
            ),
            first = done == 1,
            last = last,
        )
    }
}
