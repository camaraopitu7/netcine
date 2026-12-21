# Netcine

**Seus filmes e séries, organizados e prontos para assistir no Android.**

Netcine é um aplicativo gratuito de streaming para Android. Ele reúne filmes e séries de várias fontes em uma interface simples, com destaques, trailers, busca, player completo, downloads e perfis.

> O Netcine não hospeda nem distribui conteúdo. Ele apenas organiza e reproduz o que os add-ons escolhidos por você oferecem.

<p align="center">
  <a href="../../releases/latest"><img src="https://img.shields.io/github/v/release/camaraopitu7/netcine?label=vers%C3%A3o&color=e50914" alt="Última versão"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3ddc84?logo=android&logoColor=white" alt="Android 8.0 ou superior">
  <img src="https://img.shields.io/badge/idioma-Portugu%C3%AAs-2f81f7" alt="Português">
</p>

## Código-fonte

O código do aplicativo está nesta página, pronto para baixar e analisar:

- `netcine/app/` — aplicativo Android em Kotlin e Jetpack Compose
- `netcine/core/` — núcleo auxiliar em Rust
- `release-notes/` — notas de cada lançamento, usadas na publicação automática

## Download

Baixe a versão mais recente em **[Releases](../../releases/latest)**.

O arquivo do celular se chama `Netcine-Android-<versão>.apk` e o da TV se chama `Netcine-TV-<versão>.apk`.

### Como instalar

1. Baixe o `Netcine-Android-<versão>.apk` (celular) ou o `Netcine-TV-<versão>.apk` (TV) em Releases.
2. Abra o arquivo e permita a instalação de fontes desconhecidas quando o Android pedir.

Não é preciso criar conta.

## O que o aplicativo oferece

- **Início** — destaque principal, filtros de filmes e séries, "Continuar assistindo", recomendações e catálogos.
- **Clipes** — feed vertical com os trailers dos destaques, tocando automaticamente. A curadoria dá prioridade aos trailers dublados em português (outros idiomas só no final), destaca títulos famosos e lançamentos e sugere obras parecidas com o que você está assistindo agora, sem repetir o que você já assistiu.
- **Busca** — pesquisa em todos os add-ons instalados ao mesmo tempo, com resultados por relevância, tolerância a acentos e pequenos erros de digitação.
- **Detalhes** — títulos, sinopses e episódios aparecem já em português quando há versão em pt-BR, sem piscar em inglês; elenco, temporadas, trailer com controles de pausa, progresso, tempo e som (a escolha de som vale para os próximos títulos e volta desligada ao reabrir o app), faixa preta no topo com voltar e transmitir, e a coleção certa: só obras da mesma franquia, universo ou continuação real (por exemplo, Breaking Bad, Better Call Saul e El Camino). Os trailers são filtrados para descartar cartelas de estreia, anúncios e chamadas, priorizando trailers oficiais, dublados e em alta qualidade.
- **Player próprio** — abre no primeiro add-on que responde, com HLS, MP4, MKV e WebM, escolha de fonte, áudio e legendas, retomada de onde parou, brilho ajustável e troca automática de servidor. Um toque na tela mostra ou esconde os controles na hora, e ao voltar de outro aplicativo o episódio retoma do mesmo ponto sem recarregar. Na tela bloqueada o vídeo continua visível e tocando, com escurecimento leve enquanto o cadeado aparece; ele some sozinho em dois segundos, e só a bolinha do cadeado expande e desbloqueia os controles em dois toques, deixando a tela limpa até o próximo toque. As fontes e legendas do título e do próximo episódio são pré-carregadas para começar mais rápido.
- **Edição para TV** — interface própria navegável pelo controle remoto, com foco preso à tela ativa (detalhes, player, downloads e pop-ups não deixam as setas escapar para o que está atrás).
- **Transmitir para a TV** — encontra Chromecast e TVs com Google Cast na mesma rede Wi-Fi e envia o vídeo para a tela grande.
- **Downloads** — baixe títulos para assistir sem internet, com progresso na tela Downloads e opções de Wi-Fi e economia de espaço. Com o **Smart Downloads**, cada perfil pode reservar um espaço do aparelho para downloads automáticos: o próximo episódio de uma série já vista é baixado sozinho (e o anterior é apagado), e o **Downloads para você** separa filmes e séries conforme o seu histórico. Os downloads continuam em segundo plano com o app fechado, só no Wi-Fi, com notificação de progresso; pedidos feitos em dados móveis ficam em "Aguardando Wi-Fi" (ou baixam na hora, se você preferir) e os arquivos ficam no armazenamento interno e oculto do aplicativo, longe da galeria e dos arquivos do aparelho, tocando na hora mesmo offline.
- **Notificações** — página acessível pelo sino, com os downloads concluídos, o que dá para continuar assistindo e os títulos deixados prontos pelo Downloads para você.
- **Atualizações** — verifica a versão mais recente pelo feed oficial de releases, atualiza direto de qualquer versão antiga para a última, verifica em segundo plano e instala o APK baixado automaticamente (sem root o Android ainda pede confirmação).
- **Perfis** — até 5 perfis por aparelho, cada um com lista, histórico, avaliações e preferências próprias.
- **Minha Netcine** — um só lugar para continuar assistindo, curtidos, sua lista, trailers vistos e o histórico completo.
- **Configurações** — reprodução, acessibilidade (explica como escolher a audiodescrição no player), notificações, downloads, diagnóstico do aparelho e, no topo, o crédito do desenvolvedor com link para o GitHub.
- **Audiodescrição por título** — no player, em Idioma e legendas, a faixa com audiodescrição aparece como “Português (Áudio Descrição)” ao lado de “Português” quando a fonte oferece. A escolha fica salva para o filme ou para todos os episódios da série.
- **Add-ons** — instalação por link ou importação do arquivo do add-on.

## Add-ons que já vêm instalados

| Add-on | Função |
| --- | --- |
| FenixFlix, Stravo | Links de vídeo |
| Cinemeta, Streaming Catalogs | Catálogos e informações dos títulos |
| OpenSubtitles | Legendas |
| Magnetar, TorrentClaw, NoTorrent, CNCVerse | Catálogos e fontes extras |
| Brazuca Torrents | Fontes dubladas em português (configurável no site do add-on) |

Os add-ons de torrent só reproduzem com um serviço de debrid configurado. O Brazuca pode ser personalizado no site do add-on para usar o seu serviço de debrid e tocar direto no player.

## Compatibilidade

- Android **8.0** ou superior.
- Celulares, tablets e TV (edição própria do app).
- Interface em português.

## Perguntas frequentes

**O Netcine é gratuito?**
Sim. O aplicativo é gratuito e não tem anúncios.

**Preciso de conta?**
Não. Tudo fica salvo no seu aparelho.

**O aplicativo tem os filmes?**
Não. O conteúdo vem dos add-ons que você instala.

**Por que um título não abre?**
A disponibilidade depende dos add-ons. Tente outra fonte na tela de detalhes ou instale mais add-ons.

**Como o aplicativo é atualizado?**
Ao abrir, o Netcine consulta a versão mais recente e baixa a atualização em segundo plano. Quando o APK termina de baixar, o instalador abre sozinho; sem root, o Android pede a confirmação final. Também dá para verificar manualmente em Configurações → Atualizações.

## Apoie o Netcine

O Netcine é gratuito, sem anúncios e sem conta. Se quiser ajudar no desenvolvimento, faça uma doação via Pix.

<p align="center">
  <img src="docs/pix_qr.png" alt="QR code Pix para doação ao Netcine" width="240">
</p>

**Chave Pix (aleatória):** `a67f039e-098e-4d27-9eef-bbcc5b2cf40b`

No aplicativo, a doação fica em **Configurações do aplicativo → Apoie o Netcine** (celular) ou **Preferências → Apoie o Netcine** (TV), com o QR code e um botão para copiar o código Pix.

## Privacidade

- Sem conta, cadastro ou servidor próprio.
- Perfis, listas, histórico e downloads ficam apenas no aparelho.
- Nenhum dado é enviado ao desenvolvedor.
- As conexões vão somente para os add-ons instalados por você.

## Desenvolvedor

Desenvolvido por **[@camaraopitu7](https://github.com/camaraopitu7)** — assinatura **RNϟ**.

No aplicativo, o crédito ao desenvolvedor aparece no topo de **Configurações do aplicativo**, com um textinho curto, o @camaraopitu7, a assinatura RNϟ e um botão para o GitHub.

Sugestões, problemas e doações: use a opção **Apoie o Netcine** no aplicativo ou abra uma [issue](../../issues).

## Aviso legal

O Netcine é um cliente que lê catálogos e links fornecidos por add-ons de terceiros. O desenvolvedor não hospeda, distribui nem armazena conteúdo protegido por direitos autorais. O uso dos add-ons e do conteúdo acessado é de responsabilidade do usuário.
