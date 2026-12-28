-- Netcine — endurecimento de segurança (auditoria 2026-12-27).
--
-- 1. `cloud_optional_url` passa a exigir esquema http(s) (ou string vazia) em
--    `poster`/`background`, impedindo javascript:/data:/file: vindos de outro
--    aparelho. `releaseInfo` (ano/data) passa a usar `cloud_optional_text`.
-- 2. O gatilho de aviso de novo login não ignora mais User-Agents fora do padrão
--    do app: qualquer sessão criada por outro cliente (web, script) entra como
--    dispositivo "other" (hash do User-Agent, sem reter IP) e gera aviso na
--    primeira vez, fechando o bypass do alerta de login.
-- 3. `cloud_account_lookup` usa SHA-256 (em vez de MD5) no bucket por e-mail.

-- ---------------------------------------------------------------- 1. URLs e payloads

create or replace function public.cloud_optional_url(p jsonb, field text)
returns boolean
language sql
immutable
set search_path = public, pg_temp
as $$
  select coalesce(
    not (p ? field)
    or p -> field = 'null'::jsonb
    or (
      jsonb_typeof(p -> field) = 'string'
      and char_length(p ->> field) <= 800
      and (
        p ->> field = ''
        or (p ->> field) ~* '^https?://[^[:space:]"<>\\]+$'
      )
    ),
    false
  );
$$;

create or replace function public.cloud_optional_text(p jsonb, field text)
returns boolean
language sql
immutable
set search_path = public, pg_temp
as $$
  select coalesce(
    not (p ? field)
    or p -> field = 'null'::jsonb
    or (jsonb_typeof(p -> field) = 'string' and char_length(p ->> field) <= 800),
    false
  );
$$;

create or replace function public.cloud_valid_title_fields(m jsonb)
returns boolean
language sql
immutable
set search_path = public, pg_temp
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
    and public.cloud_optional_text(m, 'releaseInfo')
    and public.cloud_optional_short(m, 'ageRating')
    and public.cloud_valid_genres(m -> 'genres'),
    false
  );
$$;

revoke all on function public.cloud_optional_url(jsonb, text) from public, anon, authenticated;
revoke all on function public.cloud_optional_text(jsonb, text) from public, anon, authenticated;
revoke all on function public.cloud_valid_title_fields(jsonb) from public, anon, authenticated;

-- ---------------------------------------------------------------- 2. aviso de login

alter table public.cloud_login_devices
  drop constraint if exists cloud_login_devices_platform_check;
alter table public.cloud_login_devices
  add constraint cloud_login_devices_platform_check
  check (platform in ('phone', 'tv', 'other'));

alter table public.cloud_login_alerts
  drop constraint if exists cloud_login_alerts_platform_check;
alter table public.cloud_login_alerts
  add constraint cloud_login_alerts_platform_check
  check (platform in ('phone', 'tv', 'other'));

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
    '^Netcine/([A-Za-z0-9._+-]{1,32}) \(Android (Phone|TV); ([A-Za-z0-9-]{1,64})(?:; name=([A-Za-z0-9_-]{0,128}); model=([A-Za-z0-9_-]{0,128}))?\)$'
  );
  if v_match is null then
    -- Cliente fora do padrão do app (navegador, script, versão adulterada):
    -- NÃO é ignorado. Entra como dispositivo "other" identificado apenas pelo
    -- hash do User-Agent (sem IP), para que o aviso de novo login não possa ser
    -- contornado trocando o cabeçalho.
    v_match := null;
    v_version := 'unknown';
    v_platform := 'other';
    v_device := 'other:' || encode(
      sha256(convert_to(coalesce(new.user_agent, ''), 'UTF8')),
      'hex'
    );
  else
    v_version := v_match[1];
    v_platform := case v_match[2] when 'TV' then 'tv' else 'phone' end;
    v_device := v_platform || ':' || v_match[3];
    if v_match[4] is not null then
      v_name := public.cloud_login_clean_label(public.cloud_login_b64url_decode(v_match[4]));
    end if;
    if v_match[5] is not null then
      v_model := public.cloud_login_clean_label(public.cloud_login_b64url_decode(v_match[5]));
    end if;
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

revoke all on function public.cloud_login_alert_on_session() from public, anon, authenticated;

-- ---------------------------------------------------------------- 3. lookup de conta

create or replace function public.cloud_account_lookup(
  p_email text,
  p_ip_hash text
) returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_email text := lower(btrim(coalesce(p_email, '')));
  v_ip text := coalesce(nullif(btrim(p_ip_hash), ''), 'unknown');
  v_bucket text;
  v_hits integer;
  v_has_password boolean := false;
  v_has_google boolean := false;
begin
  if v_email = '' or position('@' in v_email) = 0 then
    return jsonb_build_object('exists', false, 'has_password', false, 'has_google', false);
  end if;

  for v_bucket in
    select unnest(array[
      'ip:' || v_ip,
      'email:' || encode(sha256(convert_to(v_email, 'UTF8')), 'hex')
    ])
  loop
    insert into public.cloud_account_lookup_buckets as b (bucket, window_start, hits)
    values (v_bucket, now(), 1)
    on conflict (bucket) do update set
      hits = case when b.window_start <= now() - interval '1 hour' then 1 else b.hits + 1 end,
      window_start = case when b.window_start <= now() - interval '1 hour' then now() else b.window_start end
    returning b.hits into v_hits;

    if (v_bucket like 'ip:%' and v_hits > 60) or (v_bucket like 'email:%' and v_hits > 10) then
      raise exception 'rate_limited' using errcode = 'P0001';
    end if;
  end loop;

  if not exists (
    select 1 from auth.users u where lower(u.email) = v_email
  ) then
    return jsonb_build_object('exists', false, 'has_password', false, 'has_google', false);
  end if;

  select exists(
    select 1 from auth.users u
    where lower(u.email) = v_email
      and u.encrypted_password is not null
      and u.encrypted_password <> ''
  ) into v_has_password;

  select exists(
    select 1
    from auth.identities i
    join auth.users u on u.id = i.user_id
    where lower(u.email) = v_email
      and i.provider = 'google'
  ) into v_has_google;

  return jsonb_build_object(
    'exists', true,
    'has_password', v_has_password,
    'has_google', v_has_google
  );
end;
$$;

revoke all on function public.cloud_account_lookup(text, text) from public, anon, authenticated;
grant execute on function public.cloud_account_lookup(text, text) to service_role;

-- ---------------------------------------------------------------- 4. revogação de dispositivo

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

  -- Encerra as sessões Auth criadas por este aparelho: o User-Agent do app inclui o
  -- id da instalação, o mesmo de cloud_devices.device_id. O refresh token deixa de
  -- funcionar imediatamente; o access token expira em até 1 hora.
  begin
    delete from auth.sessions s
    where s.user_id = v_uid
      and s.user_agent like 'Netcine/%'
      and (
        position('; ' || p_device_id || ')' in s.user_agent) > 0
        or position('; ' || p_device_id || ';' in s.user_agent) > 0
      );
  exception when others then
    -- Se a versão do Supabase restringir exclusão em auth.sessions, revoga ao menos
    -- os refresh tokens das sessões daquele aparelho.
    begin
      update auth.refresh_tokens rt
      set revoked = true
      where rt.user_id = v_uid
        and rt.session_id in (
          select s.id from auth.sessions s
          where s.user_id = v_uid
            and s.user_agent like 'Netcine/%'
            and (
              position('; ' || p_device_id || ')' in s.user_agent) > 0
              or position('; ' || p_device_id || ';' in s.user_agent) > 0
            )
        );
    exception when others then
      null;
    end;
  end;
end;
$$;
