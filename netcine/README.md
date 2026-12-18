# Netcine

Código-fonte do aplicativo **Netcine** para Android.

- Repositório oficial: https://github.com/camaraopitu7/netcine
- Download do APK: https://github.com/camaraopitu7/netcine/releases/latest

## Estrutura

- `app/` — aplicativo Android em Kotlin e Jetpack Compose
- `core/` — núcleo auxiliar em Rust
- `fallback/old/` — referência de versão (mantida em dia a cada release)

## Apoie o Netcine

Doações via Pix e créditos do desenvolvedor estão na opção **Apoie o Netcine** do aplicativo e no README principal do repositório.

## Novidades dos detalhes

- Ao tocar no trailer, os controles aparecem sobre o vídeo levemente escurecido: pausar/continuar, som, barra de progresso arrastável e o tempo atual no canto direito (ex.: `00:30`).
- O som escolhido vale para os trailers dos próximos títulos: ligado continua ligado, desligado continua desligado.
- O topo dos detalhes tem uma faixa preta com voltar à esquerda e transmitir à direita, e o trailer começa logo abaixo dela.

## Build

O build oficial é feito pelo workflow em `.github/workflows/build.yml`.
