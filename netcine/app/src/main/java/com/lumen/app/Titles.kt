package com.lumen.app

/**
 * Títulos em pt-BR usados no Brasil. A tradução automática serve de reserva,
 * mas nomes de franquias e títulos consagrados são corrigidos aqui para não
 * virarem traduções literais erradas (ex.: "The Last of Us" ou "Wandinha").
 * Chaves já normalizadas com SearchRank.norm (minúsculas, sem acento, sem pontuação).
 */
object Titles {
    private val CURATED: Map<String, String> = mapOf(
        "avatar the last airbender" to "Avatar: A Lenda de Aang",
        "avatar a lenda de aang" to "Avatar: A Lenda de Aang",
        "avatar o ultimo mestre do ar" to "Avatar: O Último Mestre do Ar",
        "the legend of korra" to "A Lenda de Korra",
        "avatar the way of water" to "Avatar: O Caminho da Água",
        "avatar fire and ash" to "Avatar: Fogo e Cinzas",
        "avatar fogo e cinzas" to "Avatar: Fogo e Cinzas",
        "spider man brand new day" to "Homem-Aranha: Um Novo Dia",
        "spider man no way home" to "Homem-Aranha: Sem Volta para Casa",
        "spider man homecoming" to "Homem-Aranha: De Volta ao Lar",
        "spider man far from home" to "Homem-Aranha: Longe de Casa",
        "spider man across the spider verse" to "Homem-Aranha: Através do Aranhaverso",
        "spider man into the spider verse" to "Homem-Aranha: No Aranhaverso",
        "the amazing spider man" to "O Espetacular Homem-Aranha",
        "the amazing spider man 2" to "O Espetacular Homem-Aranha 2",
        "avengers age of ultron" to "Vingadores: Era de Ultron",
        "avengers doomsday" to "Vingadores: Doutor Destino",
        "avengers secret wars" to "Vingadores: Guerras Secretas",
        "avengers endgame" to "Vingadores: Ultimato",
        "avengers infinity war" to "Vingadores: Guerra Infinita",
        "the avengers" to "Os Vingadores",
        "doctor strange" to "Doutor Estranho",
        "doutor estranho" to "Doutor Estranho",
        "doctor strange in the multiverse of madness" to "Doutor Estranho no Multiverso da Loucura",
        "doutor estranho no multiverso da loucura" to "Doutor Estranho no Multiverso da Loucura",
        "captain america the first avenger" to "Capitão América: O Primeiro Vingador",
        "captain america the winter soldier" to "Capitão América 2: O Soldado Invernal",
        "captain america civil war" to "Capitão América: Guerra Civil",
        "iron man" to "Homem de Ferro",
        "iron man 2" to "Homem de Ferro 2",
        "iron man 3" to "Homem de Ferro 3",
        "thor" to "Thor",
        "thor ragnarok" to "Thor: Ragnarok",
        "thor love and thunder" to "Thor: Amor e Trovão",
        "black panther" to "Pantera Negra",
        "black panther wakanda forever" to "Pantera Negra: Wakanda Para Sempre",
        "guardians of the galaxy" to "Guardiões da Galáxia",
        "guardians of the galaxy vol 2" to "Guardiões da Galáxia Vol. 2",
        "guardians of the galaxy vol 3" to "Guardiões da Galáxia Vol. 3",
        "venom" to "Venom",
        "venom let there be carnage" to "Venom: Tempo de Carnificina",
        "ant man" to "Homem-Formiga",
        "ant man and the wasp" to "Homem-Formiga e a Vespa",
        "ant man and the wasp quantumania" to "Homem-Formiga e a Vespa: Quantumania",
        "captain marvel" to "Capitã Marvel",
        "the marvels" to "As Marvels",
        "eternals" to "Eternos",
        "shang chi and the legend of the ten rings" to "Shang-Chi e a Lenda dos Dez Anéis",
        "capitao america o primeiro vingador" to "Capitão América: O Primeiro Vingador",
        "capitao america o soldado invernal" to "Capitão América 2: O Soldado Invernal",
        "capitao america guerra civil" to "Capitão América: Guerra Civil",
        "capitao america admirivel mundo novo" to "Capitão América: Admirável Mundo Novo",
        "o cavaleiro das trevas" to "O Cavaleiro das Trevas",
        "a roda do tempo" to "A Roda do Tempo",
        "o problema dos 3 corpos" to "O Problema dos 3 Corpos",
        "a queda da casa usher" to "A Queda da Casa Usher",
        "residencia oficial" to "Residência Oficial",
        "captain america brave new world" to "Capitão América: Admirável Mundo Novo",
        "fantastic four first steps" to "Quarteto Fantástico: Primeiros Passos",
        "the fantastic four first steps" to "Quarteto Fantástico: Primeiros Passos",
        "wednesday" to "Wandinha",
        "squid game" to "Round 6",
        "the last of us" to "The Last of Us",
        "the boys" to "The Boys",
        "one piece" to "One Piece",
        "arcane" to "Arcane",
        "stranger things" to "Stranger Things",
        "the witcher" to "The Witcher",
        "game of thrones" to "Game of Thrones",
        "house of the dragon" to "A Casa do Dragão",
        "breaking bad" to "Breaking Bad",
        "better call saul" to "Better Call Saul",
        "friends" to "Friends",
        "the office" to "The Office",
        "lost" to "Lost",
        "dark" to "Dark",
        "elite" to "Elite",
        "narcos" to "Narcos",
        "peaky blinders" to "Peaky Blinders",
        "the crown" to "The Crown",
        "the walking dead" to "The Walking Dead",
        "the umbrella academy" to "The Umbrella Academy",
        "the sandman" to "Sandman",
        "the last kingdom" to "O Último Reino",
        "the mandalorian" to "O Mandaloriano",
        "moon knight" to "Cavaleiro da Lua",
        "the bear" to "O Urso",
        "severance" to "Ruptura",
        "succession" to "Succession",
        "euphoria" to "Euphoria",
        "ted lasso" to "Ted Lasso",
        "the white lotus" to "The White Lotus",
        "house of cards" to "House of Cards",
        "black mirror" to "Black Mirror",
        "the flash" to "The Flash",
        "grey s anatomy" to "Grey's Anatomy",
        "prison break" to "Prison Break",
        "how i met your mother" to "How I Met Your Mother",
        "the big bang theory" to "The Big Bang Theory",
        "rick and morty" to "Rick and Morty",
        "south park" to "South Park",
        "the simpsons" to "Os Simpsons",
        "family guy" to "Uma Família da Pesada",
        "attack on titan" to "Attack on Titan",
        "demon slayer" to "Demon Slayer",
        "jujutsu kaisen" to "Jujutsu Kaisen",
        "my hero academia" to "My Hero Academia",
        "hunter x hunter" to "Hunter x Hunter",
        "dragon ball" to "Dragon Ball",
        "dragon ball z" to "Dragon Ball Z",
        "dragon ball super" to "Dragon Ball Super",
        "solo leveling" to "Solo Leveling",
        "naruto" to "Naruto",
        "bleach" to "Bleach",
        "pokemon" to "Pokémon",
        "invincible" to "Invencível",
        "dune" to "Duna",
        "dune part two" to "Duna: Parte 2",
        "dune part three" to "Duna: Parte 3",
        "inception" to "A Origem",
        "interstellar" to "Interestelar",
        "the batman" to "Batman",
        "the dark knight" to "Batman: O Cavaleiro das Trevas",
        "the dark knight rises" to "Batman: O Cavaleiro das Trevas Ressurge",
        "batman begins" to "Batman: O Início",
        "the matrix" to "Matrix",
        "the godfather" to "O Poderoso Chefão",
        "the godfather part ii" to "O Poderoso Chefão: Parte II",
        "pulp fiction" to "Pulp Fiction",
        "fight club" to "Clube da Luta",
        "the shawshank redemption" to "Um Sonho de Liberdade",
        "the green mile" to "À Espera de um Milagre",
        "the silence of the lambs" to "O Silêncio dos Inocentes",
        "the sixth sense" to "O Sexto Sentido",
        "jurassic park" to "Jurassic Park",
        "jurassic world" to "Jurassic World",
        "star wars" to "Star Wars",
        "the lord of the rings" to "O Senhor dos Anéis",
        "the hobbit" to "O Hobbit",
        "harry potter" to "Harry Potter",
        "deadpool wolverine" to "Deadpool & Wolverine",
        "deadpool and wolverine" to "Deadpool & Wolverine",
        "gladiator" to "Gladiador",
        "gladiator ii" to "Gladiador II",
        "top gun maverick" to "Top Gun: Maverick",
        "mission impossible" to "Missão: Impossível",
        "fast furious" to "Velozes e Furiosos",
        "the super mario bros movie" to "Super Mario Bros. O Filme",
        "a minecraft movie" to "Minecraft: O Filme",
        "minecraft movie" to "Minecraft: O Filme",
        "sonic the hedgehog" to "Sonic: O Filme",
        "detective pikachu" to "Pokémon: Detetive Pikachu",
        "f1" to "F1: O Filme",
        "f1 the movie" to "F1: O Filme",
        "titanic" to "Titanic",
        "oppenheimer" to "Oppenheimer",
        "barbie" to "Barbie",
        "wicked" to "Wicked",
        "wonka" to "Wonka",
        "alien romulus" to "Alien: Romulus",
        "a quiet place" to "Um Lugar Silencioso",
        "a quiet place part ii" to "Um Lugar Silencioso: Parte II",
        "the conjuring" to "Invocação do Mal",
        "it" to "It: A Coisa",
        "it a coisa" to "It: A Coisa",
        "it welcome to derry" to "It: Bem-vindos a Derry",
        "it bem vindos a derry" to "It: Bem-vindos a Derry",
        "bem vindos a derry" to "It: Bem-vindos a Derry",
        "welcome to derry" to "It: Bem-vindos a Derry",
        "the lion king" to "O Rei Leão",
        "toy story" to "Toy Story",
        "toy story 2" to "Toy Story 2",
        "toy story 3" to "Toy Story 3",
        "toy story 4" to "Toy Story 4",
        "toy story 5" to "Toy Story 5",
        "finding nemo" to "Procurando Nemo",
        "finding dory" to "Procurando Dory",
        "inside out" to "Divertida Mente",
        "inside out 2" to "Divertida Mente 2",
        "frozen" to "Frozen: Uma Aventura Congelante",
        "frozen ii" to "Frozen 2",
        "moana" to "Moana: Um Mar de Aventuras",
        "moana 2" to "Moana 2",
        "encanto" to "Encanto",
        "coco" to "Viva: A Vida É uma Festa",
        "soul" to "Soul",
        "luca" to "Luca",
        "up" to "Up: Altas Aventuras",
        "cars" to "Carros",
        "cars 2" to "Carros 2",
        "cars 3" to "Carros 3",
        "shrek" to "Shrek",
        "shrek 2" to "Shrek 2",
        "shrek the third" to "Shrek Terceiro",
        "shrek forever after" to "Shrek Para Sempre",
        "shrek 5" to "Shrek 5",
        "madagascar" to "Madagascar",
        "kung fu panda" to "Kung Fu Panda",
        "how to train your dragon" to "Como Treinar o Seu Dragão",
        "ice age" to "A Era do Gelo",
        "despicable me" to "Meu Malvado Favorito",
        "minions" to "Minions",
        "monsters inc" to "Monstros S.A.",
        "the incredibles" to "Os Incríveis",
        "the incredibles 2" to "Os Incríveis 2",
        "wall e" to "WALL·E",
        "brave" to "Valente",
        "zootopia" to "Zootopia",
        "tangled" to "Enrolados",
        "the little mermaid" to "A Pequena Sereia",
        "beauty and the beast" to "A Bela e a Fera",
        "aladdin" to "Aladdin",
        "mulan" to "Mulan",
        "hercules" to "Hércules",
        "tarzan" to "Tarzan",
        "the jungle book" to "Mogli: O Menino Lobo",
        "big hero 6" to "Operação Big Hero",
        "wreck it ralph" to "Detona Ralph",
        "the nightmare before christmas" to "O Estranho Mundo de Jack",
        "corpse bride" to "A Noiva Cadáver",
        "the princess and the frog" to "A Princesa e o Sapo",
        "raya and the last dragon" to "Raya e o Último Dragão",
        "turning red" to "Red: Crescer É uma Fera",
        "the good dinosaur" to "O Bom Dinossauro",
        "onward" to "Dois Irmãos: Uma Jornada Fantástica",
        "elemental" to "Elemental",
        "wish" to "Wish: O Poder dos Desejos",
        "kpop demon hunters" to "Caçadoras de Demônios do K-Pop",
        "flow" to "Flow",
        "the wild robot" to "Robô Selvagem",
        "moana um mar de aventuras" to "Moana: Um Mar de Aventuras",
        "lilo stich" to "Lilo & Stitch",
        "lilo and stitch" to "Lilo & Stitch",
        "stitch" to "Lilo & Stitch",
        "thunderbolts" to "Thunderbolts*",
        "superman" to "Superman",
        "jurassic world rebirth" to "Jurassic World: Recomeço",
        "wicked for good" to "Wicked: Parte 2",
        "zootopia 2" to "Zootopia 2",
        "the last airbender" to "O Último Mestre do Ar",
        "percy jackson and the olympians" to "Percy Jackson e os Olimpianos",
        "the summer i turned pretty" to "O Verão que Mudou Minha Vida",
        "cobra kai" to "Cobra Kai",
        "the rookie" to "The Rookie",
        "young sheldon" to "Young Sheldon",
        "brooklyn nine nine" to "Brooklyn Nine-Nine",
        "modern family" to "Modern Family",
        "the vampire diaries" to "Diários de um Vampiro",
        "the originals" to "The Originals",
        "legacies" to "Legacies",
        "shadow and bone" to "Sombra e Ossos",
        "the queens gambit" to "O Gambito da Rainha",
        "money heist" to "La Casa de Papel",
        "la casa de papel" to "La Casa de Papel",
        "berlin" to "Berlim",
        "the night agent" to "O Agente Noturno",
        "the diplomat" to "A Diplomata",
        "reacher" to "Reacher",
        "the terminal list" to "A Lista Terminal",
        "jack ryan" to "Jack Ryan",
        "gen v" to "Gen V",
        "shogun" to "Shōgun",
        "the penguin" to "Pinguim",
        "agatha all along" to "Agatha Desde Sempre",
        "loki" to "Loki",
        "wanda vision" to "WandaVision",
        "wandavision" to "WandaVision",
        "the falcon and the winter soldier" to "O Falcão e o Soldado Invernal",
        "hawkeye" to "Gavião Arqueiro",
        "ms marvel" to "Ms. Marvel",
        "she hulk" to "She-Hulk: Defensora de Heróis",
        "she hulk defensora de herois" to "She-Hulk: Defensora de Heróis",
        "secret invasion" to "Invasão Secreta",
        "echo" to "Echo",
        "daredevil born again" to "Demolidor: Renascido",
        "peacemaker" to "Pacificador",
        "the last dance" to "The Last Dance",
        "formula 1 drive to survive" to "Fórmula 1: Dirigir para Viver",
        "drive to survive" to "Fórmula 1: Dirigir para Viver",
    )

    /** Títulos conhecidos por id do IMDb (evita misturar animação e live action com o mesmo nome em inglês). */
    private val BY_IMDB: Map<String, String> = mapOf(
        "tt0417299" to "Avatar: A Lenda de Aang",
        "tt9018736" to "Avatar: O Último Mestre do Ar",
        "tt0938283" to "O Último Mestre do Ar",
    )

    /** Nomes originais/alternativos usados para achar trailers dublados quando o título já está em pt-BR. */
    private val ENGLISH_ALIASES: Map<String, List<String>> = mapOf(
        "avatar a lenda de aang" to listOf("Avatar: The Last Airbender"),
        "avatar o ultimo mestre do ar" to listOf("Avatar: The Last Airbender"),
        "homem aranha um novo dia" to listOf("Spider-Man: Brand New Day"),
        "homem aranha sem volta para casa" to listOf("Spider-Man: No Way Home"),
        "homem aranha longe de casa" to listOf("Spider-Man: Far From Home"),
        "homem aranha de volta ao lar" to listOf("Spider-Man: Homecoming"),
        "homem aranha atraves do aranhaverso" to listOf("Spider-Man: Across the Spider-Verse"),
        "homem aranha no aranhaverso" to listOf("Spider-Man: Into the Spider-Verse"),
        "wandinha" to listOf("Wednesday"),
        "round 6" to listOf("Squid Game"),
        "duna" to listOf("Dune"),
        "duna parte 2" to listOf("Dune: Part Two"),
        "duna parte 3" to listOf("Dune: Part Three"),
        "vingadores era de ultron" to listOf("Avengers: Age of Ultron"),
        "vingadores doutor destino" to listOf("Avengers: Doomsday"),
        "doutor estranho" to listOf("Doctor Strange"),
        "doutor estranho no multiverso da loucura" to listOf("Doctor Strange in the Multiverse of Madness"),
        "capitao america o primeiro vingador" to listOf("Captain America: The First Avenger"),
        "capitao america o soldado invernal" to listOf("Captain America: The Winter Soldier"),
        "capitao america guerra civil" to listOf("Captain America: Civil War"),
        "homem de ferro" to listOf("Iron Man"),
        "homem de ferro 2" to listOf("Iron Man 2"),
        "homem de ferro 3" to listOf("Iron Man 3"),
        "thor ragnarok" to listOf("Thor: Ragnarok"),
        "thor amor e trovao" to listOf("Thor: Love and Thunder"),
        "pantera negra" to listOf("Black Panther"),
        "pantera negra wakanda para sempre" to listOf("Black Panther: Wakanda Forever"),
        "guardioes da galaxia" to listOf("Guardians of the Galaxy"),
        "venom tempo de carnificina" to listOf("Venom: Let There Be Carnage"),
        "homem formiga" to listOf("Ant-Man"),
        "homem formiga e a vespa" to listOf("Ant-Man and the Wasp"),
        "homem formiga e a vespa quantumania" to listOf("Ant-Man and the Wasp: Quantumania"),
        "capita marvel" to listOf("Captain Marvel"),
        "as marvels" to listOf("The Marvels"),
        "eternos" to listOf("Eternals"),
        "shang chi e a lenda dos dez aneis" to listOf("Shang-Chi and the Legend of the Ten Rings"),
        "vingadores ultimato" to listOf("Avengers: Endgame"),
        "vingadores guerra infinita" to listOf("Avengers: Infinity War"),
        "capitao america admirável mundo novo" to listOf("Captain America: Brave New World"),
        "capitao america admirivel mundo novo" to listOf("Captain America: Brave New World"),
        "quarteto fantastico primeiros passos" to listOf("The Fantastic Four: First Steps"),
        "divertida mente" to listOf("Inside Out"),
        "divertida mente 2" to listOf("Inside Out 2"),
        "a origem" to listOf("Inception"),
        "clube da luta" to listOf("Fight Club"),
        "a espera de um milagre" to listOf("The Green Mile"),
        "o poderoso chefao" to listOf("The Godfather"),
        "um sonho de liberdade" to listOf("The Shawshank Redemption"),
        "o senhor dos aneis" to listOf("The Lord of the Rings"),
        "o cavaleiro das trevas" to listOf("The Dark Knight"),
        "batman o cavaleiro das trevas" to listOf("The Dark Knight"),
        "batman o cavaleiro das trevas ressurge" to listOf("The Dark Knight Rises"),
        "batman o inicio" to listOf("Batman Begins"),
        "a era do gelo" to listOf("Ice Age"),
        "meu malvado favorito" to listOf("Despicable Me"),
        "como treinar o seu dragao" to listOf("How to Train Your Dragon"),
        "procurando nemo" to listOf("Finding Nemo"),
        "procurando dory" to listOf("Finding Dory"),
        "viva a vida e uma festa" to listOf("Coco"),
        "a casa do dragao" to listOf("House of the Dragon"),
        "cavaleiro da lua" to listOf("Moon Knight"),
        "o ultimo reino" to listOf("The Last Kingdom"),
        "o mandaloriano" to listOf("The Mandalorian"),
        "a roda do tempo" to listOf("The Wheel of Time"),
        "o problema dos 3 corpos" to listOf("3 Body Problem"),
        "a queda da casa usher" to listOf("The Fall of the House of Usher"),
        "residencia oficial" to listOf("The Residence"),
        "o agente noturno" to listOf("The Night Agent"),
        "a diplomata" to listOf("The Diplomat"),
        "o gambito da rainha" to listOf("The Queen's Gambit"),
        "diarios de um vampiro" to listOf("The Vampire Diaries"),
        "sombra e ossos" to listOf("Shadow and Bone"),
        "a lista terminal" to listOf("The Terminal List"),
        "o urso" to listOf("The Bear"),
        "pinguim" to listOf("The Penguin"),
        "agatha desde sempre" to listOf("Agatha All Along"),
        "o falcao e o soldado invernal" to listOf("The Falcon and the Winter Soldier"),
        "gaviao arqueiro" to listOf("Hawkeye"),
        "demolidor renascido" to listOf("Daredevil: Born Again"),
        "invasao secreta" to listOf("Secret Invasion"),
        "formula 1 dirigir para viver" to listOf("Formula 1: Drive to Survive"),
    )

    private fun norm(s: String): String = SearchRank.norm(s)

    /**
     * Nomes alternativos/originais (inglês) -> nome canônico em pt-BR. Usado ao
     * localizar títulos: add-ons em inglês e em português passam a cair no mesmo
     * nome e são reconhecidos como a mesma obra na busca e nas fileiras.
     */
    private val ALIAS_PT: Map<String, String> = run {
        val out = HashMap<String, String>()
        // O próprio nome em pt-BR já é canônico (valor curado).
        for ((_, pt) in CURATED) out.putIfAbsent(norm(pt), pt)
        for ((ptKey, list) in ENGLISH_ALIASES) {
            val nk = norm(ptKey)
            val pt = CURATED[ptKey] ?: CURATED.values.firstOrNull { norm(it) == nk } ?: ptKey
            for (en in list) out.putIfAbsent(norm(en), pt)
        }
        out
    }

    /**
     * Índice reverso para a busca de trailers: para cada nome normalizado,
     * os nomes originais/alternativos em inglês que apontam para ele, na mesma
     * ordem em que apareciam em CURATED. Antes cada chamada varria a tabela
     * inteira e normalizava todos os valores (isto travava a tela inicial).
     */
    private val ENGLISH_ALIASES_NORM: Map<String, List<String>> = run {
        val out = HashMap<String, MutableList<String>>()
        for ((k, list) in ENGLISH_ALIASES) {
            val nk = norm(k)
            val dst = out.getOrPut(nk) { ArrayList() }
            dst.addAll(list)
        }
        out
    }

    private val REVERSE_TITLE_NAMES: Map<String, List<String>> = run {
        val entries = CURATED.map { Triple(it.key, it.value, norm(it.value)) }
        val byNorm = HashMap<String, MutableList<String>>()
        for ((en, _, np) in entries) byNorm.getOrPut(np) { ArrayList() }.add(en)
        val out = HashMap<String, List<String>>()
        // Para uma chave curada, a regra antiga incluía também os nomes cujo
        // valor em pt-BR era exatamente o título curado daquela chave.
        for ((k, curated) in CURATED) {
            val list = ArrayList<String>()
            for ((en, pt, np) in entries) {
                if (pt == curated || np == k) list.add(en)
            }
            out[k] = list
        }
        for ((k, list) in byNorm) if (k !in out) out[k] = list
        out
    }

    /** Nome em pt-BR quando conhecido (ou o próprio texto, se não houver versão consagrada). */
    fun curatedTitle(text: String?): String? {
        if (text == null) return null
        val k = norm(text)
        return if (k.isEmpty()) null else CURATED[k]
    }

    /** Nome do título + variações em pt-BR/inglês para busca de trailers. */
    fun titleSearchNames(name: String): List<String> {
        val clean = name.trim()
        if (clean.isEmpty()) return emptyList()
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        fun add(value: String) {
            val v = value.trim()
            if (v.isEmpty()) return
            val n = norm(v)
            if (n.isEmpty() || !seen.add(n)) return
            out.add(v)
        }
        val k = norm(clean)
        add(clean)
        val curated = CURATED[k]
        if (curated != null) add(curated)
        ENGLISH_ALIASES_NORM[k]?.forEach { add(it) }
        REVERSE_TITLE_NAMES[k]?.forEach { add(it) }
        return out.take(5)
    }

    /** Nome do título em pt-BR; distingue os dois Avatar pelo id do IMDb, ano e gêneros. */
    fun localizeName(
        name: String,
        id: String? = null,
        releaseInfo: String? = null,
        genres: List<String> = emptyList(),
    ): String {
        val clean = name.trim()
        if (clean.isEmpty()) return clean
        val rawId = id?.trim()?.lowercase().orEmpty()
        val imdb = Artwork.imdbId(id)?.lowercase()
        if (imdb != null) BY_IMDB[imdb]?.let { return it }
        if (rawId.startsWith("tt") && ':' in rawId) {
            BY_IMDB[rawId.substringBefore(':')]?.let { return it }
        }
        val k = norm(clean)
        if (k == "avatar the last airbender") {
            val year = releaseInfo?.trim()?.take(4)?.toIntOrNull()
            val animation = genres.any {
                val g = norm(it)
                g == "animation" || g == "animacao" || g == "anime" || g == "infantil"
            }
            if (animation || (year != null && year <= 2014)) return "Avatar: A Lenda de Aang"
            if (year != null && year >= 2020) return "Avatar: O Último Mestre do Ar"
            return "Avatar: A Lenda de Aang"
        }
        return CURATED[k] ?: ALIAS_PT[k] ?: clean
    }

    /** Cópia do título com o nome já em pt-BR (catálogos, busca, detalhes e cache). */
    fun localizeMeta(m: Meta): Meta {
        val localized = localizeName(m.name, m.id, m.releaseInfo, m.genres)
        return if (localized == m.name) m else m.copy(name = localized)
    }
}
