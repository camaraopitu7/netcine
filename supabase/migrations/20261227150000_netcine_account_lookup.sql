-- Consulta pública de existência de conta por e-mail, usada apenas pela Edge Function
-- `account-exists` (service role). Nunca é executável por anon/authenticated.
--
-- A função informa se existe conta com o e-mail e quais métodos de entrada ela tem
-- (senha e/ou Google). Para reduzir abuso de enumeração, aplica um limite por janela
-- fixa de 1 hora: 60 consultas por hash de IP e 10 por hash de e-mail. A tabela guarda
-- somente hashes/contadores, nunca o e-mail ou o IP em texto puro.

create table if not exists public.cloud_account_lookup_buckets (
  bucket text primary key,
  window_start timestamptz not null default now(),
  hits integer not null default 0
);

alter table public.cloud_account_lookup_buckets enable row level security;
revoke all on table public.cloud_account_lookup_buckets from public, anon, authenticated;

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
    select unnest(array['ip:' || v_ip, 'email:' || md5(v_email)])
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
