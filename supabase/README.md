# Nuvem Netcine no Supabase

Este diretório contém o esquema, as regras de segurança (RLS + RPCs), a
configuração local e os testes de integração da conta/sincronização do Netcine.
O aplicativo **não** embute a chave `service_role`; ela existe apenas no
ambiente local, nos testes e no CI.

## 1. Criar o projeto hospedado

1. Acesse <https://supabase.com/dashboard> e crie uma conta (plano gratuito, sem cartão).
2. Crie um projeto novo, de preferência na região `South America (São Paulo)` (`sa-east-1`).
   Guarde a senha do banco escolhida no assistente.
3. Aguarde o provisionamento (alguns minutos).

## 2. Aplicar o esquema

No painel do projeto, abra **SQL Editor > New query** e execute, nesta ordem, o
conteúdo completo de:

1. [`migrations/20261227000000_netcine_cloud.sql`](migrations/20261227000000_netcine_cloud.sql);
2. [`migrations/20261227120000_netcine_login_alerts.sql`](migrations/20261227120000_netcine_login_alerts.sql);
3. [`migrations/20261227130000_netcine_login_alert_device_details.sql`](migrations/20261227130000_netcine_login_alert_device_details.sql);
4. [`migrations/20261227150000_netcine_account_lookup.sql`](migrations/20261227150000_netcine_account_lookup.sql).

Os scripts são idempotentes (`create or replace`, `if not exists`, `drop ... if exists`) e
podem ser reaplicados com segurança. O primeiro cria:

- tabelas `public.cloud_accounts`, `public.cloud_items` e `public.cloud_devices`;
- RLS de leitura apenas do próprio usuário verificado;
- RPCs `cloud_push_changes`, `cloud_push_state`, `cloud_upsert_device`,
  `cloud_revoke_device`, `cloud_remove_device`, `cloud_delete_account_data` e
  `cloud_delete_account`;
- trigger que cria a conta ao cadastrar em `auth.users` e backfill das contas existentes.

O segundo cria o aviso de login em dispositivo desconhecido:

- tabelas `public.cloud_login_devices` (dispositivos já vistos por conta) e
  `public.cloud_login_alerts` (fila de e-mails pendentes), sem leitura/escrita por
  `anon`/`authenticated`;
- trigger em `auth.sessions` que reconhece o User-Agent
  `Netcine/<versão> (Android Phone|TV; <id da instalação>; name=<b64url>; model=<b64url>)`
  (e o formato antigo sem `name`/`model`): a primeira sessão/dispositivo da conta só é
  registrada, login repetido no mesmo aparelho não gera aviso e um aparelho novo enfileira
  exatamente um aviso `pending`. Sessões de clientes fora desse padrão (navegador, script)
  entram como dispositivo `other` (hash do User-Agent, sem IP) e também geram aviso na
  primeira vez — trocar o cabeçalho não contorna o alerta.

O terceiro acrescenta à fila o nome configurado (`device_name`), o modelo real
(`device_model`) e o IP da sessão (`ip`, usado só para localização aproximada e apagado
após o envio).

O quarto cria a tabela `public.cloud_account_lookup_buckets` e a função
`public.cloud_account_lookup(email, ip_hash)`, executável apenas pela `service_role`. Ela
responde se existe conta com o e-mail e se ela tem senha e/ou Google, com limite de 60
consultas por hora por hash de IP e 10 por hora por hash de e-mail. Guarda só hashes e
contadores, nunca o e-mail ou o IP em texto puro.

O quinto (`20261227200000_netcine_security_hardening.sql`) aplica o endurecimento da
auditoria: `poster`/`background` só aceitam URL `http(s)` (ou vazia), `releaseInfo` usa
validação de texto; o gatilho de aviso de login deixa de ignorar User-Agents fora do
padrão (viram `other` com hash do UA); `cloud_revoke_device` também apaga em
`auth.sessions` as sessões do aparelho (o User-Agent do app contém o id da instalação),
invalidando o refresh token na hora; e o bucket por e-mail do lookup usa SHA-256.

Alternativa por CLI (com `supabase login` e `supabase link --project-ref <ref>`):

```bash
supabase db push
```

## 3. Configurar o Auth

O fluxo padrão do app é **e-mail + senha** (com **Continuar com Google** quando o provedor
Google está ativo):

1. A pessoa informa o e-mail. O app chama a Edge Function `account-exists`, que consulta
   `cloud_account_lookup` e diz se já existe conta com aquele e-mail.
2. Se existir: tela de senha, com "Esqueci a senha" e Google.
3. Se não existir: tela para criar a senha. Com **Confirm email** ligado, o Supabase cria a
   conta e envia **um código de 6 dígitos**; a pessoa digita o código no app, que confirma e
   entra. Com `mailer_autoconfirm=true` (modo temporário), a conta já entra confirmada e o
   app adapta os textos lendo `mailer_autoconfirm` em `GET /auth/v1/settings`.
4. "Esqueci a senha" envia um **código de 6 dígitos**; a pessoa digita o código e cria a
   nova senha na tela **Redefina sua senha** do app.
5. O mesmo código de 6 dígitos é usado na confirmação de **exclusão de conta**.
   **Modo temporário atual:** enquanto o projeto hospedado usa `mailer_autoconfirm=true`
   com os templates padrão de link, o app envia `redirect_to=netcine://auth-callback` no
   cadastro, na recuperação e no reenvio e aceita o link de confirmação/recuperação. Como o
   esquema customizado pode ser interceptado por outro app, o app só adota o link quando
   o token é válido **e** o e-mail é o mesmo que pediu a recuperação/cadastro neste aparelho
   **e** não existe sessão ativa de outra conta (um link de fora nunca troca a conta
   conectada). Ao ativar os templates OTP (código de 6 dígitos), remova o `redirect_to` e o
   tratamento de links de e-mail no app; o deep link fica só para o login Google com PKCE.
6. Login com Google no celular usa o seletor de contas nativo (Credential Manager + ID
   token) e não gasta e-mail; na TV ou sem Google Play Services cai no OAuth + PKCE.
7. Na tela de e-mail, **Continuar sem conta** (abaixo do Google) pede confirmação e encerra
   o onboarding mantendo perfis, listas e histórico somente neste aparelho.
8. Ao entrar em um aparelho sem perfis locais (instalação limpa ou dados apagados), o app
   consulta os perfis da conta na nuvem e oferece **restaurar** um ou todos antes de abrir
   o seletor. A restauração reutiliza o UUID e baixa histórico, lista, avaliações, trailers
   e preferências; o PIN nunca sai do aparelho antigo, então o perfil restaurado nasce sem
   PIN. Se a conta ainda não tiver perfis (ou a pessoa pular), o app segue para criar o
   primeiro perfil local. A importação individual também continua disponível em
   **Conta → Perfis na nuvem**.

Em **Authentication > Providers > Email**, mantenha **Email** habilitado e:

- **Confirm email ligado**: o sync só é liberado no servidor com `email_confirmed_at`
  preenchido (`cloud_is_verified()`). Mantenha desligado (`mailer_autoconfirm=true`) apenas
  enquanto o envio de e-mails estiver pausado; ao reativar o domínio/Resend, ligue de novo.
- **Email OTP Expiration**: `900` segundos (usado nos códigos de confirmação, recuperação e exclusão).
- **Email OTP Length**: `6`.
- **Rate Limits**: ajuste os limites de envio de e-mail para o volume esperado (o Gmail
  gratuito aceita cerca de 500 e-mails por dia).

### Templates de e-mail (PT-BR, marca Netcine)

Edite os templates em **Authentication > Email Templates** com os arquivos de
[`email-templates/`](email-templates/) e os assuntos abaixo. Todos usam fundo preto,
o ícone do Netcine no topo (letra N vermelha em PNG transparente, sem fundo),
texto em português e **não mencionam Netflix**:

| Template do painel | Assunto sugerido | Arquivo | Variável usada |
| --- | --- | --- | --- |
| Magic Link | `Seu código de segurança do Netcine` | [`email-templates/magic-link.html`](email-templates/magic-link.html) | `{{ .Token }}` (código de 6 dígitos da exclusão) |
| Confirm signup | `Confirme seu e-mail no Netcine` | [`email-templates/confirm-signup.html`](email-templates/confirm-signup.html) | `{{ .Token }}` (código de 6 dígitos) |
| Reset password (Recovery) | `Redefinir senha do Netcine` | [`email-templates/recovery.html`](email-templates/recovery.html) | `{{ .Token }}` (código de 6 dígitos) |

Os três templates usam `{{ .Token }}` (código de 6 dígitos) e **não** incluem
`{{ .ConfirmationURL }}`; com eles ativos, o app não envia `redirect_to` em cadastro,
recuperação nem reenvio e recusa tokens de e-mail que cheguem pelo deep link
`netcine://auth-callback`. No cadastro o app verifica com `POST /auth/v1/verify`
`type=signup`; na recuperação, `type=recovery` seguido de `PUT /auth/v1/user` com a nova
senha. Exige **Email OTP Length** `6` e **Email OTP Expiration** `900` (ou mais, se quiser
códigos mais duradouros). Enquanto os templates ativos no painel ainda forem os de link
(modo temporário com `mailer_autoconfirm=true`), o app aceita o link de recuperação apenas
para o e-mail que o pediu neste aparelho e nunca troca uma sessão ativa por outra conta.

### SMTP (Gmail) para o Auth

Configure **Authentication > Emails > SMTP Settings** (ou os campos `smtp_*` na
Management API) com a conta Gmail do projeto:

- **Host**: `smtp.gmail.com`
- **Port**: `465` (SSL/TLS)
- **Username**: o endereço Gmail (ex.: `camaraopitu79@gmail.com`)
- **Password**: uma **senha de app** do Gmail (16 caracteres, gerada em
  <https://myaccount.google.com/apppasswords>; exige verificação em duas etapas e não é a
  senha normal da conta)
- **Sender email**: o mesmo endereço Gmail
- **Sender name**: `Netcine`

Credenciais de SMTP ficam somente no painel/Management API, nunca no app, no repositório
ou em logs. A senha de app pode ser revogada a qualquer momento na mesma página do Google.
O limite gratuito do Gmail é de cerca de 500 destinatários por dia; por isso o app só envia
e-mail em confirmação de cadastro, recuperação de senha, código de exclusão e aviso de login
em dispositivo desconhecido (login com senha ou Google não envia e-mail).

### URL Configuration e Google

Em **Authentication > URL Configuration**:

- **Site URL**: endereço público do Netcine (ex.: `https://camaraopitu7.github.io/netcine/`);
- **Additional Redirect URLs**: adicione `netcine://auth-callback`. É usado pelo login
  Google web/PKCE (`?code=...`) e, no modo temporário com templates de link, também pela
  confirmação de cadastro e recuperação de senha (`#access_token=...`, aceito só quando o
  e-mail coincide com o pedido feito neste aparelho). Com os templates OTP ativos, fica
  somente o Google web/PKCE.

Para habilitar **Continuar com Google** no app:

1. Crie um cliente OAuth 2.0 (tipo "Aplicativo da Web") no Google Cloud Console com
   URI de redirecionamento autorizado
   `https://<project-ref>.supabase.co/auth/v1/callback`.
2. Crie também um cliente OAuth 2.0 do tipo **Android** com o pacote `com.lumen.app` e o
   SHA-1 da chave release. O login nativo do celular usa o Web Client ID como
   `serverClientId` (valor público em `netcine/gradle.properties`, sem Client Secret).
3. Em **Authentication > Providers > Google**, ative o provedor e cole os Client IDs
   (Web e Android, separados por vírgula) e o Client Secret **apenas no painel** (nunca no
   app, no BuildConfig, no GitHub ou em logs). Ative **Skip nonce checks** para o ID token
   emitido pelo Credential Manager.
4. O app consulta `GET /auth/v1/settings` e só exibe o card "Continuar com Google" quando
   `external.google` estiver `true`.

### Aviso de login em dispositivo desconhecido

O aviso é enviado somente quando uma conta faz login em um dispositivo novo (identificado
pelo `User-Agent` Netcine):

1. **Edge Functions**: publique `functions/send-login-alert` e `functions/account-exists`
   com `supabase functions deploy send-login-alert --no-verify-jwt` e
   `supabase functions deploy account-exists --no-verify-jwt` (ou pelo editor do painel).
   `send-login-alert` autentica o webhook pelo segredo; `account-exists` usa a chave pública
   e aplica rate limit na RPC SQL.
2. **Segredos da função `send-login-alert`** (painel em **Edge Functions > Secrets** ou
   `supabase secrets set`):
   - `LOGIN_ALERT_WEBHOOK_SECRET`: segredo compartilhado com o webhook;
   - `GMAIL_USER`: conta Gmail autenticada no SMTP;
   - `GMAIL_APP_PASSWORD`: senha de app do Gmail;
   - `LOGIN_ALERT_FROM`: remetente, ex. `Netcine <conta@gmail.com>` (precisa ser a mesma
     conta do `GMAIL_USER`);
   - opcionais: `LOGIN_ALERT_REPLY_TO`, `LOGIN_ALERT_SECURITY_URL`, `SMTP_HOSTNAME`
     (padrão `smtp.gmail.com`) e `SMTP_PORT` (padrão `465`).
   `SUPABASE_URL` e `SUPABASE_SERVICE_ROLE_KEY` são injetados automaticamente pelo Supabase.
   `account-exists` só precisa dessas duas variáveis automáticas.
3. **Database Webhook** em **Integrations > Database Webhooks**: evento **Insert** na
   tabela `public.cloud_login_alerts`, método `POST`, URL
   `https://<project-ref>.supabase.co/functions/v1/send-login-alert` e header
   `x-netcine-webhook-secret: <mesmo segredo>`.
4. O e-mail sai no visual escuro do Netcine com o ícone (letra N) no topo, tipo de
   dispositivo (celular ou TV), nome configurado, modelo real, localização aproximada,
   data/hora e orientação "Se não foi você". Falhas são retentadas até 3 vezes; a função
   também aceita `POST { "mode": "pending" }` (com o header do segredo) para reprocessar a
   fila pendente manualmente ou por agendamento.

## 4. Configurar o app e o CI

Em **Project Settings > API**, copie:

- **Project URL** → variável `NETCINE_SUPABASE_URL`;
- chave **anon/public** (não use a `service_role` no app) → variável `NETCINE_SUPABASE_ANON_KEY`.

No GitHub, em **Settings > Secrets and variables > Actions > Variables**, cadastre as
duas variáveis. O workflow [`../.github/workflows/build.yml`](../.github/workflows/build.yml)
as injeta no `BuildConfig` do APK. Sem elas o app compila normalmente e opera 100% local,
com a nuvem indisponível.

Para compilar localmente:

```bash
cd netcine
NETCINE_SUPABASE_URL="https://<ref>.supabase.co" \
NETCINE_SUPABASE_ANON_KEY="<anon-key>" \
./gradlew assembleDebug
```

## 5. Testes

- **E-mail e templates (sem stack)**: `node --test supabase/functions/send-login-alert/email.test.mjs supabase/functions/send-login-alert/location.test.mjs`
  valida o HTML/texto do aviso de novo login, a localização aproximada e os templates de
  Auth (PT-BR, ícone no topo, sem "Netflix").
- **Integração (Node + Supabase local)**: `supabase start && supabase db reset --no-seed`,
  exporte `API_URL`/`ANON_KEY`/`SERVICE_ROLE_KEY` de `supabase status -o env` para
  `SUPABASE_URL`/`SUPABASE_ANON_KEY`/`SUPABASE_SERVICE_ROLE_KEY` e rode
  `node supabase/tests/run.js`. Inclui OTP de 6 dígitos (`/auth/v1/otp` + `/auth/v1/verify`),
  a RPC `cloud_account_lookup` (só service_role, retorno de métodos e rate limit por
  e-mail) e a fila de aviso de novo login (1º dispositivo sem aviso, repetido sem aviso,
  aparelho novo enfileira, RLS e exclusão em cascata). O CI executa isso no job
  `supabase-tests`.
- **Emulador**: `CloudAuthInstrumentedTest`, `CloudSyncEmulatorTest` e
  `CloudMigrationEmulatorTest` (inclui restauração em instalação limpa) rodam contra a
  stack local (`10.0.2.2:54321`).
- **JVM**: `SupabaseAuthRepositoryTest` usa `MockWebServer` para cadastro e recuperação
  temporários por link (com validação de conta/e-mail), códigos OTP, nova senha, OTP de
  exclusão, Google PKCE, User-Agent e tradução de erros; os demais fluxos usam fakes, sem rede.

## Referência rápida do contrato

- `cloud_items`: chave primária `(user_id, profile_id, kind, doc_id)`;
  `updated_at` é timestamp do servidor em milissegundos, estritamente crescente em
  cada atualização e usado como versão base do compare-and-set.
- Push atômico: `cloud_push_changes` valida o lote inteiro e, se qualquer documento
  divergir da `base_version`, não grava nada e devolve a lista de conflitos para o
  cliente reler e reaplicar.
- PIN, hashes, salvos locais sensíveis, avatar e mídia nunca trafegam nem são
  armazenados na nuvem.
