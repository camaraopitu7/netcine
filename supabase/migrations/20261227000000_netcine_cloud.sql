-- Netcine — backend de conta/sincronização no Supabase (versão de esquema 1).
--
-- Modelo equivalente ao contrato anterior (versão 1):
--   cloud_accounts(user_id)                        metadados da conta
--   cloud_items(user_id, profile_id, kind, doc_id, key, schema_version,
--               deleted, payload jsonb, updated_at)  perfis, itens e preferências
--   cloud_devices(user_id, device_id, label, platform, schema_version,
--                 created_at, updated_at, revoked)
--
-- Regras de segurança:
--  - RLS: cada conta lê somente as próprias linhas.
--  - Escritas diretas nas tabelas são revogadas de anon/authenticated; toda mutação
--    passa por RPC security definer que usa auth.uid() e valida o contrato completo.
--  - `updated_at` é sempre timestamp do servidor em milissegundos, estritamente
--    crescente por documento (base do compare-and-set do sync).
--  - PIN, hash, salt, avatar, foto, buscas e mídia nunca fazem parte do esquema.

-- ---------------------------------------------------------------- utilidades

create or replace function public.cloud_now_ms()
returns bigint
language sql
volatile
as $$
  select (extract(epoch from clock_timestamp()) * 1000)::bigint;
$$;

-- Gate de e-mail verificado no servidor (o app também bloqueia o sync localmente).
-- Fica em security definer porque `auth.users` não é legível pelo role authenticated.
create or replace function public.cloud_is_verified()
returns boolean
language sql
stable
security definer
set search_path = public, pg_temp
as $$
  select coalesce(
    (select u.email_confirmed_at is not null from auth.users u where u.id = auth.uid()),
    false
  );
$$;

create or replace function public.cloud_is_uuid(value text)
returns boolean
language sql
immutable
as $$
  select coalesce(value ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$', false);
$$;

create or replace function public.cloud_is_int(v jsonb)
returns boolean
language sql
immutable
as $$
  select coalesce(jsonb_typeof(v) = 'number' and (v #>> '{}') ~ '^-?[0-9]+$', false);
$$;

create or replace function public.cloud_int_in(v jsonb, lo numeric, hi numeric)
returns boolean
language sql
immutable
as $$
  select coalesce(
    case
      when public.cloud_is_int(v) then (v #>> '{}')::numeric between lo and hi
      else false
    end,
    false
  );
$$;

create or replace function public.cloud_keys_ok(p jsonb, allowed text[], required text[])
returns boolean
language sql
immutable
as $$
  select case
    when p is null or jsonb_typeof(p) <> 'object' then false
    else
      not exists (
        select 1 from jsonb_object_keys(p) k
        where not (k = any(allowed))
      )
      and not exists (
        select 1 from unnest(required) r
        where not (p ? r)
      )
  end;
$$;

create or replace function public.cloud_optional_url(p jsonb, field text)
returns boolean
language sql
immutable
as $$
  select coalesce(
    not (p ? field)
    or p -> field = 'null'::jsonb
    or (jsonb_typeof(p -> field) = 'string' and char_length(p ->> field) <= 800),
    false
  );
$$;

create or replace function public.cloud_optional_short(p jsonb, field text)
returns boolean
language sql
immutable
as $$
  select coalesce(
    not (p ? field)
    or p -> field = 'null'::jsonb
    or (jsonb_typeof(p -> field) = 'string' and char_length(p ->> field) <= 40),
    false
  );
$$;

create or replace function public.cloud_optional_nonneg_int(p jsonb, field text)
returns boolean
language sql
immutable
as $$
  select coalesce(
    not (p ? field)
    or p -> field = 'null'::jsonb
    or public.cloud_int_in(p -> field, 0, 9223372036854775807),
    false
  );
$$;

create or replace function public.cloud_valid_genres(v jsonb)
returns boolean
language sql
immutable
as $$
  select case
    when v is null or jsonb_typeof(v) <> 'array' then false
    when jsonb_array_length(v) > 20 then false
    else not exists (
      select 1
      from jsonb_array_elements(v) g
      where jsonb_typeof(g) <> 'string'
         or char_length(g #>> '{}') < 1
         or char_length(g #>> '{}') > 60
    )
  end;
$$;

create or replace function public.cloud_valid_title_shape(m jsonb)
returns boolean
language sql
immutable
as $$
  select public.cloud_keys_ok(
    m,
    array['id', 'type', 'name', 'poster', 'background', 'genres', 'releaseInfo', 'ageRating'],
    array['id', 'type', 'name', 'genres']
  );
$$;

create or replace function public.cloud_valid_title_fields(m jsonb)
returns boolean
language sql
immutable
as $$
  select coalesce(
    jsonb_typeof(m) = 'object'
    and jsonb_typeof(m -> 'id') = 'string'
    and char_length(m ->> 'id') between 1 and 200
    and jsonb_typeof(m -> 'type') = 'string'
    and char_length(m ->> 'type') between 1 and 40
    and jsonb_typeof(m -> 'name') = 'string'
    and char_length(m ->> 'name') between 1 and 200
    and public.cloud_optional_url(m, 'poster')
    and public.cloud_optional_url(m, 'background')
    and public.cloud_optional_url(m, 'releaseInfo')
    and public.cloud_optional_short(m, 'ageRating')
    and public.cloud_valid_genres(m -> 'genres'),
    false
  );
$$;

create or replace function public.cloud_valid_saved_payload(p jsonb)
returns boolean
language sql
immutable
as $$
  select public.cloud_keys_ok(
    p,
    array['id', 'type', 'name', 'poster', 'background', 'genres', 'releaseInfo', 'ageRating'],
    array['id', 'type', 'name', 'genres']
  ) and public.cloud_valid_title_fields(p);
$$;

create or replace function public.cloud_valid_history_payload(p jsonb)
returns boolean
language sql
immutable
as $$
  select public.cloud_keys_ok(
    p,
    array[
      'id', 'type', 'name', 'poster', 'background', 'genres', 'season', 'episode',
      'epTitle', 'pos', 'dur', 't', 'done', 'releaseInfo', 'ageRating', 'videoId',
      'entryUpdatedAt', 'completedAt'
    ],
    array[
      'id', 'type', 'name', 'genres', 'season', 'episode', 'epTitle', 'pos', 'dur',
      't', 'done', 'videoId', 'entryUpdatedAt'
    ]
  )
  and public.cloud_valid_title_fields(
    jsonb_build_object(
      'id', p -> 'id', 'type', p -> 'type', 'name', p -> 'name',
      'poster', p -> 'poster', 'background', p -> 'background',
      'genres', p -> 'genres', 'releaseInfo', p -> 'releaseInfo',
      'ageRating', p -> 'ageRating'
    )
  )
  and public.cloud_int_in(p -> 'season', 0, 10000)
  and public.cloud_int_in(p -> 'episode', 0, 10000)
  and jsonb_typeof(p -> 'epTitle') = 'string'
  and char_length(p ->> 'epTitle') <= 200
  and public.cloud_int_in(p -> 'pos', 0, 9223372036854775807)
  and public.cloud_int_in(p -> 'dur', 0, 9223372036854775807)
  and public.cloud_int_in(p -> 't', 0, 9223372036854775807)
  and jsonb_typeof(p -> 'done') = 'boolean'
  and jsonb_typeof(p -> 'videoId') = 'string'
  and char_length(p ->> 'videoId') <= 200
  and public.cloud_int_in(p -> 'entryUpdatedAt', 0, 9223372036854775807)
  and public.cloud_optional_nonneg_int(p, 'completedAt');
$$;

create or replace function public.cloud_valid_preference(key text, value jsonb)
returns boolean
language plpgsql
immutable
as $$
declare
  v text;
begin
  if key not in (
    'autonext', 'autopreview', 'audio', 'sub', 'subsize', 'substyle',
    'gameid', 'parental', 'displang', 'adtitles', 'adofftitles'
  ) then
    return false;
  end if;
  if value is null or jsonb_typeof(value) <> 'string' then
    return false;
  end if;
  v := value #>> '{}';
  if key in ('adtitles', 'adofftitles') then
    return char_length(v) <= 8192;
  end if;
  if char_length(v) > 64 then
    return false;
  end if;
  return case
    when key in ('autonext', 'autopreview') then v in ('true', 'false')
    when key in ('audio', 'displang') then v in ('pt', 'en', 'es')
    when key = 'sub' then v in ('pt', 'en', 'es', 'off')
    when key = 'subsize' then v in ('small', 'medium', 'large')
    when key = 'substyle' then v in ('default', 'box', 'yellow')
    when key = 'gameid' then char_length(v) <= 20
    when key = 'parental' then v in ('free', '10', '12', '14', '16', '18')
    else false
  end;
end;
$$;

create or replace function public.cloud_validate_payload(
  p_kind text,
  p_key text,
  p_deleted boolean,
  p_payload jsonb
)
returns boolean
language plpgsql
immutable
as $$
begin
  if p_kind is null or p_key is null or p_deleted is null then
    return false;
  end if;
  if p_deleted then
    -- tombstone não carrega payload (nem objeto, nem null JSON)
    return coalesce(p_payload is null or p_payload = 'null'::jsonb, false);
  end if;
  if p_payload is null or jsonb_typeof(p_payload) <> 'object' then
    return false;
  end if;

  if p_kind = 'PROFILE' then
    return public.cloud_keys_ok(p_payload, array['name'], array['name'])
      and jsonb_typeof(p_payload -> 'name') = 'string'
      and char_length(p_payload ->> 'name') between 1 and 20;

  elsif p_kind = 'HISTORY' then
    return public.cloud_valid_history_payload(p_payload);

  elsif p_kind in ('SAVED', 'TRAILER') then
    return public.cloud_valid_saved_payload(p_payload);

  elsif p_kind = 'RATING' then
    return public.cloud_keys_ok(p_payload, array['value', 'title'], array['value', 'title'])
      and coalesce(
        case
          when public.cloud_is_int(p_payload -> 'value')
            then (p_payload ->> 'value')::bigint in (-1, 1, 2)
          else false
        end,
        false
      )
      and public.cloud_valid_title_shape(p_payload -> 'title')
      and public.cloud_valid_title_fields(p_payload -> 'title');

  elsif p_kind = 'PREFERENCE' then
    return public.cloud_keys_ok(p_payload, array['value'], array['value'])
      and public.cloud_valid_preference(p_key, p_payload -> 'value');
  end if;

  return false;
end;
$$;

create or replace function public.cloud_validate_item(
  p_kind text,
  p_profile_id text,
  p_doc_id text,
  p_key text,
  p_deleted boolean,
  p_payload jsonb
)
returns boolean
language sql
immutable
as $$
  select coalesce(
    public.cloud_is_uuid(p_profile_id)
    and p_kind in ('PROFILE', 'HISTORY', 'SAVED', 'RATING', 'TRAILER', 'PREFERENCE')
    and p_doc_id is not null
    and p_key is not null
    and char_length(p_key) between 1 and 300
    and (
      (p_kind = 'PROFILE' and p_doc_id = p_profile_id and p_key = p_profile_id)
      or (
        p_kind = 'PREFERENCE'
        and p_doc_id = p_key
        and p_key in (
          'autonext', 'autopreview', 'audio', 'sub', 'subsize', 'substyle',
          'gameid', 'parental', 'displang', 'adtitles', 'adofftitles'
        )
      )
      or (
        p_kind in ('HISTORY', 'SAVED', 'RATING', 'TRAILER')
        and p_doc_id = encode(sha256(convert_to(p_key, 'UTF8')), 'hex')
      )
    )
    and public.cloud_validate_payload(p_kind, p_key, p_deleted, p_payload),
    false
  );
$$;

-- ---------------------------------------------------------------- tabelas

create table if not exists public.cloud_accounts (
  user_id uuid primary key references auth.users(id) on delete cascade,
  schema_version integer not null default 1 check (schema_version = 1),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create table if not exists public.cloud_items (
  user_id uuid not null references auth.users(id) on delete cascade,
  profile_id text not null check (public.cloud_is_uuid(profile_id)),
  kind text not null check (kind in ('PROFILE', 'HISTORY', 'SAVED', 'RATING', 'TRAILER', 'PREFERENCE')),
  doc_id text not null,
  key text not null check (char_length(key) between 1 and 300),
  schema_version integer not null default 1 check (schema_version >= 1),
  deleted boolean not null,
  payload jsonb,
  updated_at bigint not null check (updated_at > 0),
  primary key (user_id, profile_id, kind, doc_id)
);

create index if not exists cloud_items_profile_kind_idx
  on public.cloud_items (user_id, profile_id, kind);

create table if not exists public.cloud_devices (
  user_id uuid not null references auth.users(id) on delete cascade,
  device_id text not null check (char_length(device_id) between 1 and 200),
  label text not null check (char_length(label) between 1 and 60),
  platform text not null check (platform in ('phone', 'tv')),
  schema_version integer not null default 1 check (schema_version = 1),
  created_at bigint not null check (created_at > 0),
  updated_at bigint not null check (updated_at > 0),
  revoked boolean not null default false,
  primary key (user_id, device_id)
);

-- ---------------------------------------------------------------- triggers

create or replace function public.cloud_items_before_write()
returns trigger
language plpgsql
security definer
set search_path = public, pg_temp
as $$
declare
  v_now bigint := public.cloud_now_ms();
begin
  if tg_op = 'UPDATE' then
    if new.user_id <> old.user_id
      or new.profile_id <> old.profile_id
      or new.kind <> old.kind
      or new.doc_id <> old.doc_id
      or new.key <> old.key
      or new.schema_version <> old.schema_version then
      raise exception using errcode = 'P0001', message = 'cloud_immutable';
    end if;
    new.updated_at := greatest(v_now, old.updated_at + 1);
  else
    new.updated_at := v_now;
  end if;

  if new.schema_version <> 1 then
    raise exception using errcode = 'P0001', message = 'remote_schema';
  end if;
  if not public.cloud_validate_item(
    new.kind, new.profile_id, new.doc_id, new.key, new.deleted, new.payload
  ) then
    raise exception using errcode = 'P0001', message = 'invalid_data';
  end if;
  return new;
end;
$$;

drop trigger if exists cloud_items_before_write_trg on public.cloud_items;
create trigger cloud_items_before_write_trg
  before insert or update on public.cloud_items
  for each row execute function public.cloud_items_before_write();

create or replace function public.cloud_handle_new_user()
returns trigger
language plpgsql
security definer
set search_path = public, pg_temp
as $$
begin
  insert into public.cloud_accounts (user_id)
  values (new.id)
  on conflict (user_id) do nothing;
  return new;
end;
$$;

drop trigger if exists netcine_cloud_account_created on auth.users;
create trigger netcine_cloud_account_created
  after insert on auth.users
  for each row execute function public.cloud_handle_new_user();

-- Contas já existentes antes da migração também ganham o registro de conta.
insert into public.cloud_accounts (user_id)
select u.id from auth.users u
on conflict (user_id) do nothing;

create or replace function public.cloud_item_json(r public.cloud_items)
returns jsonb
language sql
stable
as $$
  select jsonb_build_object(
    'profile_id', r.profile_id,
    'kind', r.kind,
    'doc_id', r.doc_id,
    'key', r.key,
    'schema_version', r.schema_version,
    'deleted', r.deleted,
    'payload', r.payload,
    'updated_at', r.updated_at
  );
$$;

create or replace function public.cloud_device_json(r public.cloud_devices)
returns jsonb
language sql
stable
as $$
  select jsonb_build_object(
    'device_id', r.device_id,
    'label', r.label,
    'platform', r.platform,
    'schema_version', r.schema_version,
    'created_at', r.created_at,
    'updated_at', r.updated_at,
    'revoked', r.revoked
  );
$$;

-- ---------------------------------------------------------------- RLS

alter table public.cloud_accounts enable row level security;
alter table public.cloud_items enable row level security;
alter table public.cloud_devices enable row level security;

drop policy if exists cloud_accounts_select_own on public.cloud_accounts;
create policy cloud_accounts_select_own on public.cloud_accounts
  for select to authenticated
  using (user_id = (select auth.uid()) and (select public.cloud_is_verified()));

drop policy if exists cloud_items_select_own on public.cloud_items;
create policy cloud_items_select_own on public.cloud_items
  for select to authenticated
  using (user_id = (select auth.uid()) and (select public.cloud_is_verified()));

drop policy if exists cloud_devices_select_own on public.cloud_devices;
create policy cloud_devices_select_own on public.cloud_devices
  for select to authenticated
  using (user_id = (select auth.uid()) and (select public.cloud_is_verified()));

-- Nenhuma escrita direta: somente leitura via PostgREST e mutações via RPC.
revoke all on table public.cloud_accounts from public, anon, authenticated;
revoke all on table public.cloud_items from public, anon, authenticated;
revoke all on table public.cloud_devices from public, anon, authenticated;
grant select on table public.cloud_accounts to authenticated;
grant select on table public.cloud_items to authenticated;
grant select on table public.cloud_devices to authenticated;

-- Acesso administrativo (testes/CI); o app usa apenas a chave anon + JWT do usuário.
do $$
begin
  if exists (select 1 from pg_roles where rolname = 'service_role') then
    execute 'grant all on table public.cloud_accounts, public.cloud_items, public.cloud_devices to service_role';
  end if;
end;
$$;

-- ---------------------------------------------------------------- RPC: push CAS

create or replace function public.cloud_push_changes(
  p_profile_id text,
  p_changes jsonb
)
returns jsonb
language plpgsql
security definer
set search_path = public, pg_temp
as $$
declare
  v_uid uuid := auth.uid();
  v_profile public.cloud_items%rowtype;
  v_profile_found boolean := false;
  v_block_items boolean := false;
  v_changes jsonb := p_changes;
  v_count integer;
  v_i integer;
  v_ch jsonb;
  v_kind text;
  v_doc_id text;
  v_key text;
  v_deleted boolean;
  v_payload jsonb;
  v_base bigint;
  v_seen text[] := '{}';
  v_ref text;
  v_cur public.cloud_items%rowtype;
  v_cur_found boolean;
  v_conflicts jsonb := '[]'::jsonb;
  v_has_conflict boolean := false;
  v_applied jsonb := '[]'::jsonb;
  v_out public.cloud_items%rowtype;
begin
  if v_uid is null or not public.cloud_is_verified() then
    raise exception using errcode = '42501', message = 'permission_denied';
  end if;
  if p_profile_id is null or not public.cloud_is_uuid(p_profile_id) then
    raise exception using errcode = 'P0001', message = 'invalid_profile';
  end if;
  if p_changes is null or jsonb_typeof(p_changes) <> 'array' then
    raise exception using errcode = 'P0001', message = 'invalid_data';
  end if;
  v_count := jsonb_array_length(p_changes);
  if v_count = 0 then
    return jsonb_build_object('applied', '[]'::jsonb, 'conflicts', '[]'::jsonb);
  end if;
  if v_count > 80 then
    raise exception using errcode = 'P0001', message = 'invalid_data';
  end if;

  -- Serializa mutações da conta (push/dispositivos/exclusão).
  perform pg_advisory_xact_lock(hashtextextended(v_uid::text, 0));

  select * into v_profile
  from public.cloud_items
  where user_id = v_uid and profile_id = p_profile_id
    and kind = 'PROFILE' and doc_id = p_profile_id
  for update;
  v_profile_found := found;
  if v_profile_found and v_profile.schema_version <> 1 then
    raise exception using errcode = 'P0001', message = 'remote_schema';
  end if;
  v_block_items := v_profile_found and v_profile.deleted;

  -- 1) Valida tudo e confere versões-base antes de qualquer escrita.
  for v_i in 0 .. v_count - 1 loop
    v_ch := v_changes -> v_i;
    if not public.cloud_keys_ok(
      v_ch,
      array['kind', 'doc_id', 'key', 'base_version', 'schema_version', 'deleted', 'payload'],
      array['kind', 'doc_id', 'key', 'base_version', 'schema_version', 'deleted', 'payload']
    ) then
      raise exception using errcode = 'P0001', message = 'invalid_data';
    end if;
    if jsonb_typeof(v_ch -> 'kind') <> 'string'
      or jsonb_typeof(v_ch -> 'doc_id') <> 'string'
      or jsonb_typeof(v_ch -> 'key') <> 'string'
      or jsonb_typeof(v_ch -> 'deleted') <> 'boolean'
      or not public.cloud_int_in(v_ch -> 'base_version', 0, 9223372036854775807)
      or not public.cloud_int_in(v_ch -> 'schema_version', 1, 1) then
      raise exception using errcode = 'P0001', message = 'invalid_data';
    end if;

    v_kind := v_ch ->> 'kind';
    v_doc_id := v_ch ->> 'doc_id';
    v_key := v_ch ->> 'key';
    v_deleted := (v_ch ->> 'deleted')::boolean;
    v_payload := v_ch -> 'payload';
    v_base := (v_ch ->> 'base_version')::bigint;

    if not public.cloud_validate_item(
      v_kind, p_profile_id, v_doc_id, v_key, v_deleted, v_payload
    ) then
      raise exception using errcode = 'P0001', message = 'invalid_data';
    end if;

    v_ref := v_kind || '|' || v_doc_id;
    if v_ref = any(v_seen) then
      raise exception using errcode = 'P0001', message = 'invalid_data';
    end if;
    v_seen := array_append(v_seen, v_ref);

    if v_kind <> 'PROFILE' and v_block_items then
      -- Perfil remoto excluído: itens ficam como estão (não são gravados).
      continue;
    end if;

    select * into v_cur
    from public.cloud_items
    where user_id = v_uid and profile_id = p_profile_id
      and kind = v_kind and doc_id = v_doc_id
    for update;
    v_cur_found := found;

    if (case when v_cur_found then v_cur.updated_at else 0 end) <> v_base
      or (v_cur_found and v_cur.schema_version <> 1) then
      v_has_conflict := true;
      v_conflicts := v_conflicts || jsonb_build_array(
        jsonb_build_object(
          'kind', v_kind,
          'doc_id', v_doc_id,
          'key', v_key,
          'current', case when v_cur_found then public.cloud_item_json(v_cur) else null end
        )
      );
    end if;
  end loop;

  if v_has_conflict then
    -- Nada é gravado quando qualquer documento divergiu: o cliente reapliza o lote.
    return jsonb_build_object('applied', '[]'::jsonb, 'conflicts', v_conflicts);
  end if;

  -- 2) Todas as leituras/validações terminaram; grava o lote atomicamente.
  for v_i in 0 .. v_count - 1 loop
    v_ch := v_changes -> v_i;
    v_kind := v_ch ->> 'kind';
    if v_kind <> 'PROFILE' and v_block_items then
      continue;
    end if;
    v_doc_id := v_ch ->> 'doc_id';
    v_key := v_ch ->> 'key';
    v_deleted := (v_ch ->> 'deleted')::boolean;
    v_payload := v_ch -> 'payload';

    insert into public.cloud_items (
      user_id, profile_id, kind, doc_id, key, schema_version, deleted, payload, updated_at
    ) values (
      v_uid, p_profile_id, v_kind, v_doc_id, v_key, 1, v_deleted,
      case when v_deleted then null else v_payload end,
      0
    )
    on conflict (user_id, profile_id, kind, doc_id) do update
      set deleted = excluded.deleted,
          payload = excluded.payload
    returning * into v_out;

    v_applied := v_applied || jsonb_build_array(public.cloud_item_json(v_out));
  end loop;

  return jsonb_build_object('applied', v_applied, 'conflicts', '[]'::jsonb);
end;
$$;

-- ---------------------------------------------------------------- RPC: estado de push

-- Lê apenas o perfil e os documentos citados no lote (até 200 refs), em vez de
-- baixar o perfil inteiro a cada push. O gateway ainda relê se a RPC de escrita
-- devolver conflito de versão; a atomicidade fica em cloud_push_changes.
create or replace function public.cloud_push_state(
  p_profile_id text,
  p_refs jsonb
)
returns jsonb
language plpgsql
security definer
set search_path = public, pg_temp
as $$
declare
  v_uid uuid := auth.uid();
  v_profile jsonb := null;
  v_items jsonb := '[]'::jsonb;
  v_ref public.cloud_items%rowtype;
  v_count integer;
  v_i integer;
  v_ref_json jsonb;
  v_kind text;
  v_doc_id text;
begin
  if v_uid is null or not public.cloud_is_verified() then
    raise exception using errcode = '42501', message = 'permission_denied';
  end if;
  if p_profile_id is null or not public.cloud_is_uuid(p_profile_id) then
    raise exception using errcode = 'P0001', message = 'invalid_profile';
  end if;
  if p_refs is null or jsonb_typeof(p_refs) <> 'array' then
    raise exception using errcode = 'P0001', message = 'invalid_data';
  end if;
  v_count := jsonb_array_length(p_refs);
  if v_count > 200 then
    raise exception using errcode = 'P0001', message = 'invalid_data';
  end if;

  -- Perfil (qualquer que seja o doc_id, para o cliente detectar formato inválido).
  select * into v_ref
  from public.cloud_items
  where user_id = v_uid and profile_id = p_profile_id and kind = 'PROFILE'
  order by doc_id asc
  limit 1;
  if found then
    v_profile := public.cloud_item_json(v_ref);
  end if;

  for v_i in 0 .. v_count - 1 loop
    v_ref_json := p_refs -> v_i;
    if not public.cloud_keys_ok(v_ref_json, array['kind', 'doc_id'], array['kind', 'doc_id'])
      or jsonb_typeof(v_ref_json -> 'kind') <> 'string'
      or jsonb_typeof(v_ref_json -> 'doc_id') <> 'string' then
      raise exception using errcode = 'P0001', message = 'invalid_data';
    end if;
    v_kind := v_ref_json ->> 'kind';
    v_doc_id := v_ref_json ->> 'doc_id';
    if v_kind not in ('PROFILE', 'HISTORY', 'SAVED', 'RATING', 'TRAILER', 'PREFERENCE')
      or char_length(v_doc_id) not between 1 and 300 then
      raise exception using errcode = 'P0001', message = 'invalid_data';
    end if;
    if v_kind = 'PROFILE' then
      if v_doc_id <> p_profile_id then
        raise exception using errcode = 'P0001', message = 'invalid_data';
      end if;
      continue;
    end if;
    select * into v_ref
    from public.cloud_items
    where user_id = v_uid and profile_id = p_profile_id
      and kind = v_kind and doc_id = v_doc_id;
    if found then
      v_items := v_items || jsonb_build_array(public.cloud_item_json(v_ref));
    end if;
  end loop;

  return jsonb_build_object('profile', v_profile, 'items', v_items);
end;
$$;

-- ---------------------------------------------------------------- RPC: dispositivos

create or replace function public.cloud_upsert_device(
  p_device_id text,
  p_label text,
  p_platform text
)
returns jsonb
language plpgsql
security definer
set search_path = public, pg_temp
as $$
declare
  v_uid uuid := auth.uid();
  v_now bigint := public.cloud_now_ms();
  v_out public.cloud_devices%rowtype;
begin
  if v_uid is null or not public.cloud_is_verified() then
    raise exception using errcode = '42501', message = 'permission_denied';
  end if;
  if p_device_id is null or char_length(p_device_id) not between 1 and 200 then
    raise exception using errcode = 'P0001', message = 'invalid_device';
  end if;
  if p_label is null or char_length(p_label) not between 1 and 60 then
    raise exception using errcode = 'P0001', message = 'invalid_device';
  end if;
  if p_platform is null or p_platform not in ('phone', 'tv') then
    raise exception using errcode = 'P0001', message = 'invalid_device';
  end if;

  perform pg_advisory_xact_lock(hashtextextended(v_uid::text, 0));

  insert into public.cloud_devices as d (
    user_id, device_id, label, platform, schema_version, created_at, updated_at, revoked
  ) values (
    v_uid, p_device_id, p_label, p_platform, 1, v_now, v_now, false
  )
  on conflict (user_id, device_id) do update
    set label = excluded.label,
        platform = excluded.platform,
        updated_at = greatest(v_now, d.updated_at + 1)
  returning * into v_out;

  return public.cloud_device_json(v_out);
end;
$$;

create or replace function public.cloud_revoke_device(p_device_id text)
returns void
language plpgsql
security definer
set search_path = public, pg_temp
as $$
declare
  v_uid uuid := auth.uid();
  v_now bigint := public.cloud_now_ms();
begin
  if v_uid is null or not public.cloud_is_verified() then
    raise exception using errcode = '42501', message = 'permission_denied';
  end if;
  if p_device_id is null or char_length(p_device_id) not between 1 and 200 then
    raise exception using errcode = 'P0001', message = 'invalid_device';
  end if;
  perform pg_advisory_xact_lock(hashtextextended(v_uid::text, 0));
  update public.cloud_devices
  set revoked = true,
      updated_at = greatest(v_now, updated_at + 1)
  where user_id = v_uid and device_id = p_device_id;
end;
$$;

create or replace function public.cloud_remove_device(p_device_id text)
returns void
language plpgsql
security definer
set search_path = public, pg_temp
as $$
declare
  v_uid uuid := auth.uid();
begin
  if v_uid is null or not public.cloud_is_verified() then
    raise exception using errcode = '42501', message = 'permission_denied';
  end if;
  if p_device_id is null or char_length(p_device_id) not between 1 and 200 then
    raise exception using errcode = 'P0001', message = 'invalid_device';
  end if;
  perform pg_advisory_xact_lock(hashtextextended(v_uid::text, 0));
  delete from public.cloud_devices
  where user_id = v_uid and device_id = p_device_id;
end;
$$;

-- ---------------------------------------------------------------- RPC: exclusão de conta

create or replace function public.cloud_delete_account_data()
returns void
language plpgsql
security definer
set search_path = public, pg_temp
as $$
declare
  v_uid uuid := auth.uid();
begin
  if v_uid is null or not public.cloud_is_verified() then
    raise exception using errcode = '42501', message = 'permission_denied';
  end if;
  perform pg_advisory_xact_lock(hashtextextended(v_uid::text, 0));
  delete from public.cloud_items where user_id = v_uid;
  delete from public.cloud_devices where user_id = v_uid;
  delete from public.cloud_accounts where user_id = v_uid;
end;
$$;

create or replace function public.cloud_delete_account()
returns void
language plpgsql
security definer
set search_path = public, pg_temp
as $$
declare
  v_uid uuid := auth.uid();
begin
  if v_uid is null or not public.cloud_is_verified() then
    raise exception using errcode = '42501', message = 'permission_denied';
  end if;
  perform pg_advisory_xact_lock(hashtextextended(v_uid::text, 0));
  delete from public.cloud_items where user_id = v_uid;
  delete from public.cloud_devices where user_id = v_uid;
  delete from public.cloud_accounts where user_id = v_uid;
  delete from auth.users where id = v_uid;
end;
$$;

-- ---------------------------------------------------------------- permissões de execução

-- Nada é acessível por padrão; só as RPCs públicas e a checagem usada pela RLS
-- ficam disponíveis ao role authenticated. service_role é usado apenas pelos
-- testes/administração (nunca embarcado no app).
revoke all on function public.cloud_now_ms() from public, anon, authenticated;
revoke all on function public.cloud_is_verified() from public, anon;
revoke all on function public.cloud_is_uuid(text) from public, anon, authenticated;
revoke all on function public.cloud_is_int(jsonb) from public, anon, authenticated;
revoke all on function public.cloud_int_in(jsonb, numeric, numeric) from public, anon, authenticated;
revoke all on function public.cloud_keys_ok(jsonb, text[], text[]) from public, anon, authenticated;
revoke all on function public.cloud_optional_url(jsonb, text) from public, anon, authenticated;
revoke all on function public.cloud_optional_short(jsonb, text) from public, anon, authenticated;
revoke all on function public.cloud_optional_nonneg_int(jsonb, text) from public, anon, authenticated;
revoke all on function public.cloud_valid_genres(jsonb) from public, anon, authenticated;
revoke all on function public.cloud_valid_title_shape(jsonb) from public, anon, authenticated;
revoke all on function public.cloud_valid_title_fields(jsonb) from public, anon, authenticated;
revoke all on function public.cloud_valid_saved_payload(jsonb) from public, anon, authenticated;
revoke all on function public.cloud_valid_history_payload(jsonb) from public, anon, authenticated;
revoke all on function public.cloud_valid_preference(text, jsonb) from public, anon, authenticated;
revoke all on function public.cloud_validate_payload(text, text, boolean, jsonb) from public, anon, authenticated;
revoke all on function public.cloud_validate_item(text, text, text, text, boolean, jsonb) from public, anon, authenticated;
revoke all on function public.cloud_items_before_write() from public, anon, authenticated;
revoke all on function public.cloud_handle_new_user() from public, anon, authenticated;
revoke all on function public.cloud_item_json(public.cloud_items) from public, anon, authenticated;
revoke all on function public.cloud_device_json(public.cloud_devices) from public, anon, authenticated;

-- A RLS chama cloud_is_verified(); o role authenticated precisa de EXECUTE nela.
grant execute on function public.cloud_is_verified() to authenticated;

revoke all on function public.cloud_push_changes(text, jsonb) from public, anon;
grant execute on function public.cloud_push_changes(text, jsonb) to authenticated;

revoke all on function public.cloud_push_state(text, jsonb) from public, anon;
grant execute on function public.cloud_push_state(text, jsonb) to authenticated;

revoke all on function public.cloud_upsert_device(text, text, text) from public, anon;
grant execute on function public.cloud_upsert_device(text, text, text) to authenticated;

revoke all on function public.cloud_revoke_device(text) from public, anon;
grant execute on function public.cloud_revoke_device(text) to authenticated;

revoke all on function public.cloud_remove_device(text) from public, anon;
grant execute on function public.cloud_remove_device(text) to authenticated;

revoke all on function public.cloud_delete_account_data() from public, anon;
grant execute on function public.cloud_delete_account_data() to authenticated;

revoke all on function public.cloud_delete_account() from public, anon;
grant execute on function public.cloud_delete_account() to authenticated;
