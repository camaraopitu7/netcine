package com.lumen.app

/**
 * Regras puras de escolha de trailer/clipe: só fontes oficiais ou confiáveis
 * (estúdios, distribuidoras, streaming e portais de cinema parceiros), idioma
 * (dublado pt-BR primeiro, depois pt-BR/legendado e por fim original não
 * espanhol), correspondência real de título e rejeição de canais de TV, canais
 * comuns do YouTube, paródias, fan edits, resumos, narrações, chamadas, anúncios
 * e espanhol.
 */
object TrailerPolicy {
    fun clipRaw(c: TrailerClip): String = c.sourceTitle ?: c.title

    fun clipDesc(c: TrailerClip): String = SearchRank.norm(c.description.orEmpty())

    fun hasDubMark(t: String): Boolean =
        t.contains("dublado") || t.contains("dublada") || t.contains("dublagem") ||
            // Erro de digitação comum nos títulos do Dailymotion ("Trailer Dulado").
            t.contains("dulado") || t.contains("dulada") ||
            t.contains("dual audio") || t.contains("audio em portugues") ||
            t.contains("audio portugues") || t.contains("audio em pt") ||
            t.contains("audio pt br") || t.contains("em portugues") ||
            t.contains("pt br") || t.contains("ptbr") ||
            t.contains("versao brasileira") ||
            Regex("\\bdub\\b").containsMatchIn(t)

    /**
     * O título (ou, quando o título omite, a descrição) indica áudio dublado em
     * português? O campo language do Dailymotion é pouco confiável: canais
     * marcam trailer dublado como "en" e trailer original como "pt".
     */
    fun isDubbed(c: TrailerClip): Boolean {
        // Origem oficial brasileira já confirmou áudio pt-BR (ex.: YouTube).
        if (c.audioPtBr) return true
        val t = SearchRank.norm(clipRaw(c))
        if (hasDubMark(t)) return true
        if (t.contains("legendado") || t.contains("legendada") || t.contains("subtitled") ||
            t.contains("original") || t.contains("vose")
        ) return false
        val d = clipDesc(c)
        return hasDubMark(d)
    }

    /** O título da fonte indica português (dublado, legendado ou produção nacional)? */
    fun isPortugueseClip(c: TrailerClip): Boolean {
        val lang = c.language.orEmpty()
        if (lang.equals("pt", true) || lang.equals("por", true) || lang.equals("pt-br", true)) return true
        val t = SearchRank.norm(clipRaw(c))
        return t.contains("portugues") || t.contains("brasil") || t.contains("nacional") ||
            t.contains("pt br") || t.contains("ptbr") || t.contains("dublado") ||
            t.contains("dublada") || t.contains("dublagem") || t.contains("dulado") ||
            t.contains("dulada") || t.contains("legendado") || t.contains("legendada")
    }

    // Canais oficiais brasileiros (distribuidoras, streamings e portais de cinema)
    // no YouTube e no Dailymotion. O ID é a identidade forte; o nome cobre canais
    // combinados ("Marvel Brasil e Walt Disney Studios BR"), que não têm browseId
    // próprio no resultado da busca do YouTube.
    private val BRAZILIAN_OFFICIAL_NAMES = listOf(
        "netflix brasil",
        "sony pictures brasil",
        "crunchyroll brasil",
        "warner bros pictures brasil",
        "warner bros brasil",
        "universal pictures brasil",
        "paramount brasil",
        "walt disney studios br",
        "disney brasil",
        "marvel brasil",
        "prime video brasil",
        "ingresso com",
        "hbo max brasil",
        "globoplay",
        "adorocinema",
        "filmow",
        "paris filmes",
        "parisfilmes",
        "diamond films brasil",
        "apple brasil",
        "apple tv brasil",
        "20th century studios brasil",
        "fox filmes brasil",
        "lionsgate brasil",
        "imagem filmes",
        "telecine",
        "mubi brasil",
        "star brasil",
        "disney plus brasil",
        "marvel studios brasil",
        "pixar brasil",
        "dreamworks brasil",
    )

    private val BRAZILIAN_OFFICIAL_IDS = setOf(
        "UCc1l5mTmAv2GC_PXrBpqyKQ", // Netflix Brasil
        "UC9NXpIA01HVRhYgcEbs80Nw", // Sony Pictures Brasil
        "UCVc-JLY3Db6-O48y7TS4N7Q", // Crunchyroll Brasil
        "UCEOVI4AmQE01FDKNFunkV2w", // Warner Bros. Pictures Brasil
        "UCwhVCdYsd-A32RECPqJUoPg", // Universal Pictures Brasil
        "UCgqD3GdUEfupsdY1kmFLIrw", // Paramount Brasil
        "UCAnCxJ1Weh2pUAKJW0bro0Q", // Paramount+ Brasil
        "UCP6nJ-Elnfnpjv6HQRsv1Cw", // Walt Disney Studios BR
        "UCApaSzvP6jM9rfs8UbcqD1g", // Disney+ Brasil
        "UCItRs-h8YU1wRRfP637614w", // Marvel Brasil
        "UCuNjvqjTzw9LcD9PVpTVWRA", // Prime Video Brasil
        "UC5XG4yYM-_DQ-3HPRuam76Q", // ingresso.com
        "UCR7ZwQz60rW9dK59Dirdc8w", // HBO Max Brasil
        "UCDiJeuOsv766JDMAlpbSMHg", // Globoplay
        "UCsTpk_fb5aBd-tsMyeFAnYQ", // AdoroCinema
        "UC6eYZl5bPxZGRpd4M9k1NCw", // Filmow
        "UCJmCTfaqgP5AWqfQCF21fPg", // Paris Filmes
        "UCSTx0Mxios9SL45btnJhSsQ", // Diamond Films Brasil
    )

    // Portais de cinema parceiros que publicam o trailer oficial no Dailymotion
    // (AdoroCinema, Filmow e Ingresso.com). O nome é normalizado sem acentos/pontos.
    private val TRUSTED_TRAILER_PORTALS = listOf(
        "adorocinema",
        "filmow",
        "ingresso com",
    )

    // Estúdios/distribuidoras/streaming internacionais: só valem quando a fonte
    // já vem verificada (nunca por um canal de TV ou canal comum).
    private val INTERNATIONAL_OFFICIAL_NAMES = listOf(
        "warner bros",
        "warner bros pictures",
        "sony pictures",
        "universal pictures",
        "paramount pictures",
        "walt disney studios",
        "disney",
        "marvel studios",
        "pixar",
        "lucasfilm",
        "20th century studios",
        "netflix",
        "prime video",
        "crunchyroll",
        "lionsgate",
        "a24",
        "apple tv",
    )

    fun isBrazilianOfficialChannel(owner: String?, channelId: String? = null): Boolean {
        val id = channelId?.trim().orEmpty()
        if (id.isNotEmpty() && id in BRAZILIAN_OFFICIAL_IDS) return true
        val name = SearchRank.norm(owner.orEmpty())
        if (name.isEmpty()) return false
        return BRAZILIAN_OFFICIAL_NAMES.any { n ->
            Regex("(?<![a-z0-9])" + Regex.escape(n) + "(?![a-z0-9])").containsMatchIn(name)
        }
    }

    /** Dono do canal é estúdio/distribuidora/streaming/portal oficial de trailers? */
    fun isTrustedTrailerOwner(owner: String?): Boolean {
        val name = SearchRank.norm(owner.orEmpty())
        if (name.isEmpty()) return false
        fun matches(list: List<String>) = list.any { n ->
            Regex("(?<![a-z0-9])" + Regex.escape(n) + "(?![a-z0-9])").containsMatchIn(name)
        }
        return matches(TRUSTED_TRAILER_PORTALS) ||
            matches(INTERNATIONAL_OFFICIAL_NAMES) ||
            matches(BRAZILIAN_OFFICIAL_NAMES)
    }

    /**
     * O clipe vem de uma fonte oficial/confiável? Só trailers oficiais do
     * filme/série entram no app: canal de TV, canal comum do YouTube, canal de
     * terceiro e reupload (mesmo com selo de verificado) ficam de fora.
     */
    fun isOfficialTrailerSource(c: TrailerClip): Boolean {
        if (!c.verified) return false
        return when (c.source) {
            // No YouTube, confere o dono de novo na lista oficial (defesa extra
            // contra um selo "verified" vindo de canal de TV/canal comum).
            "YouTube" -> c.verified && isBrazilianOfficialChannel(c.owner)
            // No Dailymotion, só donos da lista confiável (portais/estúdios).
            "Dailymotion" -> isTrustedTrailerOwner(c.owner)
            else -> false
        }
    }

    /** Título diz explicitamente que é legendado/original (não dublado)? */
    fun hasOriginalMark(title: String): Boolean {
        val t = SearchRank.norm(title)
        return t.contains("legendado") || t.contains("legendada") ||
            t.contains("subtitulado") || t.contains("subtitled") ||
            t.contains("original") || t.contains("vose") ||
            t.contains("audio em ingles") || t.contains("em ingles")
    }

    /**
     * Canal oficial brasileiro publica trailer dublado em pt-BR mesmo sem a
     * palavra "Dublado" no título; a exceção é quando o próprio título avisa
     * "Legendado"/"Original" ou está todo em inglês ("Official Trailer"), que
     * pode ser a peça original/legendada.
     */
    fun looksDubbedByOfficialChannel(title: String): Boolean {
        if (hasOriginalMark(title)) return false
        val t = SearchRank.norm(title)
        if (hasDubMark(t)) return true
        val ptMarks = listOf(
            "oficial", "temporada", "episodio", "estreia", "portugues", "brasil", "nacional",
            "dublado", "dublada", "dublando", "dublagem", "dulado", "dulada", "parte",
            "capitulo", "filme", "nos cinemas", "em breve", "assista", "confira", "veja",
            "data", "anuncio", "aviso", "primeiro", "ultimo", "novo", "nova",
        )
        return ptMarks.any { mark ->
            Regex("(?<![a-z0-9])" + Regex.escape(mark) + "(?![a-z0-9])").containsMatchIn(t)
        }
    }

    /** Texto com marcas de espanhol (título, descrição ou idioma declarado). */
    fun isSpanishClip(c: TrailerClip): Boolean {
        val raw = clipRaw(c).lowercase()
        val t = SearchRank.norm(clipRaw(c))
        val esWords = listOf("tráiler", "película", "español", "versión", "próximamente", "estreno", "doblaje")
        if (raw.any { it in "áéíóúñü" } && esWords.any { raw.contains(it) }) return true
        val marks = listOf(
            "doblado", "doblada", "doblaje", "subtitulado", "subtitulada", "castellano",
            "latino", "latina", "espanol", "espanola", "pelicula", "proximamente",
            "estreno", "solo en cines", "avance", "trailer espanol", "en espanol",
        )
        if (marks.any { t.contains(it) }) return true
        return c.language.equals("es", true) && !isPortugueseClip(c)
    }

    // Palavras que indicam o começo do "miolo" do vídeo (o nome do filme/série vem antes).
    val clipMarkers = setOf(
        "trailer", "teaser", "avance", "previa", "previas", "dublado", "dublada", "dublagem",
        "dulado", "dulada", "legendado", "legendada", "oficial", "official", "novo", "nova",
        "final", "hd", "4k", "cine", "cinema", "estreia", "assistir", "online", "movie", "filme",
    )
    /** Marcadores que realmente iniciam o rótulo do clipe (o nome do título vem antes). */
    val clipHardMarkers = setOf(
        "trailer", "teaser", "avance", "previa", "previas", "dublado", "dublada", "dublagem",
        "dulado", "dulada", "legendado", "legendada", "assistir", "online", "estreia",
    )
    /** Palavras fracas que podem anteceder o marcador ("Novo Trailer", "Trailer Oficial"). */
    val clipWeakTail = setOf(
        "novo", "nova", "final", "oficial", "official", "hd", "4k",
        "dublado", "dublada", "dublagem", "dulado", "dulada", "legendado", "legendada",
    )
    val clipExtra = setOf(
        "temporada", "season", "parte", "part", "capitulo", "chapter", "episodio", "episode",
        "volume", "vol", "nova", "novo", "new", "oficial", "official", "final", "hd", "4k",
        "dublado", "dulado", "dulada", "legendado", "l", "e",
        // Palavras que aparecem entre o nome do título e "Trailer" em canais
        // como "Duna Filme Trailer Dublado"; sem elas o dublado era descartado.
        "filme", "filmes", "movie", "movies", "video", "clipe", "clip", "dub",
    )
    val clipArticles = setOf("the", "a", "o", "os", "as", "um", "uma")
    val clipPartWords = setOf("parte", "part", "chapter", "capitulo", "volume", "vol")
    val clipPartRe = Regex("\\b(?:parte|part|chapter|capitulo|volume|vol)\\s+(\\d{1,2})\\b")
    val clipBad = listOf(
        "resumo", "explicado", "parodia", "fan made", "fanmade", "review", "analise",
        "react", "reaction", "reagindo", "reacao", "gameplay", "melhores momentos",
        "teoria", "curiosidades", "erros de", "making of", "bastidores", "entrevista",
        "podcast", "ao vivo", "trailer fals", "filme completo", "full movie", "compilado",
        "compilation", "episodio completo", "episodios completos",
        // Chama o espectador para o cinema/streaming em vez de ser só o trailer puro.
        "data de estreia", "data de lancamento", "estreia dia", "estreia em",
        "chega dia", "chega aos cinemas", "chega ao streaming",
        "somente nos cinemas", "so nos cinemas", "apenas nos cinemas",
        "vinheta", "chamada oficial", "divulgacao", "teaser de data", "date announcement",
        "contagem regressiva", "countdown", "comunicado", "release date",
        // Vídeos de canal/criador (muitos com a vinheta e a tela final do YouTube)
        "se inscreva", "inscreva se", "deixe seu like", "deixa seu like", "deixe o like",
        "da um like", "curta e compartilhe", "like e compartilhe", "compartilhe o video",
        "ative o sininho", "sininho", "notificacoes", "no canal", "do canal", "nosso canal",
        "meu canal", "youtube", "youtuber", "top 10", "top10", "assistir online",
        "como baixar", "tutorial", "dublado completo", "trailer completo",
        // Edições de fã, concept trailers, montagens e vídeos de análise/clickbait.
        "fan edit", "fanedit", "fan trailer", "fan made trailer", "criado por fa", "criada por fa",
        "feito por fa", "feita por fa", "edicao de fa", "concept trailer", "trailer conceitual",
        "trailer conceito", "mashup", "recut", "reeditado", "re editado", "reedicao",
        "breakdown", "analise do trailer", "trailer analisado", "explicando o trailer",
        "final explicado", "ending explained", "easter egg", "easter eggs",
        "cena pos creditos", "cenas pos creditos", "post creditos", "post credits",
        "cena deletada", "cenas deletadas", "deleted scene", "vazamento", "leaked",
        "rumor", "noticia", "novidade", "reagindo", "reacao ao trailer", "reacao trailer",
        "primeira reacao", "assistindo o trailer", "comentando o trailer",
        "voce nao viu", "voce nao percebeu", "nao acredito", "chocante", "surpreendente",
        "inacreditavel", "imperdivel", "melhor trailer", "tudo sobre", "quem e",
        "o que significa", "o que acontece", "assista antes", "nunca notou",
        "featurette", "making of oficial", "official clip", "clip oficial", "cena oficial",
        "trecho oficial", "first clip", "primeiro clipe", "exclusive clip", "clipe exclusivo",
        // Narração/locução e chamada de canal de TV: não é o trailer puro do filme/série.
        "narracao", "narrado", "narrada", "com locucao", "locucao", "locutor",
        "chamada da", "chamada de tv", "chamada na tv", "chamada para tv", "chamada record",
        "chamada globo", "chamada sbt", "chamada band", "chamada redetv",
    )
    val clipDescBad = listOf(
        "fan edit", "fanedit", "fan made", "fanmade", "criado por fa", "feito por fa",
        "concept trailer", "trailer conceitual", "mashup", "recut", "reeditado",
        "nao oficial", "not official", "unnofficial", "unofficial", "breakdown",
        "final explicado", "ending explained", "easter eggs", "pos creditos",
        "deleted scene", "cena deletada", "parodia", "parody",
        "narracao", "narrado", "narrada", "locucao", "locutor",
        "chamada da", "chamada de tv", "chamada na tv", "chamada para tv", "canal de tv",
    )

    // Palavras curtas que precisam de limite de palavra para não bloquear títulos
    // legítimos (ex.: "Spotlight" não é "spot", "Prometheus" não é "promo").
    val clipBadWords = Regex(
        "\\b(?:spot|spots|promo|promos|promocao|promocional|comercial|propaganda|" +
            "anuncio|anuncios|vinheta|intro|intros|introducao|abertura|" +
            "logotipo|logotipos|logo|logos|marca\\s+d\\s+agua|watermark|" +
            "reupload|re\\s+upload|reenvio|upado|upada|contagem\\s+regressiva|countdown|" +
            "em\\s+breve|" +
            "dia\\s+\\d{1,2}|\\d{1,2}\\s+(?:de\\s+)?[a-z]+\\s+(?:no|nos|nas|em|de)\\s+(?:streaming|cinemas|cinema|tv)|" +
            "disponivel\\s+(?:dia|em|a\\s+partir|no|na)|assista\\s+(?:dia|em|a\\s+partir)|" +
            "coming\\s+soon|somente\\s+em|apenas\\s+em)\\b",
    )

    /**
     * Descrição de canal/criador não verificado pedindo inscrição, like, bot ou
     * desviando para outro portal: normalmente é reupload com vinheta/logo e
     * propaganda no começo ou no fim do vídeo. Canais verificados (Filmow,
     * AdoroCinema, distribuidoras) podem ter rodapé promocional sem que o
     * trailer deixe de ser limpo, então só bloqueia quando não é verificado.
     */
    private val creatorSpamMarks = listOf(
        "youtube", "youtu be", "se inscreva", "inscreva se", "sininho",
        "curta e compartilhe", "like e compartilhe", "compartilhe o video",
        "ative o", "notificacoes", "no canal", "do canal", "nosso canal",
        "nossos canais", "meu canal", "link abaixo", "bot de filmes",
        "bot de series", "bot de animes", "acessar bot", "portal super filmes",
        "portal de filmes", "baixe nosso app", "baixe nossos apps",
        "baixe o app", "baixe nosso aplicativo", "nossa pagina",
        "instagram", "facebook", "telegram", "tiktok", "whatsapp",
    )

    fun isCreatorSpam(description: String?, verified: Boolean): Boolean {
        if (verified) return false
        val d = SearchRank.norm(description.orEmpty())
        if (d.isEmpty()) return false
        return creatorSpamMarks.any { d.contains(it) }
    }

    /**
     * Nome que vem antes de "Trailer/Teaser/Dublado..." no título do vídeo, com os
     * números por extenso/romanos padronizados ("Parte Dois" = "Part Two" = "Parte 2").
     * Se o vídeo começa com "Trailer Oficial | Nome...", usa também o trecho depois.
     */
    fun clipBaseTokens(raw: String, year: String?): List<List<String>> {
        val ts = SearchRank.clipTokens(raw)
        fun clean(list: List<String>): List<String> = if (year != null) list.filter { it != year } else list
        val out = ArrayList<List<String>>()
        fun push(list: List<String>) {
            if (list.isEmpty()) return
            val k = list.joinToString(" ")
            if (out.none { it.joinToString(" ") == k }) out += list
        }
        // Corta só no primeiro marcador forte, para títulos como "Um Novo Dia" ou
        // "Destino Final" não perderem palavras que também são marcadores fracos.
        val cut = ts.indexOfFirst { it in clipHardMarkers }
        if (cut > 0) {
            val head = clean(ts.take(cut))
            push(head)
            var end = head.size
            while (end > 0 && head[end - 1] in clipWeakTail) end--
            if (end > 0 && end < head.size) push(head.take(end))
        } else if (cut == -1) {
            push(clean(ts))
        }
        if (out.isEmpty()) {
            var i = 0
            while (i < ts.size) {
                val tok = ts[i]
                val n = tok.toIntOrNull()
                if (tok in clipMarkers || (n != null && n in 1..9)) i++ else break
            }
            push(clean(ts.drop(i)))
        }
        return out
    }

    /** Chave do título do trailer (sem marcadores como "trailer dublado", "4K"...). */
    fun clipTitleKey(c: TrailerClip): String {
        val raw = clipRaw(c)
        return clipBaseTokens(raw, null).firstOrNull()?.joinToString(" ")
            ?: SearchRank.clipTokens(raw).joinToString(" ")
    }

    /** Assinatura para não repetir o mesmo trailer vindo de canais/IDs diferentes. */
    fun clipSignature(c: TrailerClip): String {
        val d = c.durationSeconds
        val bucket = if (d > 0) Math.round(d / 5.0) else 0L
        return clipTitleKey(c) + "|" + bucket
    }

    fun dedupeClips(list: List<TrailerClip>): List<TrailerClip> {
        val seenId = HashSet<String>()
        val seenSig = HashSet<String>()
        val out = ArrayList<TrailerClip>()
        for (c in list) {
            if (!seenId.add(c.id)) continue
            if (!seenSig.add(clipSignature(c))) continue
            out += c
        }
        return out
    }

    /** Nomes alternativos do título (original + localizados), com e sem artigo inicial. */
    fun clipAliasVariants(aliases: List<String>): List<List<String>> {
        val out = ArrayList<List<String>>()
        val seen = HashSet<String>()
        for (a in aliases) {
            val toks = SearchRank.clipTokens(a)
            if (toks.isEmpty()) continue
            val list = ArrayList<List<String>>()
            list += toks
            if (toks.size > 1 && toks[0] in clipArticles) list += toks.drop(1)
            for (v in list) {
                val k = v.joinToString(" ")
                if (k.isNotEmpty() && seen.add(k)) out += v
            }
        }
        return out.sortedByDescending { it.size }
    }

    /** 100 = nome do vídeo é exatamente o título; 80 = título + temporada/parte/ligação. */
    fun clipBaseMatch(alias: List<String>, base: List<String>, isSeries: Boolean): Int {
        if (alias.isEmpty() || base.isEmpty()) return 0
        if (base == alias) return 100
        if (base.size > alias.size && base.subList(0, alias.size) == alias) {
            val extra = base.subList(alias.size, base.size)
            // Em filme, número solto depois do título é sequência/parte errada; extras
            // só valem se forem palavras de ligação. Em série, temporada e episódio valem
            // (inclusive o número: "Wandinha: Temporada 2" -> extra [temporada, 2]).
            if (isSeries || extra.all {
                    it in clipExtra || it.toIntOrNull() != null || Regex("^[ts]\\d{1,2}$").matches(it)
                }
            ) return 80
        }
        return 0
    }

    fun clipMatch(aliases: List<String>, c: TrailerClip, isSeries: Boolean, year: String?): Int {
        val variants = clipAliasVariants(aliases)
        if (variants.isEmpty()) return 0
        var best = 0
        for (base in clipBaseTokens(clipRaw(c), year)) {
            for (v in variants) {
                val s = clipBaseMatch(v, base, isSeries)
                if (s > best) best = s
                if (best == 100) return 100
            }
        }
        return best
    }

    /** Parte/sequência que o próprio título pede ("Parte 2", "Part Two", "II", "Inside Out 2"). */
    fun clipExpectedPart(aliases: List<String>): Int {
        val toks = SearchRank.clipTokens(aliases.firstOrNull().orEmpty())
        for (i in toks.indices) {
            if (toks[i] in clipPartWords && i + 1 < toks.size) {
                val n = toks[i + 1].toIntOrNull()
                if (n != null && n in 1..20) return n
            }
        }
        val last = toks.lastOrNull()?.toIntOrNull()
        if (last != null && last in 2..20) return last
        return 1
    }

    /** Parte/sequência dita no título do vídeo ("Duna: Parte 3" -> 3), quando houver. */
    fun clipResultPart(title: String): Int? {
        val t = SearchRank.clipTokens(title).joinToString(" ")
        return clipPartRe.find(t)?.groupValues?.get(1)?.toIntOrNull()
    }

    /** O título do vídeo cita outro ano (trailer do filme antigo/continuação errada)? */
    fun clipYearMismatch(c: TrailerClip, year: String?): Boolean {
        if (year == null || year.length != 4) return false
        val years = Regex("\\b(?:19|20)\\d{2}\\b").findAll(clipRaw(c)).map { it.value }.toList()
        if (years.isEmpty()) return false
        return year !in years
    }

    /**
     * Uma nota do clipe: dublado em português vale muito mais que legendado/idioma
     * original, e marcas de espanhol/outros idiomas derrubam o resultado. Duração de
     * trailer ganha pontos; vídeo longo perde, para não abrir "filme completo".
     */
    fun clipScore(c: TrailerClip, aliases: List<String>, year: String?, isSeries: Boolean): Int {
        val raw = clipRaw(c)
        val t = SearchRank.norm(raw)
        val lang = c.language?.lowercase().orEmpty()
        var s = 0
        if (isDubbed(c)) {
            // Dublado em pt-BR vence qualquer original/legendado, venha de onde vier.
            s += 320
        } else if (languageTier(c) == 2) {
            // Reserva em português (legendado/declarado pt) antes do original.
            s += 48
        }
        if (lang == "pt" || lang == "por" || lang == "pt-br") s += 12
        if (isSpanishClip(c)) s -= 160
        else if (lang in setOf("es", "fr", "it", "de", "ja", "ko", "ru", "ar")) s -= 40
        // Só fontes oficiais/confiáveis chegam até aqui (ver isOfficialTrailerSource);
        // a verificação continua somando para desempatar fontes confiáveis.
        if (c.verified) s += 18 else s -= 6
        if (t.contains("oficial") || t.contains("official")) s += 12
        if (Regex("\\bofficial trailer\\b|\\btrailer oficial\\b").containsMatchIn(t)) s += 22
        // O trailer principal vale mais que teaser, "special look" ou chamada curta;
        // "Trailer Final" costuma ser o trailer principal completo do lançamento.
        val isTrailerWord = Regex("\\btrailers?\\b").containsMatchIn(t)
        if (isTrailerWord) s += 25
        if (Regex("\\btrailer\\s+(?:final|oficial|official)\\b").containsMatchIn(t)) s += 15
        if (Regex("\\bteasers?\\b").containsMatchIn(t)) s -= 90
        if (t.contains("special look") || t.contains("first look") || t.contains("primeiro olhar")) s -= 45
        if (Regex("\\btrailer\\s*(?:#|n[ºo°]?\\.?\\s*)?[2-9]\\b").containsMatchIn(t)) s -= 10
        if (Regex("\\b(?:trailer|teaser)\\s+(?:oficial dublado|dublado)\\b").containsMatchIn(t)) s += 10
        if (year != null && t.contains(year)) s += 16
        val match = clipMatch(aliases, c, isSeries, year)
        if (match == 100) {
            val longest = aliases.maxOfOrNull { SearchRank.clipTokens(it).size } ?: 1
            s += 78 + minOf(20, longest * 4)
        } else if (match > 0) {
            s += 50
        }
        // Alta qualidade: 4K/UHD/1080p/full HD valem mais que um trailer em baixa resolução.
        val hd = Regex("\\b(?:4k|uhd|hd|1080p|fullhd|full hd|ultra hd|alta qualidade|qualidade maxima)\\b")
            .containsMatchIn(t)
        if (hd) s += 18
        val d = c.durationSeconds
        // Trailer principal costuma ter 1:30 a 2:30; os de ~1 min são chamadas curtas.
        if (d in 85..210) s += 28
        else if (d in 45..84) s += 18
        else if (d in 211..260) s += 20
        else if (d in 30..44) s += 10
        else if (d in 261..330) s += 4
        else if (d > 360) s -= 60
        else if (d in 1..29) s += 2
        return s
    }

    /**
     * Provavelmente tem áudio em inglês (trailer original/legendado de produção
     * estrangeira). Dublado nunca conta como inglês, mesmo quando o Dailymotion
     * marca o vídeo como language: en (caso da AdoroCinema).
     */
    fun isEnglishAudio(c: TrailerClip): Boolean {
        if (isDubbed(c)) return false
        if (isSpanishClip(c)) return false
        val lang = c.language.orEmpty().lowercase()
        val t = SearchRank.norm(clipRaw(c))
        // Marca explícita de legendado/original vence o campo language, que o
        // Dailymotion preenche errado com frequência (dublado como "en",
        // original como "pt").
        if (isPortugueseSubbed(c) || t.contains("original") || t.contains("subtitled")) return true
        // Sem marca de legendado/original, um vídeo declarado em português é
        // áudio em português. Antes ele era tratado como inglês só por não ter a
        // palavra "português/brasil" no título, e trailers dublados/em pt-BR
        // perdiam para os "legendados" da AdoroCinema/Filmow.
        if (lang == "pt" || lang == "por" || lang == "pt-br") return false
        return true
    }

    /**
     * Português com certeza: dublado ou com marca explícita no título. O campo
     * language sozinho não basta (o Dailymotion marca trailer original de canal
     * gringo como "pt"), e a descrição costuma citar "Brasil" em texto de
     * divulgação, então só o título vale aqui.
     */
    fun isConfidentPortuguese(c: TrailerClip): Boolean {
        if (isDubbed(c)) return true
        val t = SearchRank.norm(clipRaw(c))
        val marks = listOf(
            "portugues", "brasil", "nacional", "pt br", "ptbr", "dublado", "dublada",
            "dublagem", "dulado", "dulada",
        )
        return marks.any { t.contains(it) }
    }

    fun isPortugueseSubbed(c: TrailerClip): Boolean {
        val t = SearchRank.norm(clipRaw(c))
        if (t.contains("legendado") || t.contains("legendada") || t.contains("subtitulado") || t.contains("vose")) return true
        val d = clipDesc(c)
        return d.contains("legendado") || d.contains("legendada") || d.contains("subtitulado") || d.contains("vose")
    }

    /**
     * Prioridade de idioma do clipe:
     * 3 = dublado em pt-BR, 2 = pt-BR/legendado, 1 = original não espanhol,
     * -1 = espanhol (sempre descartado). A fonte oficial é conferida antes em
     * clipRelevant/isOfficialTrailerSource.
     */
    fun languageTier(c: TrailerClip): Int {
        if (isSpanishClip(c)) return -1
        if (isDubbed(c)) return 3
        if (isConfidentPortuguese(c) || isPortugueseSubbed(c) || isPortugueseClip(c)) return 2
        return 1
    }

    /**
     * Ordena por prioridade de idioma sem descartar o fallback não espanhol:
     * dublado pt-BR primeiro; se não houver, pt-BR/legendado; por fim original.
     * Espanhol nunca entra. A ordenação é estável dentro de cada faixa.
     */
    fun bestLanguageClips(list: List<TrailerClip>): List<TrailerClip> =
        list.filter { languageTier(it) > 0 }.sortedByDescending { languageTier(it) }

    fun rankedRelevant(
        list: List<TrailerClip>,
        aliases: List<String>,
        year: String?,
        isSeries: Boolean,
        ok: (TrailerClip) -> Boolean,
    ): List<TrailerClip> {
        val relevant = list
            .filter { ok(it) && !isSpanishClip(it) && clipRelevant(aliases, it, year, isSeries) }
            .sortedWith(compareByDescending<TrailerClip> { clipScore(it, aliases, year, isSeries) })
        return dedupeClips(relevant)
    }

    // Nomes de personagens/franquias usados como isca em títulos de vídeos que não
    // são o trailer do título pedido ("Vingadores ... | THOR ..."). Só barra quando
    // o nome não faz parte do título/aliases originais.
    val clipClickbaitNames = listOf(
        "thor", "loki", "thanos", "hulk", "coringa", "batman", "superman", "homem aranha",
        "homem de ferro", "capitao america", "doutor estranho", "feiticeira escarlate",
        "pantera negra", "deadpool", "wolverine", "venom", "flash", "aquaman",
        "mulher maravilha", "goku", "naruto", "luffy", "sonic", "mario",
    )

    /** Título do vídeo indica anúncio/data/vinheta/fan edit em vez de trailer puro? */
    fun isPromoOrAnnouncement(c: TrailerClip): Boolean {
        val t = SearchRank.norm(clipRaw(c))
        if (clipBad.any { t.contains(it) }) return true
        if (clipBadWords.containsMatchIn(t)) return true
        val d = clipDesc(c)
        if (clipDescBad.any { d.contains(it) }) return true
        return !c.verified && isCreatorSpam(c.description, verified = false)
    }

    fun hasClickbaitName(aliases: List<String>, c: TrailerClip): Boolean {
        val t = SearchRank.norm(clipRaw(c))
        val known = aliases.joinToString(" ") { SearchRank.norm(it) }
        fun has(text: String, n: String): Boolean =
            Regex("(?<![a-z0-9])" + Regex.escape(n) + "(?![a-z0-9])").containsMatchIn(text)
        return clipClickbaitNames.any { n -> has(t, n) && !has(known, n) }
    }

    /** O resultado realmente é trailer do título pedido (e não resumo, reação, sequência ou outro filme)? */
    fun clipRelevant(aliases: List<String>, c: TrailerClip, year: String? = null, isSeries: Boolean = false): Boolean {
        val raw = clipRaw(c)
        val t = SearchRank.norm(raw)
        if (!isOfficialTrailerSource(c)) return false
        if (c.spam) return false
        if (isPromoOrAnnouncement(c)) return false
        if (hasClickbaitName(aliases, c)) return false
        if (!(t.contains("trailer") || t.contains("teaser") || t.contains("avance") ||
                t.contains("previa") || t.contains("previas"))
        ) return false
        if (c.durationSeconds > 0 && c.durationSeconds !in 12..360) return false
        if (isSpanishClip(c)) return false
        if (!isSeries && clipYearMismatch(c, year)) return false
        if (clipMatch(aliases, c, isSeries, year) <= 0) return false
        if (!isSeries) {
            val exp = clipExpectedPart(aliases)
            val got = clipResultPart(raw)
            if (got != null && got != exp) return false
        }
        return true
    }

    fun mentionsSeason(title: String, season: Int): Boolean {
        val t = SearchRank.norm(title)
        if (t.contains("temporada $season") || t.contains("season $season") ||
            t.contains("${season}ª") || t.contains("${season}a temporada")
        ) return true
        return Regex("\\bt$season\\b").containsMatchIn(t) ||
            Regex("\\bs0?$season\\b").containsMatchIn(t)
    }

    fun labelClips(list: List<TrailerClip>): List<TrailerClip> =
        list.mapIndexed { i, c ->
            c.copy(
                title = if (i == 0) "Trailer oficial" else "Trailer ${i + 1}",
                season = null,
            )
        }
}

/**
 * Estado visível da prévia nos detalhes (celular e TV). Enquanto a busca está
 * em andamento mostra carregamento; depois de uma falha/timeout sem clipe,
 * oferece "Tentar prévia" em vez de deixar a capa silenciosa para sempre.
 */
object TrailerDetailPolicy {
    enum class PreviewState { LOADING, READY, UNAVAILABLE }

    fun state(pending: Boolean, hasClip: Boolean): PreviewState = when {
        hasClip -> PreviewState.READY
        pending -> PreviewState.LOADING
        else -> PreviewState.UNAVAILABLE
    }

    fun showRetry(pending: Boolean, hasClip: Boolean): Boolean =
        state(pending, hasClip) == PreviewState.UNAVAILABLE
}
