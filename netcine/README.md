# Netcine

Código-fonte do aplicativo **Netcine** para Android.

- Repositório oficial: https://github.com/camaraopitu7/netcine
- Download do APK: https://github.com/camaraopitu7/netcine/releases/latest

## Estrutura

- `app/` — aplicativo Android em Kotlin e Jetpack Compose
- `core/` — núcleo auxiliar em Rust
- `fallback/old/` — referência de versão (mantida em dia a cada release)

## Apoie o Netcine

Doações via Pix estão na opção **Apoie o Netcine** do aplicativo (em Configurações do aplicativo no celular e em Preferências na TV), com QR code e botão para copiar o código Pix.

## Desenvolvedor

Desenvolvido por [@camaraopitu7](https://github.com/camaraopitu7) — assinatura **RNϟ**. No aplicativo, o crédito aparece no topo de **Configurações do aplicativo**, com um botão para o GitHub.

## Novidades dos detalhes

- Ao tocar no trailer, os controles aparecem sobre o vídeo levemente escurecido: pausar/continuar, som, barra de progresso arrastável e o tempo atual no canto direito (ex.: `00:30`). Tocar na área livre do vídeo esconde os controles; tocar de novo mostra.
- O trailer sempre começa do início, sem retomar de onde parou.
- O som escolhido vale para os trailers dos próximos títulos: ligado continua ligado, desligado continua desligado.
- A escolha dos trailers prioriza clipes oficiais de canais verificados e distribuidoras conhecidas, descartando vídeos de canal/criador com pedidos de inscrição, like, análise, reação e top 10.
- O trailer é buscado e pré-carregado em segundo plano, e a lista fica guardada no aparelho para abrir mais rápido.
- O topo dos detalhes tem uma faixa preta fina com voltar à esquerda e transmitir à direita, e o trailer começa logo abaixo dela.
- A opção **Acessibilidade**, nas configurações do celular e nas preferências da TV, reúne a Audiodescrição e futuros recursos de acessibilidade.
- O crédito do desenvolvedor fica no topo das configurações, em um cartão compacto com "Desenvolvedor do Netcine", @camaraopitu7, assinatura RNϟ e botão GitHub.

## Build

O build oficial é feito pelo workflow em `.github/workflows/build.yml`.
