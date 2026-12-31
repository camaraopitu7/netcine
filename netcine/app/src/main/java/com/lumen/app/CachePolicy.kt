package com.lumen.app

/** Resultado da consulta a um cache com TTL curto + revalidação em segundo plano. */
enum class CacheVerdict { MISS, FRESH, REFRESH, STALE, EXPIRED }

/**
 * Política de cache estilo "stale-while-revalidate": até [softTtlMs] o valor é
 * usado sem tocar na rede; entre [softTtlMs] e [maxStaleMs] ele ainda é servido
 * na hora, mas uma atualização é disparada em segundo plano; depois disso, só
 * uma busca nova resolve.
 */
class CachePolicy(
    val softTtlMs: Long,
    val hardTtlMs: Long,
    val maxStaleMs: Long,
) {
    init {
        require(softTtlMs >= 0L && softTtlMs <= hardTtlMs && hardTtlMs <= maxStaleMs) {
            "TTLs inválidos: $softTtlMs / $hardTtlMs / $maxStaleMs"
        }
    }

    fun verdict(ageMs: Long, present: Boolean = true): CacheVerdict {
        if (!present) return CacheVerdict.MISS
        // Relógio andou para trás: trata como recente em vez de descartar.
        if (ageMs < 0L) return CacheVerdict.FRESH
        return when {
            ageMs <= softTtlMs -> CacheVerdict.FRESH
            ageMs <= hardTtlMs -> CacheVerdict.REFRESH
            ageMs <= maxStaleMs -> CacheVerdict.STALE
            else -> CacheVerdict.EXPIRED
        }
    }

    /** Pode ser servido na hora? */
    fun usable(verdict: CacheVerdict): Boolean =
        verdict == CacheVerdict.FRESH || verdict == CacheVerdict.REFRESH || verdict == CacheVerdict.STALE

    /** Deve disparar atualização em segundo plano? */
    fun needsRefresh(verdict: CacheVerdict): Boolean =
        verdict == CacheVerdict.REFRESH || verdict == CacheVerdict.STALE

    fun needsRefresh(ageMs: Long, present: Boolean = true): Boolean = needsRefresh(verdict(ageMs, present))
}

/** Ajustes de tempo das fontes, trailers e caches (valores únicos para app e testes). */
object SpeedTuning {
    // Fontes: teto por add-on depois de entrar na fila e fila maior que os 12
    // add-ons padrão, para que todos larguem juntos.
    const val STREAM_ADDON_TIMEOUT_MS = 5_000L
    const val STREAM_GATE = 16
    const val WARM_STREAMS_TIMEOUT_MS = 16_000L
    const val FIRST_STREAMS_TIMEOUT_MS = 7_000L
    // Catálogos da Home em lotes pequenos: sobram vagas na fila compartilhada
    // (gate(8)) para detalhes, legendas e outras ações iniciadas pela pessoa.
    const val HOME_CATALOG_CONCURRENCY = 4
    // Trabalho de trailer/prefetch em segundo plano não fica pendurado para
    // sempre enquanto o player principal está aberto; tenta de novo depois.
    const val BACKGROUND_IDLE_WAIT_MS = 4_000L
    // Esperas curtas quando já existe uma fonte tocável (torrent/dublado).
    // Curtas de propósito: o que chegou já pode tocar, e uma fonte melhor que
    // apareça depois entra na lista para troca automática se a atual falhar.
    const val DUB_WAIT_MS = 900L
    const val DIRECT_WAIT_MS = 600L
    // Fonte só em 480p/360p: espera um instante por 720p/1080p/4K antes de abrir.
    const val QUALITY_WAIT_MS = 450L
    // Ainda há add-ons respondendo e só chegou torrent: espera um instante por um
    // link direto (ex.: Stravo/FenixFlix em ~1,4 s) antes de abrir o torrent lento.
    const val DIRECT_SOURCE_WAIT_MS = 1_800L

    // Cache dos manifests dos add-ons: dentro da janela curta nem toca a rede.
    val manifestCache = CachePolicy(
        softTtlMs = 30 * 60_000L,
        hardTtlMs = 6 * 3600_000L,
        maxStaleMs = 14 * 24 * 3600_000L,
    )

    // Cache de links de vídeo: renovado cedo e servido vencido por até 25 min.
    val streamsCache = CachePolicy(
        softTtlMs = 2 * 60_000L,
        hardTtlMs = 4 * 60_000L,
        maxStaleMs = 25 * 60_000L,
    )

    // Catálogos da Home: evita rebuscar tudo ao reabrir o app em poucos minutos.
    val catalogCache = CachePolicy(
        softTtlMs = 5 * 60_000L,
        hardTtlMs = 30 * 60_000L,
        maxStaleMs = 14 * 24 * 3600_000L,
    )

    // Lista de trailers: fica guardada por até 14 dias, revalidando após 2 dias.
    val trailerListCache = CachePolicy(
        softTtlMs = 2 * 24 * 3600_000L,
        hardTtlMs = 7 * 24 * 3600_000L,
        maxStaleMs = 14 * 24 * 3600_000L,
    )

    // Endereço de trailer: renova quando faltam menos de 5 min para expirar.
    const val TRAILER_STREAM_REFRESH_WINDOW_MS = 5 * 60_000L
}

/**
 * Regra pura de quanto esperar por uma fonte melhor quando um lote já trouxe
 * algo tocável. Link direto na qualidade preferida (4K/1080p/720p/desconhecida)
 * e no idioma preferido começa na hora; só vale a pena segurar alguns ms quando
 * ainda não há link direto, quando a qualidade é baixa ou quando falta a dublagem.
 */
object StreamWaitPolicy {
    const val READY_WAIT_MS = 0L
    const val TORRENT_ONLY_WAIT_MS = 600L
    const val LOW_QUALITY_WAIT_MS = 450L
    const val LANGUAGE_WAIT_MS = 900L
    const val NO_PLAYABLE_WAIT_MS = 900L

    fun waitMs(
        playableCount: Int,
        directAny: Boolean,
        directMeetsFloor: Boolean,
        onlyTorrents: Boolean,
    ): Long = when {
        playableCount <= 0 -> NO_PLAYABLE_WAIT_MS
        directMeetsFloor -> READY_WAIT_MS
        directAny -> LOW_QUALITY_WAIT_MS
        onlyTorrents -> TORRENT_ONLY_WAIT_MS
        else -> LANGUAGE_WAIT_MS
    }
}

/**
 * Regras puras da escolha automática de fonte: o que pode tocar sozinho, o que
 * é torrent lento e quanto ainda vale esperar quando só há torrent (ou nada
 * tocável) e a busca continua ativa em segundo plano.
 */
object StartSourcePolicy {
    const val TORRENT_HEALTHY_SEEDERS = 3

    private val BAD_SOURCE_MARKS = listOf(
        "hdcam", "camrip", "telesync", "hdts", "telecine", " cam ",
    )

    /** Cópia CAM/TS ou torrent sem sementes conhecidas não é escolha automática. */
    fun isAutoPlayable(s: StreamItem): Boolean {
        val text = (s.name + " " + s.title + " " + s.torrentFileName).lowercase()
        if (BAD_SOURCE_MARKS.any { it in text }) return false
        if (s.torrent && s.seeders == 0) return false
        return true
    }

    /** Torrent com 1–2 sementes conhecidas fica como reserva atrás de links diretos. */
    fun isSlowTorrent(s: StreamItem): Boolean =
        s.torrent && s.seeders in 1 until TORRENT_HEALTHY_SEEDERS

    /**
     * A fonte lembrada de uma reprodução anterior não pode passar na frente de
     * um link direto já pronto no cache: torrent lembrado só reabre na hora se
     * não houver link direto compatível e preferencial disponível.
     */
    fun canReuseRemembered(
        remembered: StreamItem,
        cached: List<StreamItem>?,
        wantsAd: Boolean,
        wantsPt: Boolean,
    ): Boolean {
        if (isSlowTorrent(remembered)) return false
        if (remembered.torrent && cached != null && hasDirectReady(cached, wantsAd, wantsPt)) return false
        return true
    }

    /** Já existe link direto tocável, na qualidade/idioma/AD preferidos? */
    fun hasDirectReady(items: List<StreamItem>, wantsAd: Boolean, wantsPt: Boolean): Boolean =
        items.any { s ->
            val ptOk = when {
                wantsPt -> QualityPolicy.hasPtAudio(s)
                // Fonte que declara explicitamente só idiomas estrangeiros não
                // é a "pronta em pt" mesmo quando o perfil não pede pt? Aqui o
                // perfil não exige pt, então qualquer fonte direta serve.
                else -> true
            }
            isAutoPlayable(s) && !s.torrent && QualityPolicy.meetsPreferredFloor(s) &&
                ptOk &&
                (!wantsAd || (s.audioDescription && (!wantsPt || s.adPortuguese)))
        }

    fun hasPlayable(items: List<StreamItem>): Boolean = items.any(::isAutoPlayable)

    /**
     * Quanto esperar por uma fonte melhor com a busca ainda ativa.
     * 0 = não esperar; [SpeedTuning.DIRECT_SOURCE_WAIT_MS] quando já há algo
     * tocável (ex.: torrent) e um link direto ainda pode chegar;
     * [SpeedTuning.FIRST_STREAMS_TIMEOUT_MS] quando nada tocável chegou.
     */
    fun waitBudgetMs(
        items: List<StreamItem>,
        active: Boolean,
        final: Boolean,
        wantsAd: Boolean,
        wantsPt: Boolean,
    ): Long {
        if (!active || final) return 0L
        if (hasDirectReady(items, wantsAd, wantsPt)) return 0L
        return if (hasPlayable(items)) SpeedTuning.DIRECT_SOURCE_WAIT_MS
        else SpeedTuning.FIRST_STREAMS_TIMEOUT_MS
    }
}

/**
 * Legendas guardadas em memória: validade curta (como as fontes) e descarte
 * das URLs que já venceram pelo próprio endereço assinado.
 */
object SubtitleCachePolicy {
    const val MAX_AGE_MS = 25 * 60_000L

    fun usable(items: List<SubtitleItem>, cachedAt: Long, now: Long): List<SubtitleItem> {
        if (cachedAt <= 0L) return emptyList()
        if (now - cachedAt > MAX_AGE_MS) return emptyList()
        val fresh = items.filterNot { SignedUrlExpiryPolicy.isExpired(it.url, now) }
        return if (fresh.size == items.size) items else fresh
    }
}

/**
 * Cache em disco do player principal: só VOD HTTP(S). Live nunca se repete;
 * torrent e arquivo local já têm leitura própria; prévia e exportação de clipe
 * não devem escrever no mesmo cache do player.
 */
object MediaCachePolicy {
    fun eligible(url: String, live: Boolean, torrent: Boolean, mainPlayer: Boolean): Boolean {
        if (!mainPlayer || live || torrent) return false
        return url.startsWith("http://", true) || url.startsWith("https://", true)
    }
}

/**
 * Validade da última fonte lembrada do título: links diretos expiram rápido e
 * não podem ser reabertos horas depois; o ímã de torrent continua o mesmo.
 */
object RememberedSourcePolicy {
    const val DIRECT_TTL_MS = 30 * 60_000L
    const val TORRENT_TTL_MS = 6 * 60 * 60_000L

    fun ttlMs(torrent: Boolean): Long = if (torrent) TORRENT_TTL_MS else DIRECT_TTL_MS

    fun isFresh(ageMs: Long, torrent: Boolean): Boolean {
        if (ageMs < 0L) return true
        return ageMs <= ttlMs(torrent)
    }
}

/** Tempos de espera do player antes de trocar de fonte sozinho. */
object PlaybackTimeoutPolicy {
    const val PHONE_TORRENT_START_MS = 20_000L
    const val TV_TORRENT_START_MS = 45_000L
    const val HTTP_START_MS = 8_000L
    const val TORRENT_STALL_MS = 20_000L
    const val HTTP_STALL_MS = 7_000L

    fun startMs(torrent: Boolean, tv: Boolean): Long = when {
        !torrent -> HTTP_START_MS
        tv -> TV_TORRENT_START_MS
        else -> PHONE_TORRENT_START_MS
    }

    fun stallMs(torrent: Boolean): Long = if (torrent) TORRENT_STALL_MS else HTTP_STALL_MS
}
