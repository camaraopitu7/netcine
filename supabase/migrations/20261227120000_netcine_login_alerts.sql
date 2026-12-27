-- Netcine — aviso de login em dispositivo desconhecido (fila + gatilho em auth.sessions).
--
-- Regras:
--  - O app envia no header User-Agent das chamadas de Auth:
--      Netcine/<versão> (Android Phone|TV; <id aleatório da instalação>)
--    O gatilho só considera sessões com esse formato; qualquer outro User-Agent
--    (web, scripts, testes administrativos) é ignorado.
--  - A primeira sessão/dispositivo da conta é apenas registrada como conhecida
--    (cadastro/primeiro login) e nunca gera aviso.
--  - Login em dispositivo já conhecido atualiza `last_seen_at` e não gera aviso.
--  - Login em dispositivo novo registra o dispositivo e enfileira exatamente um
--    aviso em `cloud_login_alerts` para envio assíncrono (Edge Function + Resend).
--  - Nenhuma coluna guarda e-mail, IP, token ou conteúdo de sessão: só o id do
--    usuário, o id opaco da instalação, plataforma e versão do app.
--  - RLS ligada sem policies e privilégios revogados de anon/authenticated: apenas
--    o gatilho (security definer) grava e o service_role/Edge Function lê e atualiza.

-- ---------------------------------------------------------------- tabelas

create table if not exists public.cloud_login_devices (
  user_id uuid not null references auth.users(id) on delete cascade,
  device_key text not null check (char_length(device_key) between 3 and 96),
  platform text not null check (platform in ('phone', 'tv')),
  app_version text not null check (char_length(app_version) between 1 and 32),
  first_seen_at timestamptz not null default now(),
  last_seen_at timestamptz not null default now(),
  primary key (user_id, device_key)
);

create table if not exists public.cloud_login_alerts (
  id bigint generated always as identity primary key,
  user_id uuid not null references auth.users(id) on delete cascade,
  session_id uuid,
  device_key text not null check (char_length(device_key) between 3 and 96),
  platform text not null check (platform in ('phone', 'tv')),
  app_version text not null check (char_length(app_version) between 1 and 32),
  created_at timestamptz not null default now(),
  status text not null default 'pending' check (status in ('pending', 'sending', 'sent', 'failed', 'skipped')),
  attempts integer not null default 0 check (attempts >= 0),
  last_error text check (last_error is null or char_length(last_error) <= 300),
  sent_at timestamptz,
  unique (user_id, session_id)
);

create index if not exists cloud_login_alerts_pending_idx
  on public.cloud_login_alerts (created_at)
  where status = 'pending';

create index if not exists cloud_login_alerts_user_idx
  on public.cloud_login_alerts (user_id, created_at desc);

-- ---------------------------------------------------------------- gatilho

create or replace function public.cloud_login_alert_on_session()
returns trigger
language plpgsql
security definer
set search_path = public, pg_temp
as $$
declare
  v_match text[];
  v_version text;
  v_platform text;
  v_device text;
  v_known boolean;
  v_any boolean;
begin
  if tg_op = 'UPDATE' and new.user_agent is not distinct from old.user_agent then
    return new;
  end if;

  v_match := regexp_match(
    coalesce(new.user_agent, ''),
    '^Netcine/([A-Za-z0-9._+-]{1,32}) \(Android (Phone|TV); ([A-Za-z0-9-]{1,64})\)$'
  );
  if v_match is null then
    -- User-Agent ausente ou fora do formato do app: não é um login do Netcine.
    return new;
  end if;

  v_version := v_match[1];
  v_platform := case v_match[2] when 'TV' then 'tv' else 'phone' end;
  v_device := v_platform || ':' || v_match[3];

  -- Serializa sessões simultâneas do mesmo usuário para não duplicar aviso.
  perform pg_advisory_xact_lock(hashtextextended(new.user_id::text, 0));

  select exists (
    select 1 from public.cloud_login_devices d where d.user_id = new.user_id
  ) into v_any;

  select exists (
    select 1 from public.cloud_login_devices d
    where d.user_id = new.user_id and d.device_key = v_device
  ) into v_known;

  if not v_any then
    -- Primeira sessão/dispositivo da conta (cadastro): só registra, sem aviso.
    insert into public.cloud_login_devices (
      user_id, device_key, platform, app_version, first_seen_at, last_seen_at
    ) values (
      new.user_id, v_device, v_platform, v_version, coalesce(new.created_at, now()), now()
    )
    on conflict (user_id, device_key) do update
      set last_seen_at = greatest(public.cloud_login_devices.last_seen_at, now());
    return new;
  end if;

  if v_known then
    update public.cloud_login_devices
    set last_seen_at = greatest(last_seen_at, now()),
        platform = v_platform
    where user_id = new.user_id and device_key = v_device;
    return new;
  end if;

  insert into public.cloud_login_devices (
    user_id, device_key, platform, app_version, first_seen_at, last_seen_at
  ) values (
    new.user_id, v_device, v_platform, v_version, now(), now()
  )
  on conflict (user_id, device_key) do nothing;

  insert into public.cloud_login_alerts (
    user_id, session_id, device_key, platform, app_version
  ) values (
    new.user_id, new.id, v_device, v_platform, v_version
  )
  on conflict (user_id, session_id) do nothing;

  return new;
end;
$$;

drop trigger if exists netcine_cloud_login_alert on auth.sessions;
create trigger netcine_cloud_login_alert
  after insert or update of user_agent on auth.sessions
  for each row execute function public.cloud_login_alert_on_session();

-- ---------------------------------------------------------------- permissões

alter table public.cloud_login_devices enable row level security;
alter table public.cloud_login_alerts enable row level security;

-- Sem policies: anon/authenticated não leem nem escrevem diretamente.
revoke all on table public.cloud_login_devices from public, anon, authenticated;
revoke all on table public.cloud_login_alerts from public, anon, authenticated;

revoke all on function public.cloud_login_alert_on_session() from public, anon, authenticated;

do $$
begin
  if exists (select 1 from pg_roles where rolname = 'service_role') then
    execute 'grant all on table public.cloud_login_devices, public.cloud_login_alerts to service_role';
    execute 'grant usage, select on sequence public.cloud_login_alerts_id_seq to service_role';
  end if;
end;
$$;
