# Netcine

Código-fonte do aplicativo **Netcine** para Android.

- Repositório oficial: https://github.com/camaraopitu7/netcine
- Download do APK: https://github.com/camaraopitu7/netcine/releases/latest

## Estrutura

- `app/` — aplicativo Android em Kotlin e Jetpack Compose (edições celular e TV)
- `core/` — núcleo auxiliar em Rust
- `gradle.properties` — versões do celular e da TV, lidas pelo build e pela publicação

## Desenvolvedor

Desenvolvido por [@camaraopitu7](https://github.com/camaraopitu7) **RN®**.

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
- A atualização automática verifica em segundo plano e avisa quando há nova versão; o download acontece no app (Configurações → Atualizações ou pelo aviso), com conferência de SHA-256 e assinatura antes de abrir o instalador do Android.
- Na edição de TV, a navegação pelo controle remoto mantém o foco na tela ativa, sem escapar para telas escondidas atrás de detalhes, player, downloads ou pop-ups.
- Os downloads ficam no armazenamento interno do aplicativo, longe da galeria e dos arquivos do sistema, e tocam na hora sem internet. A tela Downloads mostra os títulos baixando com progresso, os baixados e os que falharam, com opção de apagar o arquivo. Fluxos HLS (inclusive com AES-128) viram uma playlist local, downloads progressivos retomam de onde pararam (Range) e o Wi-Fi obrigatório é respeitado do início ao fim.
- Os clipes agora são curados: trailers dublados em pt-BR vêm primeiro (outros idiomas só no final), títulos famosos e lançamentos ganham destaque e as sugestões seguem o que você está assistindo agora, sem repetir o que já foi assistido.
- Títulos, sinopses e episódios aparecem direto em português quando existe versão em pt-BR, sem piscar em inglês enquanto a tradução carrega.
- A coleção de um título mostra apenas obras da mesma franquia, universo ou continuação real, sem sugestões que só têm nome parecido.
- A opção de audiodescrição saiu dos Add-ons e ficou só em Acessibilidade, e as descrições de Acessibilidade e Notificações ficaram curtas e diretas.
- O trailer é buscado e pré-carregado em segundo plano, e a lista fica guardada no aparelho para abrir mais rápido.
- O topo dos detalhes tem uma faixa preta fina com voltar à esquerda e transmitir à direita, e o trailer começa logo abaixo dela.
- A opção **Acessibilidade**, nas configurações do celular e nas preferências da TV, reúne a Audiodescrição e futuros recursos de acessibilidade.

## Build

O build oficial é feito pelo workflow em `.github/workflows/build.yml`.

A cada push na `main` que altere código, recursos, dependências ou `release-notes/` (o catálogo diário não dispara build), o workflow compila os APKs e, se TODAS as etapas passarem, publica sozinho o lançamento no GitHub Releases. O build usa o Gradle Wrapper incluído no repositório (`./gradlew`) e o núcleo Rust é obrigatório: se `cargo test`/`cargo ndk` falhar, nenhum APK é publicado.

1. As versões ficam em `netcine/gradle.properties` (`netcine.phone.versionName` e `netcine.tv.versionName`) e viram a tag `v<celular>-tv<tv>`.
2. As notas do lançamento ficam em `release-notes/<tag>.md` (ex.: `release-notes/v1.0.15-tv0.1.19.md`).
3. Os APKs são anexados com os nomes oficiais `Netcine-Android-<versão>.apk` e `Netcine-TV-<versão>.apk`, junto com `SHA256SUMS.txt` (conferido pelo app ao baixar a atualização).
4. Se a tag da versão já existir, o workflow não sobrescreve o release nem os APKs.

Para lançar uma nova versão, basta subir as versões em `gradle.properties`, adicionar o arquivo de notas e fazer push na `main`.

## Testes

- Testes JVM (políticas de add-on, PIN, proxy de Cast, controle parental, trailer e qualidade): `./gradlew :app:testPhoneDebugUnitTest`.
- O workflow também gera um HLS de teste e roda os testes instrumentados no emulador antes de publicar.
