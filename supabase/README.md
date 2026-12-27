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

No painel do projeto, abra **SQL Editor > New query**, cole o conteúdo completo de
[`migrations/20261227000000_netcine_cloud.sql`](migrations/20261227000000_netcine_cloud.sql)
e execute. O script é idempotente (`create or replace`, `if not exists`, `drop ... if exists`),
pode ser reaplicado com segurança e cria:

- tabelas `public.cloud_accounts`, `public.cloud_items` e `public.cloud_devices`;
- RLS de leitura apenas do próprio usuário verificado;
- RPCs `cloud_push_changes`, `cloud_push_state`, `cloud_upsert_device`,
  `cloud_revoke_device`, `cloud_remove_device`, `cloud_delete_account_data` e
  `cloud_delete_account`;
- trigger que cria a conta ao cadastrar em `auth.users` e backfill das contas existentes.

Alternativa por CLI (com `supabase login` e `supabase link --project-ref <ref>`):

```bash
supabase db push
```

## 3. Configurar o Auth

Em **Authentication > Providers > Email**, mantenha **Email** habilitado (e-mail/senha)
e escolha o comportamento de confirmação:

- **Confirm email ligado** (recomendado): o cadastro guarda o e-mail pendente no app,
  o usuário clica no link recebido e só depois o sync é liberado no servidor
  (`cloud_is_verified()` exige `email_confirmed_at` preenchido).
- **Confirm email desligado**: o login funciona imediatamente após o cadastro.

Em **Authentication > URL Configuration**, ajuste a **Site URL** e as **Redirect URLs**
para o destino desejado depois do clique no e-mail (o padrão `http://localhost:3000`
funciona, embora mostre uma página inexistente após confirmar).

Em **Authentication > Rate Limits**, se necessário, aumente os limites de envio de
e-mail para o volume esperado.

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

- **Integração (Node + Supabase local)**: `supabase start && supabase db reset --no-seed`,
  exporte `API_URL`/`ANON_KEY`/`SERVICE_ROLE_KEY` de `supabase status -o env` para
  `SUPABASE_URL`/`SUPABASE_ANON_KEY`/`SUPABASE_SERVICE_ROLE_KEY` e rode
  `node supabase/tests/run.js`. O CI executa isso no job `supabase-tests`.
- **Emulador**: `CloudAuthInstrumentedTest`, `CloudSyncEmulatorTest` e
  `CloudMigrationEmulatorTest` rodam contra a stack local (`10.0.2.2:54321`).
- **JVM**: testes de `SupabaseAuthRepository`, gateway e `CloudManager` usam
  `MockWebServer`/fakes, sem rede.

## Referência rápida do contrato

- `cloud_items`: chave primária `(user_id, profile_id, kind, doc_id)`;
  `updated_at` é timestamp do servidor em milissegundos, estritamente crescente em
  cada atualização e usado como versão base do compare-and-set.
- Push atômico: `cloud_push_changes` valida o lote inteiro e, se qualquer documento
  divergir da `base_version`, não grava nada e devolve a lista de conflitos para o
  cliente reler e reaplicar.
- PIN, hashes, salvos locais sensíveis, avatar e mídia nunca trafegam nem são
  armazenados na nuvem.
