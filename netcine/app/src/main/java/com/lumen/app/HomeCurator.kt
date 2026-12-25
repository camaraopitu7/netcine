package com.lumen.app

/**
 * Monta a Home híbrida:
 * - as fileiras "Em alta" do catálogo editorial diário ficam exatamente como
 *   vieram (é o que está realmente em alta, sem filtro de gosto);
 * - as demais fileiras editoriais (lançamentos, datas especiais) continuam
 *   sendo o catálogo real, mas sem os títulos já vistos e na ordem do gosto
 *   quando o perfil já tem sinais;
 * - os catálogos dos add-ons deixam de virar fileiras fixas e passam a ser só
 *   o pool de candidatos das recomendações e da busca;
 * - "Escolhas para você" mistura os títulos do algoritmo com descobertas do
 *   catálogo editorial que a pessoa ainda não viu.
 */
object HomeCurator {
    private const val ALGO_STEP = 3
    private const val DISCOVERY_STEP = 2

    fun isTrending(row: HomeRow): Boolean =
        row.title.startsWith("Em alta", ignoreCase = true)

    fun feed(
        editorial: List<HomeRow>,
        addonRows: List<HomeRow>,
        u: UserData,
        now: Long = System.currentTimeMillis(),
    ): List<HomeRow> {
        val base = editorial.ifEmpty { addonRows }
        if (base.isEmpty()) return emptyList()
        // Perfil novo: sem sinais, mostra o catálogo real como está.
        if (!Recs.hasTaste(u)) return base
        return base.mapNotNull { row ->
            if (isTrending(row)) row else personalize(row, u, now)
        }
    }

    private fun personalize(row: HomeRow, u: UserData, now: Long): HomeRow? {
        if (row.items.isEmpty()) return null
        // Recs.rank tira os já vistos e os marcados com "não gostei" e ordena pelo gosto.
        val ranked = Recs.rank(row.items, u, now, alreadyUnique = true)
        if (ranked.isEmpty()) return null
        return row.copy(items = ranked)
    }

    /**
     * "Escolhas para você": mistura ~60% do algoritmo com ~40% de descobertas
     * do catálogo editorial que a pessoa ainda não viu (3 do algoritmo + 2
     * editoriais por ciclo), sem repetir. Sem sinais de gosto não existe
     * fileira personalizada (o "Em alta" real fica no lugar). [ranked] já vem
     * sem o destaque da Home.
     */
    fun picks(
        ranked: List<Meta>,
        editorial: List<HomeRow>,
        u: UserData,
        limit: Int = 24,
    ): List<Meta> {
        if (limit <= 0 || !Recs.hasTaste(u)) return emptyList()
        val seen = sameTitleMatcher(Recs.seenMetas(u))
        val algo = ranked.filter { !Artwork.isChannel(it) && u.ratingFor(it) != -1 && !seen(it) }.take(limit)
        if (algo.isEmpty()) return emptyList()
        // Primeiro lançamentos/datas especiais, depois o que estiver em alta.
        val edSource = editorial.filterNot { isTrending(it) } + editorial.filter { isTrending(it) }
        val discovery = dedupeMetas(edSource.flatMap { it.items })
            .filter { !Artwork.isChannel(it) && !seen(it) && u.ratingFor(it) != -1 }
        if (discovery.isEmpty()) return algo
        val out = ArrayList<Meta>(limit)
        var ai = 0
        var di = 0
        while (out.size < limit && (ai < algo.size || di < discovery.size)) {
            var addedAlgo = 0
            while (addedAlgo < ALGO_STEP && ai < algo.size && out.size < limit) {
                val m = algo[ai++]
                if (out.none { sameTitle(it, m) }) {
                    out += m
                    addedAlgo++
                }
            }
            var addedDiscovery = 0
            while (addedDiscovery < DISCOVERY_STEP && di < discovery.size && out.size < limit) {
                val m = discovery[di++]
                if (out.none { sameTitle(it, m) }) {
                    out += m
                    addedDiscovery++
                }
            }
        }
        return out
    }
}
