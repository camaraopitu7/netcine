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
3. [`migrations/20261227130000_netcine_login_alert_device_details.sql`](migrations/20261227130000_netcine_login_alert_device_details.sql).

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
  exatamente um aviso `pending`.

O terceiro acrescenta à fila o nome configurado (`device_name`), o modelo real
(`device_model`) e o IP da sessão (`ip`, usado só para localização aproximada e apagado
após o envio).

Alternativa por CLI (com `supabase login` e `supabase link --project-ref <ref>`):

```bash
supabase db push
```

## 3. Configurar o Auth

O fluxo padrão do app é **entrar/criar conta com código de 6 dígitos por e-mail** (OTP do
Supabase Auth, sem senha). A senha continua disponível como opção legada em "Entrar com
senha" e para redefinição/exclusão.

Em **Authentication > Providers > Email**, mantenha **Email** habilitado e:

- **Confirm email ligado** (recomendado): o sync só é liberado no servidor com
  `email_confirmed_at` preenchido (`cloud_is_verified()`); o código de 6 dígitos já confirma
  o e-mail. Cadastros antigos por senha continuam respeitando a confirmação.
- **Email OTP Expiration**: `900` segundos (15 minutos), igual ao texto exibido na tela.
- **Email OTP Length**: `6`.
- **Rate Limits**: ajuste os limites de envio de e-mail para o volume esperado.

### Templates de e-mail (PT-BR, marca Netcine)

Edite os templates em **Authentication > Email Templates** com os arquivos de
[`email-templates/`](email-templates/) e os assuntos abaixo. Todos usam fundo preto,
o ícone do Netcine no topo (letra N vermelha em PNG transparente, sem fundo),
texto em português e **não mencionam Netflix**:

| Template do painel | Assunto sugerido | Arquivo | Variável usada |
| --- | --- | --- | --- |
| Magic Link | `Seu código de acesso ao Netcine` | [`email-templates/magic-link.html`](email-templates/magic-link.html) | `{{ .Token }}` (código de 6 dígitos) |
| Confirm signup | `Confirme seu e-mail no Netcine` | [`email-templates/confirm-signup.html`](email-templates/confirm-signup.html) | `{{ .ConfirmationURL }}` |
| Reset password (Recovery) | `Redefinir senha do Netcine` | [`email-templates/recovery.html`](email-templates/recovery.html) | `{{ .ConfirmationURL }}` |

O endpoint `/auth/v1/otp` de e-mail usa o template **Magic Link** do GoTrue; por isso ele
precisa conter `{{ .Token }}` (e não apenas um link). O template de confirmação de cadastro
por senha pode manter o botão com `{{ .ConfirmationURL }}`.

Para produção, configure **Authentication > Emails > SMTP Settings** com um provedor
próprio (remetente `Netcine <...>`) antes do lançamento, para melhorar a entrega e evitar
os limites do SMTP padrão do Supabase. Credenciais de SMTP ficam somente no painel.

### URL Configuration e Google

Em **Authentication > URL Configuration**:

- **Site URL**: endereço público do Netcine (ex.: `https://camaraopitu7.github.io/netcine/`);
- **Additional Redirect URLs**: adicione `netcine://auth-callback` (retorno do login Google
  pelo app). O Android declara esse deep link e troca o `code` pela sessão com PKCE.

Para habilitar **Continuar com Google** no app:

1. Crie um cliente OAuth 2.0 (tipo "Aplicativo da Web") no Google Cloud Console com
   URI de redirecionamento autorizado
   `https://<project-ref>.supabase.co/auth/v1/callback`.
2. Em **Authentication > Providers > Google**, ative o provedor e cole Client ID e Client
   Secret **apenas no painel** (nunca no app, no BuildConfig, no GitHub ou em logs).
3. O app consulta `GET /auth/v1/settings` e só exibe o card "Continuar com Google" quando
   `external.google` estiver `true`.

### Aviso de login em dispositivo desconhecido

O aviso é enviado somente quando uma conta faz login em um dispositivo novo (identificado
pelo `User-Agent` Netcine):

1. **Edge Function**: publique `functions/send-login-alert` com
   `supabase functions deploy send-login-alert` (ou pelo editor do painel).
2. **Segredos da função** (painel em **Edge Functions > Secrets** ou `supabase secrets set`):
   - `LOGIN_ALERT_WEBHOOK_SECRET`: segredo compartilhado com o webhook;
   - `RESEND_API_KEY`: chave da API do [Resend](https://resend.com);
   - `LOGIN_ALERT_FROM`: remetente verificado, ex. `Netcine <seguranca@seudominio.com>`;
   - opcionais: `LOGIN_ALERT_REPLY_TO` e `LOGIN_ALERT_SECURITY_URL`.
   `SUPABASE_URL` e `SUPABASE_SERVICE_ROLE_KEY` são injetados automaticamente pelo Supabase.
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
  `node supabase/tests/run.js`. Inclui OTP de 6 dígitos (`/auth/v1/otp` + `/auth/v1/verify`)
  e a fila de aviso de novo login (1º dispositivo sem aviso, repetido sem aviso, aparelho
  novo enfileira, RLS e exclusão em cascata). O CI executa isso no job `supabase-tests`.
- **Emulador**: `CloudAuthInstrumentedTest`, `CloudSyncEmulatorTest` e
  `CloudMigrationEmulatorTest` rodam contra a stack local (`10.0.2.2:54321`).
- **JVM**: `SupabaseAuthRepositoryTest` usa `MockWebServer` para OTP, Google PKCE,
  User-Agent e tradução de erros; os demais fluxos usam fakes, sem rede.

## Referência rápida do contrato

- `cloud_items`: chave primária `(user_id, profile_id, kind, doc_id)`;
  `updated_at` é timestamp do servidor em milissegundos, estritamente crescente em
  cada atualização e usado como versão base do compare-and-set.
- Push atômico: `cloud_push_changes` valida o lote inteiro e, se qualquer documento
  divergir da `base_version`, não grava nada e devolve a lista de conflitos para o
  cliente reler e reaplicar.
- PIN, hashes, salvos locais sensíveis, avatar e mídia nunca trafegam nem são
  armazenados na nuvem.
