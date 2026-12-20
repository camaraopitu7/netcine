# Netcine

Código-fonte do aplicativo **Netcine** para Android.

- Repositório oficial: https://github.com/camaraopitu7/netcine
- Download do APK: https://github.com/camaraopitu7/netcine/releases/latest

## Estrutura

- `app/` — aplicativo Android em Kotlin e Jetpack Compose (edições celular e TV)
- `core/` — núcleo auxiliar em Rust
- `gradle.properties` — versões do celular e da TV, lidas pelo build e pela publicação

## Apoie o Netcine

Doações via Pix estão na opção **Apoie o Netcine** do aplicativo (em Configurações do aplicativo no celular e em Preferências na TV), com QR code e botão para copiar o código Pix.

## Desenvolvedor

Desenvolvido por [@camaraopitu7](https://github.com/camaraopitu7) — assinatura **RNϟ**. No aplicativo, o crédito aparece no topo de **Configurações do aplicativo**, com um botão para o GitHub.

## Novidades dos detalhes

- No player, um toque na tela mostra ou esconde os controles (pausa, avançar, idioma, velocidade e episódios) logo após tocar, inclusive trocando de episódio ou de fonte.
- Na tela bloqueada, o vídeo continua aparecendo e tocando, com um escurecimento leve enquanto o cadeado está visível. O cadeado some sozinho após dois segundos; toques fora dele escondem ou trazem o indicador de volta, e só a bolinha do cadeado (tocada duas vezes: expandir e desbloquear) libera os controles. Ao desbloquear, a tela segue limpa até o próximo toque.
- Ao sair do aplicativo e voltar, o episódio continua do mesmo ponto na hora: o player mantém o vídeo carregado e retoma a reprodução sem recarregar a fonte.
- As fontes e legendas do título e do próximo episódio são pré-carregadas em segundo plano, e a última fonte que tocou fica lembrada no aparelho para o vídeo abrir mais rápido.
- Ao tocar no trailer, os controles aparecem sobre o vídeo levemente escurecido: pausar/continuar, som, barra de progresso arrastável e o tempo atual no canto direito (ex.: `00:30`). Tocar na área livre do vídeo esconde os controles; tocar de novo mostra.
- O trailer sempre começa do início, sem retomar de onde parou.
- O som escolhido vale para os trailers dos próximos títulos: ligado continua ligado, desligado continua desligado.
- A escolha dos trailers prioriza clipes oficiais, dublados e em alta qualidade (HD/4K), descartando cartelas e chamadas de estreia ("em breve", "dia X no streaming"), anúncios e vídeos de canal/criador com pedidos de inscrição, like, análise, reação e top 10.
- O som dos trailers fica ligado entre um título e outro durante o uso, mas volta desativado ao sair e abrir o aplicativo de novo.
- As atualizações verificam a versão mais recente pelo feed oficial de releases, mostram sempre a última disponível e atualizam direto de qualquer versão antiga; a verificação manual força uma consulta nova.
- A atualização automática roda em segundo plano, baixa o APK, abre o instalador assim que o download termina e mostra a versão pronta para instalar quando o app está fechado.
- Na edição de TV, a navegação pelo controle remoto mantém o foco na tela ativa, sem escapar para telas escondidas atrás de detalhes, player, downloads ou pop-ups.
- Os downloads ficam no armazenamento interno do aplicativo, longe da galeria e dos arquivos do sistema, e tocam na hora sem internet. A tela Downloads mostra os títulos baixando com progresso, os baixados e os que falharam, com opção de apagar o arquivo.
- Os clipes agora são curados: trailers dublados em pt-BR vêm primeiro (outros idiomas só no final), títulos famosos e lançamentos ganham destaque e as sugestões seguem o que você está assistindo agora, sem repetir o que já foi assistido.
- Títulos, sinopses e episódios aparecem direto em português quando existe versão em pt-BR, sem piscar em inglês enquanto a tradução carrega.
- A coleção de um título mostra apenas obras da mesma franquia, universo ou continuação real, sem sugestões que só têm nome parecido.
- A opção de audiodescrição saiu dos Add-ons e ficou só em Acessibilidade, e as descrições de Acessibilidade e Notificações ficaram curtas e diretas.
- O trailer é buscado e pré-carregado em segundo plano, e a lista fica guardada no aparelho para abrir mais rápido.
- O topo dos detalhes tem uma faixa preta fina com voltar à esquerda e transmitir à direita, e o trailer começa logo abaixo dela.
- A opção **Acessibilidade**, nas configurações do celular e nas preferências da TV, reúne a Audiodescrição e futuros recursos de acessibilidade.
- O crédito do desenvolvedor fica no topo das configurações, em um cartão compacto com "Desenvolvedor do Netcine", @camaraopitu7, assinatura RNϟ e botão GitHub.

## Build

O build oficial é feito pelo workflow em `.github/workflows/build.yml`.

A cada push na `main` que altere `netcine/` ou `release-notes/`, o workflow compila os APKs e, se a compilação passar, publica sozinho o lançamento no GitHub Releases:

1. As versões ficam em `netcine/gradle.properties` (`netcine.phone.versionName` e `netcine.tv.versionName`) e viram a tag `v<celular>-tv<tv>`.
2. As notas do lançamento ficam em `release-notes/<tag>.md` (ex.: `release-notes/v1.0.15-tv0.1.19.md`).
3. Os APKs são anexados com os nomes oficiais `Netcine-Android-<versão>.apk` e `Netcine-TV-<versão>.apk`.

Para lançar uma nova versão, basta subir as versões em `gradle.properties`, adicionar o arquivo de notas e fazer push na `main`.
