# Netcine

**Seus filmes e séries, organizados e prontos para assistir no Android.**

Netcine é um aplicativo gratuito de streaming para Android. Ele reúne filmes e séries de várias fontes em uma interface simples, com destaques, trailers, busca, player completo, downloads e perfis.

> O Netcine não hospeda, não distribui e não armazena conteúdo. Ele apenas organiza e reproduz o que os add-ons escolhidos por você oferecem.

<p align="center">
  <a href="../../releases/latest"><img src="https://img.shields.io/github/v/release/camaraopitu7/netcine?label=vers%C3%A3o&color=e50914" alt="Última versão"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3ddc84?logo=android&logoColor=white" alt="Android 8.0 ou superior">
  <img src="https://img.shields.io/badge/idioma-Portugu%C3%AAs-2f81f7" alt="Português">
</p>

## Telas

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/celular-perfis.jpg" width="220" alt="Perfis no celular"><br><sub>Perfis (celular)</sub></td>
    <td align="center"><img src="docs/screenshots/celular-inicio.jpg" width="220" alt="Início no celular"><br><sub>Início (celular)</sub></td>
    <td align="center"><img src="docs/screenshots/celular-detalhes.jpg" width="220" alt="Detalhes no celular"><br><sub>Detalhes (celular)</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/tv-perfis.jpg" width="260" alt="Perfis na TV"><br><sub>Perfis (TV)</sub></td>
    <td align="center"><img src="docs/screenshots/tv-inicio.jpg" width="260" alt="Início na TV"><br><sub>Início (TV)</sub></td>
    <td align="center"><img src="docs/screenshots/tv-detalhes.jpg" width="260" alt="Detalhes na TV"><br><sub>Detalhes (TV)</sub></td>
  </tr>
</table>

## Código-fonte

O código do aplicativo está nesta página, pronto para baixar e analisar:

- `netcine/app/` — aplicativo Android em Kotlin e Jetpack Compose
- `netcine/core/` — núcleo auxiliar em Rust
- `release-notes/` — notas de cada lançamento, usadas na publicação automática

## Como baixar

Baixe a versão mais recente em **[Lançamentos](../../releases/latest)**.

- **Netcine Android** — celular e tablet
- **Netcine TV** — televisão

Abra o arquivo baixado e permita a instalação de fontes desconhecidas quando o Android pedir. Não é preciso criar conta.

## O que o aplicativo oferece

- Filmes e séries organizados a partir dos add-ons que você instala, com busca, recomendações, perfis e Minha lista.
- Clipes e trailers com prioridade para o dublado em português.
- Player completo com escolha de fonte, áudio e legendas, retomada de onde parou e downloads para assistir offline.
- Atualizações automáticas e edição própria para TV com navegação pelo controle remoto.

## Add-ons que já vêm instalados

| Add-on | Função |
| --- | --- |
| FenixFlix, Stravo | Links de vídeo |
| Cinemeta, Streaming Catalogs | Catálogos e informações dos títulos |
| OpenSubtitles | Legendas |
| Magnetar, TorrentClaw, NoTorrent, CNCVerse | Catálogos e fontes extras |
| Brazuca Torrents | Fontes dubladas em português |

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
Ao abrir (e periodicamente em segundo plano), o Netcine consulta a versão mais recente e avisa quando há uma atualização. O download só acontece com o app aberto, em Configurações → Atualizações ou no aviso; antes de instalar, o app confere o SHA-256 publicado no release (`SHA256SUMS.txt`) e a assinatura do APK. O instalador do Android sempre pede a confirmação final.

## Apoie o Netcine

<p align="center">
  <a href="https://camaraopitu7.github.io/netcine/apoie.html"><img src="https://img.shields.io/badge/%E2%9D%A4%20Apoie%20o%20Netcine-E50914?style=flat-square" alt="Apoie o Netcine"></a>
</p>

## Privacidade e segurança

- Sem conta, cadastro ou servidor próprio.
- Perfis, listas, histórico e downloads ficam apenas no aparelho.
- Nenhum dado é enviado ao desenvolvedor.
- As conexões vão somente para os add-ons instalados por você.
- O app só aceita add-ons e atualizações por **HTTPS**; endereços locais (`localhost`, rede interna, IPs privados) são recusados.
- Nenhum add-on é instalado sozinho: links `stremio://`, páginas de add-on e URLs coladas mostram o endereço e pedem confirmação.
- O bloqueio de perfil usa PBKDF2-HMAC-SHA256 com sal e 120 mil iterações (hashes antigos são atualizados no próximo login).
- A ponte de Cast para a TV só repassa cookies/autorização ao host original do vídeo, nunca a CDNs de terceiros.
- O APK é verificado por SHA-256 e assinatura antes de abrir o instalador; não há instalação silenciosa com root.

## Desenvolvedor

Desenvolvido por **[@camaraopitu7](https://github.com/camaraopitu7) RN®**.

Sugestões e problemas: abra uma [issue](../../issues).

## Aviso legal

O Netcine é um cliente que lê catálogos e links fornecidos por add-ons de terceiros. O desenvolvedor não hospeda, não distribui e não armazena conteúdo protegido por direitos autorais. O uso dos add-ons e do conteúdo acessado é de responsabilidade do usuário.
