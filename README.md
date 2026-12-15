# Netcine

Aplicativo de streaming para Android que reúne catálogos de filmes e séries fornecidos por add-ons no protocolo do Stremio, com player próprio, downloads e perfis.

O Netcine é um **cliente**: não hospeda, distribui nem armazena conteúdo. Ele apenas lê os catálogos e links dos add-ons que o usuário instala e reproduz o que esses add-ons entregam.

---

## Índice

- [Download](#download)
- [Como instalar](#como-instalar)
- [Funcionalidades](#funcionalidades)
- [Add-ons incluídos](#add-ons-incluídos)
- [Compatibilidade](#compatibilidade)
- [Como compilar](#como-compilar)
- [Estrutura do repositório](#estrutura-do-repositório)
- [Privacidade](#privacidade)
- [Autor](#autor)
- [Aviso legal](#aviso-legal)

---

## Download

Todos os arquivos ficam na página de [**Releases**](../../releases/latest):

| Arquivo | Descrição |
| --- | --- |
| `Netcine-<versão>.apk` | Aplicativo pronto para instalar |
| `lumen-<versão>.zip` | Código-fonte completo em ZIP |
| `lumen-<versão>.tar.gz` | Código-fonte completo em TAR.GZ |

A versão mais recente é a **0.7.4**.

## Como instalar

1. Baixe o `Netcine-<versão>.apk` pelo celular.
2. Abra o arquivo e permita a instalação de fontes desconhecidas para o navegador ou gerenciador de arquivos.
3. Se já houver uma versão instalada com outra assinatura, desinstale-a antes.

O aplicativo funciona sem conta e sem cadastro.

---

## Funcionalidades

### Início
Destaque principal, filtros de **Séries**, **Filmes** e **Minha lista**, linha de **Continuar assistindo**, recomendações e catálogos dos add-ons instalados.

### Clipes
Feed vertical com os destaques do catálogo. O trailer de cada título toca automaticamente, sem som, com opção de ativar o áudio, abrir no YouTube e tentar novamente caso o vídeo não carregue.

### Busca
Pesquisa em todos os add-ons instalados ao mesmo tempo, com resultados em lista.

### Detalhes
Capa, sinopse (com tradução automática para português), elenco, direção, classificação, temporadas, episódios, trailer e títulos parecidos.

### Player
- Reprodução de **HLS**, **MP4**, **MKV** e **WebM**.
- Escolha de fonte, faixas de áudio e legendas.
- Retomada automática de onde parou.
- Troca automática de fonte quando uma falha.
- Identificação como navegador para servidores que bloqueiam players desconhecidos.

### Downloads
Baixe títulos para assistir sem internet e acompanhe o progresso na página **Downloads**.

### Perfis
Até **5 perfis por aparelho**, cada um com lista, histórico, avaliações e preferências próprias.

### Minha Netcine
Downloads, Continuar assistindo, curtidos, Minha lista, trailers assistidos, assistidos recentemente, bastidores e atalhos de configuração.

### Add-ons
- Instalação por link.
- Importação do arquivo JSON do add-on.
- Importação de backup de add-ons do Stremio.
- Links `stremio://` abrem direto no aplicativo.

---

## Add-ons incluídos

| Add-on | Função |
| --- | --- |
| FenixFlix, King Cine, BXStreams | Links diretos de vídeo (MP4 e HLS) |
| Cinemeta, TMDB, Trakt Tv, Streaming Catalogs, AIOMetadata | Catálogos, capas e metadados |
| OpenSubtitles | Legendas |
| Torrentio, Comet, MediaFusion, Brazuca Torrents | Fontes de torrent |

Os add-ons de torrent exigem um serviço de debrid configurado para reproduzir. Sem debrid, eles aparecem como fonte, mas não tocam no player.

---

## Compatibilidade

- Android **8.0** ou superior (minSdk 26).
- Arquiteturas **arm64-v8a** e **armeabi-v7a**.
- Interface em português.

---

## Como compilar

O projeto compila no GitHub Actions, sem necessidade de ambiente local.

1. Envie o `lumen.zip` para a raiz do repositório, no branch `main`.
2. O workflow `.github/workflows/build.yml` é disparado automaticamente.
3. Três planos compilam em paralelo:
   - **Plano A** — ferramentas novas, com Haze;
   - **Plano B** — sem Haze;
   - **Plano C** — ferramentas antigas e conservadoras.
4. Baixe o APK do primeiro plano que concluir com sucesso, em **Actions → execução → Artifacts**.

Também é possível executar manualmente em **Actions → Build APK → Run workflow**.

O núcleo em Rust é compilado em um job separado. Se ele falhar, o aplicativo usa a implementação equivalente em Kotlin.

### Requisitos do build

- JDK 17
- Gradle 9.6.0 (plano A/B) ou 8.10.2 (plano C)
- Android SDK 36
- Android NDK (para o núcleo Rust)

---

## Estrutura do repositório

```
.
├── .github/workflows/build.yml   # build do APK no GitHub Actions
├── lumen.zip                     # código-fonte usado no build
└── README.md
```

Conteúdo do `lumen.zip`:

```
lumen/
├── app/            # aplicativo Android (Kotlin + Jetpack Compose)
├── core/           # núcleo em Rust (ranking de fontes)
├── fallback/old/   # configuração de build alternativa
├── scripts/        # ajustes dos planos B e C
└── .github/        # workflow que acompanha o código
```

---

## Privacidade

- Sem conta, cadastro ou servidor próprio.
- Perfis, listas, histórico e downloads ficam apenas no aparelho.
- Nenhum dado é enviado ao autor do aplicativo.
- As requisições vão somente para os add-ons instalados pelo usuário.

---

## Autor

Desenvolvido por **[@camaraopitu7](https://github.com/camaraopitu7)**.

Para relatar problemas ou sugerir melhorias, abra uma [issue](../../issues).

---

## Aviso legal

O Netcine é um cliente que lê catálogos e links fornecidos por add-ons de terceiros. O autor não hospeda, distribui nem armazena conteúdo protegido por direitos autorais. O uso dos add-ons e do conteúdo acessado é de responsabilidade do usuário.
