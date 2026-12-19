import { norm } from './util'

/**
 * Títulos em pt-BR usados no Brasil. A tradução automática serve de reserva,
 * mas nomes de franquias e títulos consagrados são corrigidos aqui para não
 * virarem traduções literais erradas (ex.: "The Last of Us" ou "Wandinha").
 * Chaves já normalizadas com `norm` (minúsculas, sem acento, sem pontuação).
 */
const CURATED: Record<string, string> = {
  // Animação e franquias
  'avatar the last airbender': 'Avatar: A Lenda de Aang',
  'avatar a lenda de aang': 'Avatar: A Lenda de Aang',
  'avatar o ultimo mestre do ar': 'Avatar: O Último Mestre do Ar',
  'the legend of korra': 'A Lenda de Korra',
  'avatar the way of water': 'Avatar: O Caminho da Água',
  'avatar fire and ash': 'Avatar: Fogo e Cinzas',
  'avatar fogo e cinzas': 'Avatar: Fogo e Cinzas',
  'spider man brand new day': 'Homem-Aranha: Um Novo Dia',
  'spider man no way home': 'Homem-Aranha: Sem Volta para Casa',
  'spider man homecoming': 'Homem-Aranha: De Volta ao Lar',
  'spider man far from home': 'Homem-Aranha: Longe de Casa',
  'spider man across the spider verse': 'Homem-Aranha: Através do Aranhaverso',
  'spider man into the spider verse': 'Homem-Aranha: No Aranhaverso',
  'the amazing spider man': 'O Espetacular Homem-Aranha',
  'the amazing spider man 2': 'O Espetacular Homem-Aranha 2',
  'avengers doomsday': 'Vingadores: Doutor Destino',
  'avengers secret wars': 'Vingadores: Guerras Secretas',
  'avengers endgame': 'Vingadores: Ultimato',
  'avengers infinity war': 'Vingadores: Guerra Infinita',
  'the avengers': 'Os Vingadores',
  'captain america brave new world': 'Capitão América: Admirável Mundo Novo',
  'fantastic four first steps': 'Quarteto Fantástico: Primeiros Passos',
  'the fantastic four first steps': 'Quarteto Fantástico: Primeiros Passos',
  'wednesday': 'Wandinha',
  'squid game': 'Round 6',
  'the last of us': 'The Last of Us',
  'the boys': 'The Boys',
  'one piece': 'One Piece',
  'arcane': 'Arcane',
  'stranger things': 'Stranger Things',
  'the witcher': 'The Witcher',
  'game of thrones': 'Game of Thrones',
  'house of the dragon': 'A Casa do Dragão',
  'breaking bad': 'Breaking Bad',
  'better call saul': 'Better Call Saul',
  'friends': 'Friends',
  'the office': 'The Office',
  'lost': 'Lost',
  'dark': 'Dark',
  'elite': 'Elite',
  'narcos': 'Narcos',
  'peaky blinders': 'Peaky Blinders',
  'the crown': 'The Crown',
  'the walking dead': 'The Walking Dead',
  'the umbrella academy': 'The Umbrella Academy',
  'the sandman': 'Sandman',
  'the last kingdom': 'O Último Reino',
  'the mandalorian': 'O Mandaloriano',
  'moon knight': 'Cavaleiro da Lua',
  'the bear': 'O Urso',
  'severance': 'Ruptura',
  'succession': 'Succession',
  'euphoria': 'Euphoria',
  'ted lasso': 'Ted Lasso',
  'the white lotus': 'The White Lotus',
  'house of cards': 'House of Cards',
  'black mirror': 'Black Mirror',
  'the flash': 'The Flash',
  'grey s anatomy': 'Grey\'s Anatomy',
  'prison break': 'Prison Break',
  'how i met your mother': 'How I Met Your Mother',
  'the big bang theory': 'The Big Bang Theory',
  'rick and morty': 'Rick and Morty',
  'south park': 'South Park',
  'the simpsons': 'Os Simpsons',
  'family guy': 'Uma Família da Pesada',
  'attack on titan': 'Attack on Titan',
  'demon slayer': 'Demon Slayer',
  'jujutsu kaisen': 'Jujutsu Kaisen',
  'my hero academia': 'My Hero Academia',
  'hunter x hunter': 'Hunter x Hunter',
  'dragon ball': 'Dragon Ball',
  'dragon ball z': 'Dragon Ball Z',
  'dragon ball super': 'Dragon Ball Super',
  'solo leveling': 'Solo Leveling',
  'naruto': 'Naruto',
  'bleach': 'Bleach',
  'pokemon': 'Pokémon',
  'invincible': 'Invencível',

  // Filmes
  'dune': 'Duna',
  'dune part two': 'Duna: Parte 2',
  'dune part three': 'Duna: Parte 3',
  'inception': 'A Origem',
  'interstellar': 'Interestelar',
  'the batman': 'Batman',
  'the dark knight': 'Batman: O Cavaleiro das Trevas',
  'the dark knight rises': 'Batman: O Cavaleiro das Trevas Ressurge',
  'batman begins': 'Batman: O Início',
  'the matrix': 'Matrix',
  'the godfather': 'O Poderoso Chefão',
  'the godfather part ii': 'O Poderoso Chefão: Parte II',
  'pulp fiction': 'Pulp Fiction',
  'fight club': 'Clube da Luta',
  'the shawshank redemption': 'Um Sonho de Liberdade',
  'the green mile': 'À Espera de um Milagre',
  'the silence of the lambs': 'O Silêncio dos Inocentes',
  'the sixth sense': 'O Sexto Sentido',
  'jurassic park': 'Jurassic Park',
  'jurassic world': 'Jurassic World',
  'star wars': 'Star Wars',
  'the lord of the rings': 'O Senhor dos Anéis',
  'the hobbit': 'O Hobbit',
  'harry potter': 'Harry Potter',
  'deadpool wolverine': 'Deadpool & Wolverine',
  'deadpool and wolverine': 'Deadpool & Wolverine',
  'gladiator': 'Gladiador',
  'gladiator ii': 'Gladiador II',
  'top gun maverick': 'Top Gun: Maverick',
  'mission impossible': 'Missão: Impossível',
  'fast furious': 'Velozes e Furiosos',
  'the super mario bros movie': 'Super Mario Bros. O Filme',
  'a minecraft movie': 'Minecraft: O Filme',
  'minecraft movie': 'Minecraft: O Filme',
  'sonic the hedgehog': 'Sonic: O Filme',
  'detective pikachu': 'Pokémon: Detetive Pikachu',
  'f1': 'F1: O Filme',
  'f1 the movie': 'F1: O Filme',
  'titanic': 'Titanic',
  'oppenheimer': 'Oppenheimer',
  'barbie': 'Barbie',
  'wicked': 'Wicked',
  'wonka': 'Wonka',
  'alien romulus': 'Alien: Romulus',
  'a quiet place': 'Um Lugar Silencioso',
  'a quiet place part ii': 'Um Lugar Silencioso: Parte II',
  'the conjuring': 'Invocação do Mal',
  'it': 'It: A Coisa',
  'the lion king': 'O Rei Leão',
  'toy story': 'Toy Story',
  'toy story 2': 'Toy Story 2',
  'toy story 3': 'Toy Story 3',
  'toy story 4': 'Toy Story 4',
  'toy story 5': 'Toy Story 5',
  'finding nemo': 'Procurando Nemo',
  'finding dory': 'Procurando Dory',
  'inside out': 'Divertida Mente',
  'inside out 2': 'Divertida Mente 2',
  'frozen': 'Frozen: Uma Aventura Congelante',
  'frozen ii': 'Frozen 2',
  'moana': 'Moana',
  'moana 2': 'Moana 2',
  'encanto': 'Encanto',
  'coco': 'Viva: A Vida É uma Festa',
  'soul': 'Soul',
  'luca': 'Luca',
  'up': 'Up: Altas Aventuras',
  'cars': 'Carros',
  'cars 2': 'Carros 2',
  'cars 3': 'Carros 3',
  'shrek': 'Shrek',
  'shrek 2': 'Shrek 2',
  'shrek the third': 'Shrek Terceiro',
  'shrek forever after': 'Shrek Para Sempre',
  'shrek 5': 'Shrek 5',
  'madagascar': 'Madagascar',
  'kung fu panda': 'Kung Fu Panda',
  'how to train your dragon': 'Como Treinar o Seu Dragão',
  'ice age': 'A Era do Gelo',
  'despicable me': 'Meu Malvado Favorito',
  'minions': 'Minions',
  'monsters inc': 'Monstros S.A.',
  'the incredibles': 'Os Incríveis',
  'the incredibles 2': 'Os Incríveis 2',
  'wall e': 'WALL·E',
  'brave': 'Valente',
  'zootopia': 'Zootopia',
  'tangled': 'Enrolados',
  'the little mermaid': 'A Pequena Sereia',
  'beauty and the beast': 'A Bela e a Fera',
  'aladdin': 'Aladdin',
  'mulan': 'Mulan',
  'hercules': 'Hércules',
  'tarzan': 'Tarzan',
  'the jungle book': 'Mogli: O Menino Lobo',
  'big hero 6': 'Operação Big Hero',
  'wreck it ralph': 'Detona Ralph',
  'the nightmare before christmas': 'O Estranho Mundo de Jack',
  'corpse bride': 'A Noiva Cadáver',
  'the princess and the frog': 'A Princesa e o Sapo',
  'raya and the last dragon': 'Raya e o Último Dragão',
  'turning red': 'Red: Crescer É uma Fera',
  'the good dinosaur': 'O Bom Dinossauro',
  'onward': 'Dois Irmãos: Uma Jornada Fantástica',
  'elemental': 'Elemental',
  'wish': 'Wish: O Poder dos Desejos',
  'kpop demon hunters': 'Caçadoras de Demônios do K-Pop',
  'flow': 'Flow',
  'the wild robot': 'Robô Selvagem',
  'moana um mar de aventuras': 'Moana: Um Mar de Aventuras',
  'lilo stich': 'Lilo & Stitch',
  'lilo and stitch': 'Lilo & Stitch',
  'thunderbolts': 'Thunderbolts*',
  'superman': 'Superman',
  'jurassic world rebirth': 'Jurassic World: Recomeço',
  'wicked for good': 'Wicked: Parte 2',
  'zootopia 2': 'Zootopia 2',
  'the last airbender': 'O Último Mestre do Ar',
  'percy jackson and the olympians': 'Percy Jackson e os Olimpianos',
  'the summer i turned pretty': 'O Verão que Mudou Minha Vida',
  'cobra kai': 'Cobra Kai',
  'the rookie': 'The Rookie',
  'young sheldon': 'Young Sheldon',
  'brooklyn nine nine': 'Brooklyn Nine-Nine',
  'modern family': 'Modern Family',
  'the vampire diaries': 'Diários de um Vampiro',
  'the originals': 'The Originals',
  'legacies': 'Legacies',
  'shadow and bone': 'Sombra e Ossos',
  'the queens gambit': "O Gambito da Rainha",
  'money heist': 'La Casa de Papel',
  'la casa de papel': 'La Casa de Papel',
  'berlin': 'Berlim',
  'the night agent': 'O Agente Noturno',
  'the diplomat': 'A Diplomata',
  'reacher': 'Reacher',
  'the terminal list': 'A Lista Terminal',
  'jack ryan': 'Jack Ryan',
  'gen v': 'Gen V',
  'shogun': 'Shōgun',
  'the penguin': 'Pinguim',
  'agatha all along': 'Agatha Desde Sempre',
  'loki': 'Loki',
  'wanda vision': 'WandaVision',
  'wandavision': 'WandaVision',
  'the falcon and the winter soldier': 'O Falcão e o Soldado Invernal',
  'hawkeye': 'Gavião Arqueiro',
  'ms marvel': 'Ms. Marvel',
  'she hulk': 'Ela-Depois-Depois',
  'secret invasion': 'Invasão Secreta',
  'echo': 'Echo',
  'daredevil born again': 'Demolidor: Renascido',
  'peacemaker': 'Pacificador',
  'the last dance': 'The Last Dance',
  'formula 1 drive to survive': 'Fórmula 1: Dirigir para Viver',
  'drive to survive': 'Fórmula 1: Dirigir para Viver',
}

/** Títulos conhecidos por id do IMDb (evita misturar animação e live action com o mesmo nome em inglês). */
const BY_IMDB: Record<string, string> = {
  tt0417299: 'Avatar: A Lenda de Aang',
  tt9018736: 'Avatar: O Último Mestre do Ar',
  tt0938283: 'O Último Mestre do Ar',
}

/** Nomes originais/alternativos usados para achar trailers dublados quando o título já está em pt-BR. */
const ENGLISH_ALIASES: Record<string, string[]> = {
  'avatar a lenda de aang': ['Avatar: The Last Airbender'],
  'avatar o ultimo mestre do ar': ['Avatar: The Last Airbender'],
  'homem aranha um novo dia': ['Spider-Man: Brand New Day'],
  'homem aranha sem volta para casa': ['Spider-Man: No Way Home'],
  'homem aranha longe de casa': ['Spider-Man: Far From Home'],
  'homem aranha de volta ao lar': ['Spider-Man: Homecoming'],
  'homem aranha atraves do aranhaverso': ['Spider-Man: Across the Spider-Verse'],
  'homem aranha no aranhaverso': ['Spider-Man: Into the Spider-Verse'],
  'wandinha': ['Wednesday'],
  'round 6': ['Squid Game'],
  'duna': ['Dune'],
  'duna parte 2': ['Dune: Part Two'],
  'duna parte 3': ['Dune: Part Three'],
  'vingadores doutor destino': ['Avengers: Doomsday'],
  'vingadores ultimato': ['Avengers: Endgame'],
  'vingadores guerra infinita': ['Avengers: Infinity War'],
  'capitao america admirável mundo novo': ['Captain America: Brave New World'],
  'capitao america admirivel mundo novo': ['Captain America: Brave New World'],
  'quarteto fantastico primeiros passos': ['The Fantastic Four: First Steps'],
  'divertida mente': ['Inside Out'],
  'divertida mente 2': ['Inside Out 2'],
  'a origem': ['Inception'],
  'clube da luta': ['Fight Club'],
  'a espera de um milagre': ['The Green Mile'],
  'o poderoso chefao': ['The Godfather'],
  'um sonho de liberdade': ['The Shawshank Redemption'],
  'o senhor dos aneis': ['The Lord of the Rings'],
  'o cavaleiro das trevas': ['The Dark Knight'],
  'batman o cavaleiro das trevas': ['The Dark Knight'],
  'batman o cavaleiro das trevas ressurge': ['The Dark Knight Rises'],
  'batman o inicio': ['Batman Begins'],
  'a era do gelo': ['Ice Age'],
  'meu malvado favorito': ['Despicable Me'],
  'como treinar o seu dragao': ['How to Train Your Dragon'],
  'procurando nemo': ['Finding Nemo'],
  'procurando dory': ['Finding Dory'],
  'viva a vida e uma festa': ['Coco'],
  'a casa do dragao': ['House of the Dragon'],
  'cavaleiro da lua': ['Moon Knight'],
  'o ultimo reino': ['The Last Kingdom'],
  'o mandaloriano': ['The Mandalorian'],
  'a roda do tempo': ['The Wheel of Time'],
  'o problema dos 3 corpos': ['3 Body Problem'],
  'a queda da casa usher': ['The Fall of the House of Usher'],
  'residencia oficial': ['The Residence'],
  'o agente noturno': ['The Night Agent'],
  'a diplomata': ['The Diplomat'],
  'o gambito da rainha': ['The Queen\'s Gambit'],
  'diarios de um vampiro': ['The Vampire Diaries'],
  'sombra e ossos': ['Shadow and Bone'],
  'a lista terminal': ['The Terminal List'],
  'o urso': ['The Bear'],
  'pinguim': ['The Penguin'],
  'agatha desde sempre': ['Agatha All Along'],
  'o falcao e o soldado invernal': ['The Falcon and the Winter Soldier'],
  'gaviao arqueiro': ['Hawkeye'],
  'demolidor renascido': ['Daredevil: Born Again'],
  'invasao secreta': ['Secret Invasion'],
  'formula 1 dirigir para viver': ['Formula 1: Drive to Survive'],
}

export function titleSearchNames(name: string): string[] {
  const clean = name.trim()
  if (!clean) return []
  const seen = new Set<string>()
  const out: string[] = []
  const add = (value: string) => {
    const v = value.trim()
    if (!v) return
    const n = norm(v)
    if (!n || seen.has(n)) return
    seen.add(n)
    out.push(v)
  }
  const k = norm(clean)
  add(clean)
  const curated = CURATED[k]
  if (curated) add(curated)
  for (const alias of ENGLISH_ALIASES[k] ?? []) add(alias)
  for (const [en, pt] of Object.entries(CURATED)) {
    if (pt === curated || norm(pt) === k) add(en.replace(/\s+/g, ' '))
  }
  return out.slice(0, 5)
}

export function curatedTitle(text: string): string | null {
  const k = norm(text)
  return k ? (CURATED[k] ?? null) : null
}

export interface NameContext {
  id?: string
  releaseInfo?: string | null
  genres?: string[]
}

/** Nome do título em pt-BR quando conhecido; mantém o original em obras sem versão consagrada. */
export function localizeMetaName(name: string, ctx?: NameContext): string {
  const clean = name.trim()
  if (!clean) return clean
  const id = (ctx?.id ?? '').trim().toLowerCase()
  for (const [imdb, title] of Object.entries(BY_IMDB)) {
    if (id === imdb || id.startsWith(`${imdb}:`)) return title
  }
  const k = norm(clean)
  // Ambos os Avatar têm o mesmo nome em inglês ("Avatar: The Last Airbender").
  // O ano e os gêneros separam a animação (2005) do live action (2024).
  if (k === 'avatar the last airbender') {
    const year = parseInt((ctx?.releaseInfo ?? '').slice(0, 4), 10)
    const genes = (ctx?.genres ?? []).map(norm)
    const animation = genes.some((g) => g === 'animation' || g === 'animacao' || g === 'anime' || g === 'infantil')
    if (animation || (Number.isFinite(year) && year <= 2014)) return 'Avatar: A Lenda de Aang'
    if (Number.isFinite(year) && year >= 2020) return 'Avatar: O Último Mestre do Ar'
    return 'Avatar: A Lenda de Aang'
  }
  const hit = CURATED[k]
  if (hit) return hit
  return clean
}
