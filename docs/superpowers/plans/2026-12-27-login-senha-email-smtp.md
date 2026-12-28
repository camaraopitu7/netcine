# Login por e-mail/senha, confirmação, recuperação e Gmail SMTP

## Objetivo

Trocar o login/cadastro por código OTP por um fluxo com e-mail e senha:

1. A pessoa digita o e-mail. O app consulta se já existe conta com esse e-mail.
2. Se existir: tela de senha (com "Esqueci a senha" e Google quando disponível).
3. Se não existir: tela de criar senha. O cadastro mantém a confirmação de e-mail do
   Supabase ligada e envia um link; ao abrir o link, o app confirma e entra.
4. "Esqueci a senha" envia um link que abre o app na tela "Crie uma nova senha".
5. O código de 6 dígitos continua apenas para confirmar a exclusão de conta.
6. Google continua via PKCE (`netcine://auth-callback`) e não gasta e-mail.
7. Gmail SMTP (senha de app) envia os e-mails do Supabase Auth e da Edge Function
   `send-login-alert`.

Sem alterar: Firebase de backup, TV (sem onboarding), crédito `camaraopitu7`, regras de
aviso de login, segurança RLS, publishable key no app/CI.

## Decisões técnicas

- **Consulta de existência**: nova Edge Function `account-exists` (POST `{email}`) usando
  service role apenas no servidor + RPC SQL `cloud_account_lookup(email, ip_hash)` com
  rate limit por hash de IP (60/h) e hash de e-mail (10/h). Retorna
  `{exists, has_password, has_google}`. Nunca expõe `auth.users` a anon/authenticated.
  O app envia `apikey` (publishable key) e `Authorization: Bearer <publishable key>`.
- **Links de e-mail**: `register`, `sendVerificationEmail` e `sendPasswordReset` passam
  `redirect_to=netcine://auth-callback`. O `/auth/v1/verify` do Supabase redireciona para
  `netcine://auth-callback#access_token=...&refresh_token=...&type=signup|recovery`.
  O app valida o access token em `GET /auth/v1/user` e adota a sessão. Em `recovery`,
  abre a tela obrigatória de nova senha; salvar usa `PUT /auth/v1/user {password}`.
- **Gmail SMTP**: `send-login-alert` passa a usar `denomailer@1.6.0` (`SMTPClient`,
  `smtp.gmail.com:465`, TLS) com segredos `GMAIL_USER`, `GMAIL_APP_PASSWORD` e
  `LOGIN_ALERT_FROM`. O Supabase Auth usa o mesmo SMTP via painel/Management API.
- **Conta só Google**: quando `exists && !has_password`, a tela de login mostra o botão
  Google (se disponível) e explica que a conta foi criada com Google; "Esqueci a senha"
  permite criar uma senha por e-mail.

## Tarefas

### 1. Migração + Edge Function `account-exists`
- Criar `supabase/migrations/20261227150000_netcine_account_lookup.sql`:
  - tabela `public.cloud_account_lookup_buckets` (RLS ligada, sem acesso anon/authenticated);
  - função `public.cloud_account_lookup(p_email text, p_ip_hash text) returns jsonb`
    `security definer`, com janela fixa de 1h e limites 60/IP e 10/e-mail (erro
    `rate_limited`), consultando `auth.users` e `auth.identities`;
  - `revoke all ... from public, anon, authenticated; grant execute ... to service_role;`.
- Criar `supabase/functions/account-exists/index.ts`: valida método/JSON/e-mail, exige
  header `apikey`, calcula SHA-256 do IP (`x-forwarded-for`), chama a RPC com service
  role, traduz `rate_limited` para HTTP 429 e nunca registra e-mail.
- `supabase/config.toml`: `[functions.account-exists] verify_jwt = false`.

### 2. Gmail SMTP em `send-login-alert`
- `supabase/functions/send-login-alert/index.ts`: remover Resend; enviar por
  `SMTPClient` (denomailer) com `GMAIL_USER`, `GMAIL_APP_PASSWORD`, `LOGIN_ALERT_FROM`,
  `LOGIN_ALERT_REPLY_TO` opcional; remover senha de qualquer mensagem de erro.
- Manter fila, tentativas, template, localização e contrato HTTP.
- Atualizar `supabase/README.md` (SMTP Gmail, segredos, Function, templates e fluxo).

### 3. Repositório Supabase Auth (Kotlin)
- `CloudModels.kt`: `CloudAccountLookup(exists, hasPassword, hasGoogle)` e
  `enum class EmailAuthLinkKind { SIGNUP, RECOVERY }`; novos métodos na interface:
  `lookupAccount`, `completeEmailAuthLink`, `updatePassword`, `clearPendingVerificationEmail`.
- `SupabaseAuthRepository.kt`:
  - `lookupAccount`: `POST functions/v1/account-exists`; mapeia 429/erros.
  - `register`, `sendPasswordReset`, `sendVerificationEmail`: query `redirect_to`.
  - `completeEmailAuthLink`: parse query/fragment, erro → `link_expired`, valida
    `GET auth/v1/user`, adota sessão e devolve `SIGNUP`/`RECOVERY`; limpa PKCE não usado.
  - `updatePassword`: valida ≥6, `PUT auth/v1/user` via `authorizedRequest`.
  - `clearPendingVerificationEmail`; companion `isEmailAuthLink(url)`.
  - Mensagem `MSG_LINK_EXPIRED`.
- Testes em `SupabaseAuthRepositoryTest.kt` (MockWebServer): lookup existente/novo/429,
  redirect_to em signup/recover/resend, link signup/recovery, link expirado, updatePassword
  e roteamento query (Google) vs fragment (e-mail).

### 4. CloudManager
- Remover estado/fluxo OTP de login (`sendEmailCode`, `resendEmailCode`, `clearEmailCode`,
  `verifyEmailCode`, `codeSentTo`, `codeResendAvailableAt`).
- Adicionar: `accountCheck: CloudAccountCheck?`, `checkAccount(email)`,
  `clearAccountCheck()`, `handleAuthCallback(url)`, `authLinkNotice` + dismiss,
  `passwordResetActive`, `passwordResetEmail`, `completePasswordReset(password)`,
  `cancelPasswordReset()`, `clearPendingVerification()`.
- Ajustar `register` (pending confirmation + mensagem), `signIn`
  (email_not_confirmed → pending), `sendPasswordReset` (com redirect).
- `handleAuthCallback` roteia Google vs link de e-mail; `RECOVERY` ativa overlay;
  erros viram `authLinkNotice` amigável.

### 5. UI de onboarding (celular)
- `CloudOnboardingUi.kt`: telas `Welcome`, `Email`, `Login`, `Create`, `ConfirmEmail`.
  - Email → `cloud.checkAccount` → `LaunchedEffect(cloud.accountCheck)` escolhe Login/Create.
  - Login: senha + "Esqueci a senha" + Google; se `!hasPassword`, orienta Google/recuperar.
  - Create: senha + confirmar (≥6), `register` → ConfirmEmail (ou entra se confirmado).
  - ConfirmEmail: instrui abrir o link no aparelho; "Reenviar e-mail"; "Já confirmei"
    (volta ao Login); "Trocar e-mail" limpa pendência.
  - Textos sem "código" e sem "sem senha".
- `PasswordResetGate` (em `CloudOnboardingUi.kt`, usado pelo `NetcineRoot`): overlay
  de tela cheia quando `cloud.passwordResetActive`; nova senha + confirmar, salvar
  (`completePasswordReset`) e "Cancelar e sair" (`cancelPasswordReset`).

### 6. UI da seção Conta + deep link
- `CloudAccountUi.kt`: `AuthMode { Email, Login, Create, ConfirmEmail, Reset }` com o
  mesmo fluxo, usando `AccountTextField`/`AccountButton` e D-pad da TV. Remover "Usar
  código"/OTP de login. Manter exclusão por código.
- `MainActivity.kt`: `handleIntent` chama `vm.cloudManager?.handleAuthCallback(...)` para
  `netcine://auth-callback`; `NetcineRoot` mostra `PasswordResetGate` quando ativo e um
  `AlertDialog` para `authLinkNotice`.

### 7. Validação local
- `node --test supabase/functions/send-login-alert/email.test.mjs supabase/functions/send-login-alert/location.test.mjs`
- `./gradlew :app:testDebugUnitTest` (ou teste focado) com os novos testes.
- Revisar `git diff` e conferir que nenhum segredo entrou no repo.

### 8. Configuração hospedada + E2E (requer PAT e senha de app do Gmail)
- Aplicar migração no Supabase hospedado (`20261227150000_netcine_account_lookup.sql`).
- Implantar `account-exists` e `send-login-alert` (v5) via Management API.
- Configurar Auth: SMTP Gmail (`smtp.gmail.com:465`, usuário `camaraopitu79@gmail.com`,
  senha de app, remetente `Netcine <...>`), templates PT-BR atuais, `uri_allow_list`
  contendo `netcine://auth-callback`.
- Segredos das funções: `GMAIL_USER`, `GMAIL_APP_PASSWORD`, `LOGIN_ALERT_FROM`,
  `LOGIN_ALERT_REPLY_TO`, `LOGIN_ALERT_SECURITY_URL`, `LOGIN_ALERT_WEBHOOK_SECRET`.
- Testar no projeto hospedado: lookup novo/existente, cadastro + link de confirmação,
  login por senha, recuperação de senha, Google, aviso de login (fila + e-mail),
  exclusão. Apagar conta temporária e conferir contagens zeradas.
- Compilar/testar no aparelho só com pedido; não publicar release.
