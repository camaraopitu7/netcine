# Netcine

Aplicativo de streaming para Android, feito para organizar e assistir filmes e séries a partir de add-ons no protocolo do Stremio. A interface segue o estilo dos grandes serviços de streaming: tela inicial com destaques, clipes com trailers, busca, detalhes, player próprio, downloads e perfis.

> O Netcine **não hospeda nenhum filme ou série**. Ele só conversa com add-ons públicos escolhidos por você e com o acervo aberto do Internet Archive.

---

## Download

O APK e o código-fonte ficam na página de **Releases** deste repositório:

- `Netcine-<versão>.apk` — aplicativo pronto para instalar
- `netcine-<versão>-source.zip` — código-fonte completo
- `netcine-<versão>-source.tar.gz` — o mesmo código em tar.gz

Para instalar: baixe o APK no celular e abra. Se o Android avisar sobre "instalar de fontes desconhecidas", permita para o navegador ou gerenciador de arquivos. Se já existir uma versão com assinatura diferente, desinstale a anterior antes.

---

## Funcionalidades

- **Tela inicial** com destaque, filtros de Séries/Filmes/Minha lista, Continuar assistindo, recomendações e catálogos dos add-ons.
- **Clipes**: feed vertical com trailer automático (sem som) dos destaques, atalho para o YouTube e botão de tentar de novo.
- **Busca** em todos os add-ons instalados.
- **Detalhes** com capa, sinopse traduzida, elenco, temporadas, episódios, trailer e títulos parecidos.
- **Player** próprio com HLS, MP4, MKV e WebM; escolha de fonte, faixas de áudio e legendas.
- **Downloads** para assistir sem internet.
- **Perfis**: até 5 por aparelho, cada um com lista, histórico, avaliações e preferências próprias.
- **Minha Netcine**: Downloads, Continuar assistindo, curtidos, Minha lista, trailers assistidos, recentes e bastidores.
- **Add-ons**: instalação por link, importação de arquivo do add-on ou backup do Stremio, e links `stremio://` abrem direto no app.
- **Tradução automática** das sinopses para português.

---

## Add-ons que já vêm instalados

| Add-on | Para que serve |
| --- | --- |
| FenixFlix, King Cine, BXStreams | Links diretos de vídeo (MP4 e HLS) |
| Cinemeta, TMDB, Trakt Tv, Streaming Catalogs, AIOMetadata | Catálogos, capas e metadados |
| OpenSubtitles | Legendas |
| Torrentio, Comet, MediaFusion, Brazuca Torrents | Fontes de torrent (precisam de debrid para tocar) |

Os add-ons de torrent ficam instalados, mas sozinhos não tocam no player: é preciso configurar um serviço de debrid.

---

## Como compilar

O build roda no GitHub Actions, sem precisar de computador:

1. Envie o `lumen.zip` para a raiz do repositório (branch `main`).
2. O workflow `.github/workflows/build.yml` dispara sozinho.
3. Três planos compilam em paralelo e geram os artefatos:
   - `lumen-plano-a`: ferramentas novas, com Haze;
   - `lumen-plano-b`: sem Haze;
   - `lumen-plano-c`: ferramentas antigas e conservadoras.
4. Baixe o APK do primeiro plano que ficar verde.

Também é possível rodar manualmente em **Actions → Build APK → Run workflow**.

### Estrutura

```
.
├── .github/workflows/build.yml   # build do APK no GitHub Actions
├── lumen.zip                     # código-fonte usado no build
└── README.md
```

Dentro do `lumen.zip`:

```
lumen/
├── app/            # aplicativo Android (Kotlin + Jetpack Compose)
├── core/           # núcleo em Rust (ranking de fontes)
├── fallback/old/   # configuração de build alternativa
└── .github/        # workflow que acompanha o código
```

---

## Privacidade

- O app não tem conta, cadastro nem servidor próprio.
- Perfis, listas, histórico e downloads ficam no aparelho.
- Nenhum dado é enviado para o autor do app.
- As requisições vão apenas para os add-ons que você instalar.

---

## Autor

Desenvolvido por **[@camaraopitu7](https://github.com/camaraopitu7)**.

Sugestões, bugs e melhorias: abra uma **issue** neste repositório.

---

## Aviso legal

O Netcine é um cliente que lê catálogos e links fornecidos por add-ons de terceiros. O autor não hospeda, distribui nem armazena conteúdo protegido. A responsabilidade pelo uso dos add-ons e do conteúdo acessado é de quem usa o aplicativo.
