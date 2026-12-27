-- Netcine — detalhes do dispositivo e localização aproximada no aviso de novo login.
--
-- O app novo envia o User-Agent:
--   Netcine/<versão> (Android Phone|TV; <id da instalação>; name=<b64url>; model=<b64url>)
-- onde `name` é o nome configurado nas configurações do aparelho e `model` é o
-- modelo real (fabricante + Build.MODEL), ambos em UTF-8 + base64url sem padding.
-- O formato antigo (sem `name`/`model`) continua aceito para não quebrar versões já
-- instaladas; nesse caso os campos ficam nulos e o e-mail mostra o tipo de dispositivo
-- e "Não informado" no modelo.
--
-- `ip` é copiado de auth.sessions apenas para a Edge Function resolver a localização
-- aproximada (cidade/UF/país e fuso) no momento do envio e é apagado em seguida.
-- Nenhuma coluna guarda e-mail, token ou conteúdo de sessão; RLS continua ligada e
-- somente o gatilho (security definer) grava e o service_role lê/atualiza.

alter table public.cloud_login_alerts
  add column if not exists device_name text,
  add column if not exists device_model text,
  add column if not exists ip inet;

do $$
begin
  if not exists (
    select 1 from pg_constraint
    where conrelid = 'public.cloud_login_alerts'::regclass
      and conname = 'cloud_login_alerts_device_name_len'
  ) then
    alter table public.cloud_login_alerts
      add constraint cloud_login_alerts_device_name_len
      check (device_name is null or char_length(device_name) <= 80);
  end if;

  if not exists (
    select 1 from pg_constraint
    where conrelid = 'public.cloud_login_alerts'::regclass
      and conname = 'cloud_login_alerts_device_model_len'
  ) then
    alter table public.cloud_login_alerts
      add constraint cloud_login_alerts_device_model_len
      check (device_model is null or char_length(device_model) <= 80);
  end if;
end;
$$;

-- Decodifica base64url (sem padding) em UTF-8. Entrada inválida vira null em vez de
-- derrubar a criação da sessão no Auth.
create or replace function public.cloud_login_b64url_decode(raw text)
returns text
language plpgsql
immutable
set search_path = public, pg_temp
as $$
declare
  v_b64 text;
begin
  if raw is null or raw = '' then
    return null;
  end if;
  v_b64 := translate(raw, '-_', '+/');
  v_b64 := v_b64 || repeat('=', (4 - (char_length(v_b64) % 4)) % 4);
  begin
    return convert_from(decode(v_b64, 'base64'), 'UTF8');
  exception when others then
    return null;
  end;
end;
$$;

-- Normaliza texto livre para até 80 caracteres, sem controles e sem quebras de linha.
create or replace function public.cloud_login_clean_label(raw text)
returns text
language sql
immutable
set search_path = public, pg_temp
as $$
  select nullif(
    left(
      btrim(
        regexp_replace(
          regexp_replace(coalesce(raw, ''), '[[:cntrl:]]', ' ', 'g'),
          '[[:space:]]+', ' ', 'g'
        )
      ),
      80
    ),
    ''
  );
$$;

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
  v_name text;
  v_model text;
  v_ip_text text;
  v_ip inet;
  v_known boolean;
  v_any boolean;
begin
  if tg_op = 'UPDATE' and new.user_agent is not distinct from old.user_agent then
    return new;
  end if;

  v_match := regexp_match(
    coalesce(new.user_agent, ''),
    '^Netcine/([A-Za-z0-9._+-]{1,32}) \(Android (Phone|TV); ([A-Za-z0-9-]{1,64})(?:; name=([A-Za-z0-9_-]{0,512}); model=([A-Za-z0-9_-]{0,512}))?\)$'
  );
  if v_match is null then
    -- User-Agent ausente ou fora do formato do app: não é um login do Netcine.
    return new;
  end if;

  v_version := v_match[1];
  v_platform := case v_match[2] when 'TV' then 'tv' else 'phone' end;
  v_device := v_platform || ':' || v_match[3];
  if v_match[4] is not null then
    v_name := public.cloud_login_clean_label(public.cloud_login_b64url_decode(v_match[4]));
  end if;
  if v_match[5] is not null then
    v_model := public.cloud_login_clean_label(public.cloud_login_b64url_decode(v_match[5]));
  end if;

  v_ip_text := nullif(btrim(coalesce(to_jsonb(new)->>'ip', '')), '');
  if v_ip_text is not null then
    begin
      v_ip := v_ip_text::inet;
    exception when others then
      v_ip := null;
    end;
  end if;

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
    user_id, session_id, device_key, platform, app_version,
    device_name, device_model, ip
  ) values (
    new.user_id, new.id, v_device, v_platform, v_version,
    v_name, v_model, v_ip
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

alter table public.cloud_login_alerts enable row level security;
revoke all on table public.cloud_login_devices from public, anon, authenticated;
revoke all on table public.cloud_login_alerts from public, anon, authenticated;

revoke all on function public.cloud_login_b64url_decode(text) from public, anon, authenticated;
revoke all on function public.cloud_login_clean_label(text) from public, anon, authenticated;
revoke all on function public.cloud_login_alert_on_session() from public, anon, authenticated;

do $$
begin
  if exists (select 1 from pg_roles where rolname = 'service_role') then
    execute 'grant all on table public.cloud_login_devices, public.cloud_login_alerts to service_role';
    execute 'grant usage, select on sequence public.cloud_login_alerts_id_seq to service_role';
  end if;
end;
$$;
