package com.lumen.app

/**
 * Regra pura da fileira "Continuar assistindo": agrupa o histórico pelo título
 * canônico (a série inteira, não cada episódio) e escolhe, entre as entradas
 * ainda em andamento, a mais recente. Assim um episódio concluído não apaga da
 * fileira outro episódio da mesma série que ficou pela metade.
 */
object ContinueWatchingPolicy {
    const val MIN_PROGRESS_MS = 15_000L

    fun isVisible(e: WatchEntry, allows: (Meta) -> Boolean): Boolean =
        !e.done && e.dur > 0L && e.pos > MIN_PROGRESS_MS &&
            !Artwork.isLive(e.id, e.type) && allows(e.toMeta())

    fun select(
        entries: Collection<WatchEntry>,
        allows: (Meta) -> Boolean,
        groupKey: (WatchEntry) -> String = { metaStateKey(it.toMeta()) },
    ): List<WatchEntry> =
        entries.groupBy(groupKey)
            .mapNotNull { (_, group) ->
                group.filter { isVisible(it, allows) }.maxByOrNull { it.t }
            }
            .sortedByDescending { it.t }
}
