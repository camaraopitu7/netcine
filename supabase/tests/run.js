/*
 * Testes de segurança (RLS/permissões/validações/RPCs) e de autenticação (GoTrue)
 * do Netcine contra a stack local do Supabase (CLI + Docker, sempre em rede local).
 *
 * Execute com a stack ativa e as variáveis exportadas por `supabase status -o env`:
 *   SUPABASE_URL=http://127.0.0.1:54321 \
 *   SUPABASE_ANON_KEY=<anon> SUPABASE_SERVICE_ROLE_KEY=<service_role> \
 *   node supabase/tests/run.js
 *
 * Nenhuma credencial real é usada: chaves padrão da stack local e e-mails aleatórios
 * em example.com. A chave service_role só inspeciona/administra o estado nos asserts.
 */
'use strict';

const assert = require('assert');
const crypto = require('crypto');

const BASE = (process.env.SUPABASE_URL || 'http://127.0.0.1:54321').replace(/\/+$/, '');
const ANON = (process.env.SUPABASE_ANON_KEY || '').trim();
const SERVICE = (process.env.SUPABASE_SERVICE_ROLE_KEY || '').trim();
if (!ANON || !SERVICE) {
  console.error('Defina SUPABASE_ANON_KEY e SUPABASE_SERVICE_ROLE_KEY (saída de `supabase status -o env`).');
  process.exit(2);
}

const PASSWORD = 'Senha123!';
const RUN = `${Date.now().toString(36)}-${crypto.randomBytes(3).toString('hex')}`;
let seq = 0;

const sha256 = (v) => crypto.createHash('sha256').update(v, 'utf8').digest('hex');
const uuid = () => crypto.randomUUID().toLowerCase();
const uniqueEmail = (prefix) => {
  seq += 1;
  return `nc-${prefix}-${RUN}-${seq}@example.com`.toLowerCase();
};
const key = (label) => `tt-${label}-${RUN}-${++seq}`;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// ------------------------------------------------------------------ HTTP/REST

async function request(method, path, opts = {}) {
  const keyHeader = opts.key || ANON;
  const headers = { apikey: keyHeader, Accept: 'application/json' };
  if (opts.token) headers.Authorization = `Bearer ${opts.token}`;
  if (opts.prefer) headers.Prefer = opts.prefer;
  if (opts.userAgent) headers['User-Agent'] = opts.userAgent;
  let body;
  if (opts.body !== undefined) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(opts.body);
  }
  const res = await fetch(`${BASE}${path}`, { method, headers, body });
  const text = await res.text();
  let json = null;
  try {
    json = text ? JSON.parse(text) : null;
  } catch (_) {
    json = null;
  }
  return { status: res.status, ok: res.ok, text, json };
}

const asUser = (token, method, path, body) =>
  request(method, path, { token, key: ANON, body, prefer: 'return=representation' });

const asAnon = (method, path, body) =>
  request(method, path, { token: ANON, key: ANON, body, prefer: 'return=representation' });

const asOwner = (method, path, body) =>
  request(method, path, { token: SERVICE, key: SERVICE, body, prefer: 'return=representation' });

const asOwnerNoPrefer = (method, path) =>
  request(method, path, { token: SERVICE, key: SERVICE });

function ok(res, label) {
  assert.ok(
    res.status >= 200 && res.status < 300,
    `${label}: esperava 2xx, veio ${res.status} ${res.text}`,
  );
  return res;
}

function denied(res, label) {
  assert.ok(
    [401, 403].includes(res.status),
    `${label}: esperava 401/403, veio ${res.status} ${res.text}`,
  );
  const t = res.text.toLowerCase();
  assert.ok(
    t.includes('permission') || t.includes('42501') || res.status === 401 || res.status === 403,
    `${label}: resposta sem negação de permissão: ${res.text}`,
  );
}

function expectRpcError(res, code, label) {
  assert.strictEqual(
    res.status,
    400,
    `${label}: esperava HTTP 400 (${code}), veio ${res.status} ${res.text}`,
  );
  assert.ok(
    res.text.includes(code),
    `${label}: esperava "${code}" no corpo, veio ${res.text}`,
  );
}

// ------------------------------------------------------------------ Auth (GoTrue)

async function signUp(email, password) {
  return request('POST', '/auth/v1/signup', { token: ANON, key: ANON, body: { email, password } });
}

async function signInReq(email, password, userAgent) {
  return request('POST', '/auth/v1/token?grant_type=password', {
    token: ANON,
    key: ANON,
    userAgent,
    body: { email, password },
  });
}

const b64url = (value) => Buffer.from(String(value), "utf8").toString("base64url");

async function signInNetcine(
  email,
  password,
  deviceId,
  platform = "Phone",
  version = "1.2.2",
  details = null,
) {
  const extra = details
    ? `; name=${details.name != null ? b64url(details.name) : ""}; model=${details.model != null ? b64url(details.model) : ""}`
    : "";
  const ua = `Netcine/${version} (Android ${platform}; ${deviceId}${extra})`;
  return signInReq(email, password, ua);
}

const ownerRows = async (uid, table) => {
  const res = ok(
    await asOwnerNoPrefer('GET', `/rest/v1/${table}?user_id=eq.${uid}&select=*`),
    `owner rows ${table}`,
  );
  return Array.isArray(res.json) ? res.json : [];
};

async function createVerifiedUser(prefix) {
  const email = uniqueEmail(prefix);
  const res = ok(await signUp(email, PASSWORD), `cadastro ${prefix}`);
  const token = res.json && res.json.access_token;
  const user = res.json && res.json.user;
  assert.ok(token && user && user.id, `cadastro ${prefix}: resposta sem sessão`);
  assert.ok(user.email_confirmed_at, `cadastro ${prefix}: autoconfirm local deveria confirmar o e-mail`);
  return { email, token, uid: user.id };
}

async function adminCreateUser(email, password, emailConfirm) {
  return asOwner('POST', '/auth/v1/admin/users', {
    email,
    password,
    email_confirm: emailConfirm === true,
  });
}

async function adminUpdateUser(id, patch) {
  return asOwner('PUT', `/auth/v1/admin/users/${id}`, patch);
}

async function adminGetUser(id) {
  return asOwnerNoPrefer('GET', `/auth/v1/admin/users/${id}`);
}

async function adminDeleteUser(id) {
  return asOwnerNoPrefer('DELETE', `/auth/v1/admin/users/${id}`);
}

// ------------------------------------------------------------------ RPCs do app

async function rpc(token, name, args = {}) {
  return asUser(token, 'POST', `/rest/v1/rpc/${name}`, args);
}

const push = (token, profileId, changes) =>
  rpc(token, 'cloud_push_changes', { p_profile_id: profileId, p_changes: changes });

const pushState = (token, profileId, refs) =>
  rpc(token, 'cloud_push_state', { p_profile_id: profileId, p_refs: refs });

const upsertDevice = (token, id, label, platform) =>
  rpc(token, 'cloud_upsert_device', { p_device_id: id, p_label: label, p_platform: platform });

const revokeDevice = (token, id) =>
  rpc(token, 'cloud_revoke_device', { p_device_id: id });

const removeDevice = (token, id) =>
  rpc(token, 'cloud_remove_device', { p_device_id: id });

const deleteAccountData = (token) => rpc(token, 'cloud_delete_account_data', {});
const deleteAccount = (token) => rpc(token, 'cloud_delete_account', {});

const ownItems = (token, query) =>
  asUser(token, 'GET', `/rest/v1/cloud_items${query ? `?${query}` : ''}`);
const ownDevices = (token, query) =>
  asUser(token, 'GET', `/rest/v1/cloud_devices${query ? `?${query}` : ''}`);

const ownerCount = async (uid, table) => {
  const res = ok(
    await asOwnerNoPrefer('GET', `/rest/v1/${table}?user_id=eq.${uid}&select=*`),
    `owner count ${table}`,
  );
  return Array.isArray(res.json) ? res.json.length : 0;
};

// ------------------------------------------------------------------ payloads do contrato v1

function profileChange(profileId, baseVersion, name = 'Ana', extra = {}) {
  return {
    kind: 'PROFILE',
    doc_id: profileId,
    key: profileId,
    base_version: baseVersion,
    schema_version: 1,
    deleted: false,
    payload: { name, ...extra },
  };
}

function savedPayload(id, extra = {}) {
  return {
    id,
    type: 'movie',
    name: `Filme ${id}`,
    poster: 'https://img.example/poster.jpg',
    background: 'https://img.example/backdrop.jpg',
    genres: ['Drama'],
    releaseInfo: '2020',
    ageRating: '14',
    ...extra,
  };
}

function historyPayload(id, extra = {}) {
  return {
    id,
    type: 'movie',
    name: `Filme ${id}`,
    genres: ['Drama'],
    season: 0,
    episode: 0,
    epTitle: '',
    pos: 1000,
    dur: 2000,
    t: 1700000000000,
    done: false,
    videoId: `vid-${id}`,
    entryUpdatedAt: 1700000000000,
    ...extra,
  };
}

function ratingPayload(id, value = 2, extra = {}) {
  return { value, title: { id, type: 'movie', name: `Filme ${id}`, genres: ['Drama'], ...extra } };
}

function itemChange(kind, itemKey, baseVersion, payload, extra = {}) {
  return {
    kind,
    doc_id: kind === 'PREFERENCE' || kind === 'PROFILE' ? itemKey : sha256(itemKey),
    key: itemKey,
    base_version: baseVersion,
    schema_version: 1,
    deleted: false,
    payload,
    ...extra,
  };
}

function prefChange(prefKey, baseVersion, value, extra = {}) {
  return itemChange('PREFERENCE', prefKey, baseVersion, { value }, extra);
}

function tombstoneChange(kind, itemKey, baseVersion) {
  return {
    kind,
    doc_id: kind === 'PREFERENCE' || kind === 'PROFILE' ? itemKey : sha256(itemKey),
    key: itemKey,
    base_version: baseVersion,
    schema_version: 1,
    deleted: true,
    payload: null,
  };
}

// ------------------------------------------------------------------ runner

const tests = [];
function test(name, fn) {
  tests.push({ name, fn });
}

// ------------------------------------------------------------------ testes

test('auth: cadastro, login, duplicado, senha fraca, credenciais inválidas e redefinição', async () => {
  const email = uniqueEmail('auth');

  let res = await signUp(email, '123');
  assert.ok([400, 422].includes(res.status), `senha fraca deveria falhar: ${res.status} ${res.text}`);
  assert.ok(/weak_password|at least|password/i.test(res.text), `senha fraca sem motivo: ${res.text}`);

  res = ok(await signUp(email, PASSWORD), 'cadastro');
  const token = res.json.access_token;
  const uid = res.json.user.id;
  assert.ok(token && uid);
  assert.ok(res.json.user.email_confirmed_at, 'autoconfirm deveria confirmar o e-mail');

  res = ok(await asUser(token, 'GET', '/auth/v1/user'), 'GET user');
  assert.strictEqual(res.json.id, uid);
  assert.strictEqual(res.json.email, email);

  res = await signUp(email, PASSWORD);
  assert.ok(res.status >= 400 && res.status < 500, `duplicado deveria falhar: ${res.status} ${res.text}`);
  assert.ok(/already|exists|registered|user_already_exists/i.test(res.text), `duplicado: ${res.text}`);

  const wrong = await signInReq(email, 'OutraSenha123');
  const unknown = await signInReq(uniqueEmail('fantasma'), PASSWORD);
  assert.strictEqual(wrong.status, 400, wrong.text);
  assert.strictEqual(unknown.status, 400, unknown.text);
  const messageOf = (r) =>
    (r.json && (r.json.msg || r.json.error_description || r.json.message)) || r.text;
  assert.ok(/invalid_credentials|invalid login credentials/i.test(wrong.text), wrong.text);
  assert.strictEqual(
    messageOf(wrong),
    messageOf(unknown),
    'senha errada e e-mail inexistente devem ter a mesma mensagem (anti-enumeração)',
  );
  assert.ok(!wrong.text.includes('OutraSenha123'));

  ok(await request('POST', '/auth/v1/recover', { token: ANON, key: ANON, body: { email } }), 'recover existente');
  const recoverUnknown = await request('POST', '/auth/v1/recover', {
    token: ANON,
    key: ANON,
    body: { email: uniqueEmail('naoexiste') },
  });
  assert.ok(recoverUnknown.ok || recoverUnknown.status === 404, `recover desconhecido: ${recoverUnknown.status}`);

  ok(
    await request('POST', '/auth/v1/resend', {
      token: ANON,
      key: ANON,
      body: { type: 'signup', email },
    }),
    'reenvio de confirmação (idempotente para conta confirmada)',
  );

  // Conta não verificada: criada via Admin API sem confirmar e-mail.
  const unverifiedEmail = uniqueEmail('pendente');
  res = ok(await adminCreateUser(unverifiedEmail, PASSWORD, false), 'admin cria conta não verificada');
  const unverifiedId = res.json.id || (res.json.user && res.json.user.id);
  assert.ok(unverifiedId, `admin create sem id: ${res.text}`);
  const pending = await signInReq(unverifiedEmail, PASSWORD);
  assert.strictEqual(pending.status, 400, `login não verificado deveria falhar: ${pending.text}`);
  assert.ok(/email_not_confirmed|not confirmed/i.test(pending.text), pending.text);
  assert.ok(!pending.json || !pending.json.access_token, 'conta não verificada não pode receber token');

  res = ok(await adminUpdateUser(unverifiedId, { email_confirm: true }), 'admin confirma e-mail');
  res = ok(await signInReq(unverifiedEmail, PASSWORD), 'login após confirmação');
  assert.ok(res.json.access_token);
});

test('RLS: conta criada por trigger, leitura só do próprio dono e isolamento entre contas', async () => {
  const a = await createVerifiedUser('rls-a');
  const b = await createVerifiedUser('rls-b');
  const profile = uuid();

  let res = ok(await push(a.token, profile, [profileChange(profile, 0, 'Ana')]), 'push A');
  assert.strictEqual(res.json.applied.length, 1);

  // Trigger em auth.users criou cloud_accounts para A.
  res = ok(await asUser(a.token, 'GET', '/rest/v1/cloud_accounts?select=user_id'), 'SELECT cloud_accounts A');
  assert.deepStrictEqual(res.json.map((r) => r.user_id), [a.uid]);

  res = ok(await ownItems(a.token, `user_id=eq.${a.uid}&select=*`), 'SELECT itens A');
  assert.strictEqual(res.json.length, 1);
  assert.strictEqual(res.json[0].user_id, a.uid);

  // B não lê linhas nem conta de A (RLS filtra até em filtro explícito).
  res = ok(await ownItems(b.token, `user_id=eq.${a.uid}`), 'SELECT cruzado B');
  assert.deepStrictEqual(res.json, []);
  res = ok(await ownItems(b.token), 'SELECT all B');
  assert.deepStrictEqual(res.json, []);
  res = ok(await asUser(b.token, 'GET', `/rest/v1/cloud_accounts?user_id=eq.${a.uid}`), 'SELECT account A por B');
  assert.deepStrictEqual(res.json, []);
  res = ok(await ownDevices(b.token), 'SELECT devices B');
  assert.deepStrictEqual(res.json, []);

  // Sem JWT (chave anon): nada é legível e RPC de escrita nega.
  const anonRead = await asAnon('GET', '/rest/v1/cloud_items');
  assert.ok(
    [401, 403].includes(anonRead.status) || (anonRead.ok && Array.isArray(anonRead.json) && anonRead.json.length === 0),
    `anon não deve ler itens: ${anonRead.status} ${anonRead.text}`,
  );
  denied(
    await asAnon('POST', '/rest/v1/rpc/cloud_push_changes', {
      p_profile_id: profile,
      p_changes: [profileChange(profile, 0, 'Anon')],
    }),
    'push anônimo',
  );
  denied(await asAnon('POST', '/rest/v1/rpc/cloud_upsert_device', {
    p_device_id: 'dev-anon',
    p_label: 'Anon',
    p_platform: 'phone',
  }), 'device anônimo');

  // cloud_push_state de B para o perfil de A não vê o perfil de A.
  res = ok(await pushState(b.token, profile, [{ kind: 'PROFILE', doc_id: profile }]), 'push_state B');
  assert.strictEqual(res.json.profile, null);
  assert.deepStrictEqual(res.json.items, []);

  // B pode usar o mesmo profile_id, mas os dados ficam isolados na conta de B.
  ok(await push(b.token, profile, [profileChange(profile, 0, 'Bia')]), 'push B mesmo profile_id');
  res = ok(await pushState(a.token, profile, [{ kind: 'PROFILE', doc_id: profile }]), 'push_state A');
  assert.strictEqual(res.json.profile.payload.name, 'Ana');
  res = ok(await pushState(b.token, profile, [{ kind: 'PROFILE', doc_id: profile }]), 'push_state B 2');
  assert.strictEqual(res.json.profile.payload.name, 'Bia');

  res = ok(
    await asOwnerNoPrefer('GET', `/rest/v1/cloud_items?profile_id=eq.${profile}&kind=eq.PROFILE&select=user_id,payload`),
    'owner vê duas linhas isoladas',
  );
  assert.strictEqual(res.json.length, 2);
  assert.ok(res.json.some((r) => r.user_id === a.uid && r.payload.name === 'Ana'));
  assert.ok(res.json.some((r) => r.user_id === b.uid && r.payload.name === 'Bia'));
});

test('permissões: escritas diretas nas tabelas e helpers internos são negados', async () => {
  const u = await createVerifiedUser('perm');
  const profile = uuid();
  ok(await push(u.token, profile, [profileChange(profile, 0, 'Ana')]), 'push base');

  denied(
    await asUser(u.token, 'POST', '/rest/v1/cloud_items', {
      user_id: u.uid,
      profile_id: profile,
      kind: 'PROFILE',
      doc_id: uuid(),
      key: uuid(),
      schema_version: 1,
      deleted: false,
      payload: { name: 'Intruso' },
    }),
    'INSERT direto cloud_items',
  );
  denied(
    await asUser(u.token, 'PATCH', `/rest/v1/cloud_items?user_id=eq.${u.uid}`, { deleted: true }),
    'UPDATE direto cloud_items',
  );
  denied(
    await asUser(u.token, 'DELETE', `/rest/v1/cloud_items?user_id=eq.${u.uid}`),
    'DELETE direto cloud_items',
  );
  denied(
    await asUser(u.token, 'POST', '/rest/v1/cloud_accounts', { user_id: u.uid }),
    'INSERT direto cloud_accounts',
  );
  denied(
    await asUser(u.token, 'POST', '/rest/v1/cloud_devices', {
      user_id: u.uid,
      device_id: 'dev-intruso',
      label: 'Intruso',
      platform: 'phone',
      schema_version: 1,
      created_at: 1,
      updated_at: 1,
      revoked: false,
    }),
    'INSERT direto cloud_devices',
  );
  denied(
    await asUser(u.token, 'PATCH', `/rest/v1/cloud_devices?user_id=eq.${u.uid}`, { revoked: true }),
    'UPDATE direto cloud_devices',
  );
  denied(
    await asUser(u.token, 'DELETE', `/rest/v1/cloud_devices?user_id=eq.${u.uid}`),
    'DELETE direto cloud_devices',
  );

  // Helpers internos não têm EXECUTE para authenticated.
  denied(await rpc(u.token, 'cloud_now_ms', {}), 'helper cloud_now_ms');
  denied(
    await rpc(u.token, 'cloud_validate_item', {
      p_kind: 'PROFILE',
      p_profile_id: profile,
      p_doc_id: profile,
      p_key: profile,
      p_deleted: false,
      p_payload: { name: 'Ana' },
    }),
    'helper cloud_validate_item',
  );
  denied(
    await rpc(u.token, 'cloud_validate_payload', {
      p_kind: 'PROFILE',
      p_key: profile,
      p_deleted: false,
      p_payload: { name: 'Ana' },
    }),
    'helper cloud_validate_payload',
  );

  const rows = ok(await ownItems(u.token, `profile_id=eq.${profile}`), 'itens originais');
  assert.strictEqual(rows.json.length, 1);
});

test('push: CAS atômico, conflitos, push_state e tipos de item válidos', async () => {
  const u = await createVerifiedUser('push');
  const profile = uuid();
  const savedKey = key('saved');
  const histKey = key('hist');
  const trailerKey = key('trail');
  const ratingKey = key('rate');

  let res = ok(await push(u.token, profile, [profileChange(profile, 0, 'Ana')]), 'push perfil');
  assert.strictEqual(res.json.applied.length, 1);
  const vProfile = res.json.applied[0].updated_at;
  assert.ok(Number.isInteger(vProfile) && vProfile > 0, `updated_at inválido: ${vProfile}`);

  res = ok(
    await pushState(u.token, profile, [
      { kind: 'PROFILE', doc_id: profile },
      { kind: 'PREFERENCE', doc_id: 'audio' },
    ]),
    'push_state inicial',
  );
  assert.strictEqual(res.json.profile.payload.name, 'Ana');
  assert.strictEqual(res.json.profile.updated_at, vProfile);
  assert.deepStrictEqual(res.json.items, []);

  const changes = [
    prefChange('audio', 0, 'en'),
    itemChange('SAVED', savedKey, 0, savedPayload(savedKey)),
    itemChange('HISTORY', histKey, 0, historyPayload(histKey)),
    itemChange('TRAILER', trailerKey, 0, savedPayload(trailerKey)),
    itemChange('RATING', ratingKey, 0, ratingPayload(ratingKey)),
  ];
  res = ok(await push(u.token, profile, changes), 'push itens válidos');
  assert.strictEqual(res.json.applied.length, 5);
  assert.deepStrictEqual(res.json.conflicts, []);
  const appliedByRef = Object.fromEntries(res.json.applied.map((a) => [`${a.kind}|${a.key}`, a]));
  const vAudio = appliedByRef['PREFERENCE|audio'].updated_at;
  const vSaved = appliedByRef[`SAVED|${savedKey}`].updated_at;

  res = ok(
    await pushState(u.token, profile, [
      { kind: 'PREFERENCE', doc_id: 'audio' },
      { kind: 'SAVED', doc_id: sha256(savedKey) },
      { kind: 'SAVED', doc_id: sha256('nao-existe') },
    ]),
    'push_state refs do lote',
  );
  assert.strictEqual(res.json.items.length, 2);
  const stateRefs = res.json.items.map((i) => `${i.kind}|${i.key}`).sort();
  assert.deepStrictEqual(stateRefs, [`PREFERENCE|audio`, `SAVED|${savedKey}`].sort());

  // Preferência persistida como payload jsonb {value}.
  res = ok(await ownItems(u.token, `profile_id=eq.${profile}&kind=eq.PREFERENCE&doc_id=eq.audio`), 'pref audio');
  assert.strictEqual(res.json.length, 1);
  assert.strictEqual(res.json[0].payload.value, 'en');

  // Atualização com base correta avança a versão.
  res = ok(await push(u.token, profile, [prefChange('audio', vAudio, 'pt')]), 'update pref');
  assert.strictEqual(res.json.applied.length, 1);
  const vAudio2 = res.json.applied[0].updated_at;
  assert.ok(vAudio2 > vAudio, `updated_at deve crescer: ${vAudio} -> ${vAudio2}`);

  // Conflito em qualquer documento => nada é gravado (bateria atômica).
  const conflictBatch = [
    prefChange('sub', 0, 'en'),
    itemChange('SAVED', savedKey, 0, savedPayload(savedKey, { name: 'Alterado' })),
  ];
  res = ok(await push(u.token, profile, conflictBatch), 'lote com conflito');
  assert.strictEqual(res.json.applied.length, 0);
  assert.strictEqual(res.json.conflicts.length, 1);
  assert.strictEqual(res.json.conflicts[0].kind, 'SAVED');
  assert.strictEqual(res.json.conflicts[0].key, savedKey);
  assert.strictEqual(res.json.conflicts[0].current.updated_at, vSaved);
  res = ok(await ownItems(u.token, `profile_id=eq.${profile}&kind=eq.PREFERENCE&doc_id=eq.sub`), 'pref sub atômica');
  assert.deepStrictEqual(res.json, []);
  res = ok(
    await ownItems(u.token, `profile_id=eq.${profile}&kind=eq.SAVED&doc_id=eq.${sha256(savedKey)}`),
    'saved intacto',
  );
  assert.strictEqual(res.json[0].payload.name, `Filme ${savedKey}`);

  // Reenvio (relido pelo cliente) grava só o que estava pendente.
  res = ok(await push(u.token, profile, [prefChange('sub', 0, 'en')]), 'reenvio sub');
  assert.strictEqual(res.json.applied.length, 1);

  // Conflito só no perfil também é atômico e devolve a versão atual.
  res = ok(
    await push(u.token, profile, [profileChange(profile, 0, 'Ana Nova'), prefChange('audio', vAudio2, 'es')]),
    'conflito no perfil',
  );
  assert.strictEqual(res.json.applied.length, 0);
  assert.strictEqual(res.json.conflicts.length, 1);
  assert.strictEqual(res.json.conflicts[0].kind, 'PROFILE');
  res = ok(await ownItems(u.token, `profile_id=eq.${profile}&kind=eq.PREFERENCE&doc_id=eq.audio`), 'pref intacta');
  assert.strictEqual(res.json[0].payload.value, 'pt');

  // Base correta grava o update.
  res = ok(
    await push(u.token, profile, [itemChange('SAVED', savedKey, vSaved, savedPayload(savedKey, { name: 'Alterado' }))]),
    'update saved com base correta',
  );
  assert.strictEqual(res.json.applied.length, 1);
  assert.ok(res.json.applied[0].updated_at > vSaved);

  // Lote vazio é aceito sem escrever.
  res = ok(await push(u.token, profile, []), 'lote vazio');
  assert.deepStrictEqual(res.json, { applied: [], conflicts: [] });

  // Limites/erros de cloud_push_state.
  expectRpcError(await pushState(u.token, 'nao-uuid', []), 'invalid_profile', 'push_state uuid inválido');
  expectRpcError(await pushState(u.token, profile, 'x'), 'invalid_data', 'push_state refs não-lista');
  expectRpcError(
    await pushState(u.token, profile, Array.from({ length: 201 }, () => ({ kind: 'PREFERENCE', doc_id: 'audio' }))),
    'invalid_data',
    'push_state >200 refs',
  );
  expectRpcError(await pushState(u.token, profile, [{ kind: 'FOO', doc_id: 'x' }]), 'invalid_data', 'push_state kind');
  expectRpcError(
    await pushState(u.token, profile, [{ kind: 'PROFILE', doc_id: 'x', extra: true }]),
    'invalid_data',
    'push_state chave extra',
  );
});

test('validações: schema do servidor rejeita PIN, extras, tombstone inválido, UUID/docId e limites', async () => {
  const u = await createVerifiedUser('valid');
  const profile = uuid();
  const otherProfile = uuid();
  const savedKey = key('val-saved');
  const histKey = key('val-hist');
  const ratingKey = key('val-rate');

  let res = ok(await push(u.token, profile, [profileChange(profile, 0, 'Ana')]), 'perfil base');
  const vProfile = res.json.applied[0].updated_at;

  // Perfil
  expectRpcError(await push(u.token, profile, [profileChange(profile, vProfile, 'Ana', { pin: '1234', salt: 'abc' })]), 'invalid_data', 'perfil com pin/salt');
  expectRpcError(await push(u.token, profile, [profileChange(profile, vProfile, 'Ana', { extra: true })]), 'invalid_data', 'perfil com campo extra');
  expectRpcError(await push(u.token, profile, [profileChange(profile, vProfile, '')]), 'invalid_data', 'perfil nome vazio');
  expectRpcError(await push(u.token, profile, [profileChange(profile, vProfile, 'x'.repeat(21))]), 'invalid_data', 'perfil nome >20');
  expectRpcError(await push(u.token, profile, [itemChange('PROFILE', profile, vProfile, {})]), 'invalid_data', 'perfil sem nome');
  expectRpcError(await push(u.token, profile, [profileChange(profile, vProfile, 'Intruso', { type: 'movie' })]), 'invalid_data', 'perfil campo type');
  expectRpcError(await push(u.token, profile, [itemChange('PROFILE', profile, vProfile, { name: 'x'.repeat(20) }, { schema_version: 2 })]), 'invalid_data', 'schema_version 2');

  const badTomb = { ...profileChange(profile, vProfile, 'Ana'), deleted: true };
  expectRpcError(await push(u.token, profile, [badTomb]), 'invalid_data', 'tombstone com payload');
  const missingPayload = tombstoneChange('PROFILE', profile, vProfile);
  delete missingPayload.payload;
  expectRpcError(await push(u.token, profile, [missingPayload]), 'invalid_data', 'tombstone sem payload');

  // UUID/perfil e doc_id
  expectRpcError(await push(u.token, 'nao-e-uuid', [profileChange('nao-e-uuid', 0, 'Ana')]), 'invalid_profile', 'profile_id inválido');
  expectRpcError(
    await push(u.token, profile, [{ ...profileChange(profile, vProfile, 'Ana'), doc_id: otherProfile, key: otherProfile }]),
    'invalid_data',
    'doc_id do perfil divergente',
  );

  // Preferências
  expectRpcError(await push(u.token, profile, [prefChange('pin', 0, '1234')]), 'invalid_data', 'preferência proibida');
  expectRpcError(await push(u.token, profile, [prefChange('audio', 0, 'xx')]), 'invalid_data', 'preferência enum inválido');
  expectRpcError(
    await push(u.token, profile, [itemChange('PREFERENCE', 'audio', 0, { value: 'en', extra: true })]),
    'invalid_data',
    'preferência campo extra',
  );
  expectRpcError(
    await push(u.token, profile, [itemChange('PREFERENCE', 'audio', 0, {})]),
    'invalid_data',
    'preferência sem value',
  );
  expectRpcError(
    await push(u.token, profile, [itemChange('PREFERENCE', 'audio', 0, { value: 'en' }, { doc_id: 'sub' })]),
    'invalid_data',
    'preferência doc_id divergente',
  );

  // Salvos/trailers
  expectRpcError(await push(u.token, profile, [itemChange('SAVED', savedKey, 0, savedPayload(savedKey, { pin: '1' }))]), 'invalid_data', 'saved com pin');
  expectRpcError(await push(u.token, profile, [itemChange('SAVED', savedKey, 0, savedPayload(savedKey, { genres: 'Drama' }))]), 'invalid_data', 'saved genres string');
  expectRpcError(await push(u.token, profile, [itemChange('SAVED', savedKey, 0, savedPayload(savedKey, { name: '' }))]), 'invalid_data', 'saved nome vazio');
  expectRpcError(await push(u.token, profile, [itemChange('SAVED', savedKey, 0, savedPayload(savedKey, { id: 'x'.repeat(201) }))]), 'invalid_data', 'saved id >200');
  expectRpcError(await push(u.token, profile, [itemChange('SAVED', savedKey, 0, savedPayload(savedKey, { name: 'x'.repeat(201) }))]), 'invalid_data', 'saved nome >200');
  expectRpcError(await push(u.token, profile, [itemChange('SAVED', savedKey, 0, savedPayload(savedKey, { poster: 'javascript:alert(1)' }))]), 'invalid_data', 'saved poster esquema inválido');
  expectRpcError(await push(u.token, profile, [itemChange('SAVED', savedKey, 0, savedPayload(savedKey, { background: 'data:image/svg+xml;base64,PHN2Zz4=' }))]), 'invalid_data', 'saved background esquema inválido');
  expectRpcError(await push(u.token, profile, [itemChange('SAVED', savedKey, 0, savedPayload(savedKey, { genres: Array.from({ length: 21 }, () => 'Drama') }))]), 'invalid_data', 'saved >20 gêneros');
  expectRpcError(await push(u.token, profile, [itemChange('SAVED', savedKey, 0, savedPayload(savedKey, { genres: [''] }))]), 'invalid_data', 'saved gênero vazio');
  expectRpcError(await push(u.token, profile, [{ ...itemChange('SAVED', savedKey, 0, savedPayload(savedKey)), doc_id: sha256('outro') }]), 'invalid_data', 'saved doc_id divergente');
  expectRpcError(await push(u.token, profile, [itemChange('TRAILER', savedKey, 0, savedPayload(savedKey, { extra: 1 }))]), 'invalid_data', 'trailer campo extra');

  // Histórico
  expectRpcError(await push(u.token, profile, [itemChange('HISTORY', histKey, 0, historyPayload(histKey, { pin: '1' }))]), 'invalid_data', 'histórico com pin');
  expectRpcError(await push(u.token, profile, [itemChange('HISTORY', histKey, 0, historyPayload(histKey, { done: 'yes' }))]), 'invalid_data', 'histórico done string');
  expectRpcError(await push(u.token, profile, [itemChange('HISTORY', histKey, 0, historyPayload(histKey, { pos: -1 }))]), 'invalid_data', 'histórico pos negativa');
  expectRpcError(await push(u.token, profile, [itemChange('HISTORY', histKey, 0, historyPayload(histKey, { extra: true }))]), 'invalid_data', 'histórico campo extra');
  const noEntryVersion = historyPayload(histKey);
  delete noEntryVersion.entryUpdatedAt;
  expectRpcError(await push(u.token, profile, [itemChange('HISTORY', histKey, 0, noEntryVersion)]), 'invalid_data', 'histórico sem entryUpdatedAt');
  expectRpcError(await push(u.token, profile, [itemChange('HISTORY', histKey, 0, historyPayload(histKey, { completedAt: -1 }))]), 'invalid_data', 'histórico completedAt negativo');

  // Avaliações
  expectRpcError(await push(u.token, profile, [itemChange('RATING', ratingKey, 0, ratingPayload(ratingKey, 0))]), 'invalid_data', 'rating 0');
  expectRpcError(await push(u.token, profile, [itemChange('RATING', ratingKey, 0, ratingPayload(ratingKey, 3))]), 'invalid_data', 'rating 3');
  expectRpcError(await push(u.token, profile, [itemChange('RATING', ratingKey, 0, { value: 2 })]), 'invalid_data', 'rating sem title');
  expectRpcError(await push(u.token, profile, [itemChange('RATING', ratingKey, 0, ratingPayload(ratingKey, 2, { pin: '1' }))]), 'invalid_data', 'rating title com pin');

  // Lote: ref duplicada, >80 itens, kind desconhecido, lista inválida
  expectRpcError(
    await push(u.token, profile, [prefChange('audio', 0, 'en'), prefChange('audio', 0, 'en')]),
    'invalid_data',
    'refs duplicadas',
  );
  expectRpcError(
    await push(u.token, profile, Array.from({ length: 81 }, () => prefChange('audio', 0, 'en'))),
    'invalid_data',
    'lote >80',
  );
  expectRpcError(await push(u.token, profile, [itemChange('FOO', 'x', 0, {})]), 'invalid_data', 'kind desconhecido');
  expectRpcError(await rpc(u.token, 'cloud_push_changes', { p_profile_id: profile, p_changes: 'x' }), 'invalid_data', 'p_changes não-lista');
  expectRpcError(
    await push(u.token, profile, [{ ...prefChange('audio', 0, 'en'), extra: true }]),
    'invalid_data',
    'chave extra no change',
  );
  expectRpcError(
    await push(u.token, profile, [{ ...prefChange('audio', 0, 'en'), schema_version: 2 }]),
    'invalid_data',
    'change schema_version 2',
  );

  // Nada dos inválidos acima foi gravado.
  res = ok(await ownItems(u.token, `profile_id=eq.${profile}&select=kind,key`), 'itens após inválidos');
  assert.deepStrictEqual(res.json.map((r) => `${r.kind}|${r.key}`), [`PROFILE|${profile}`]);

  // Gêneros vazios são válidos (títulos sem gênero no catálogo), desde que lista.
  const p2 = uuid();
  const okSavedKey = key('val-saved-ok');
  res = ok(
    await push(u.token, p2, [
      profileChange(p2, 0, 'Bia'),
      itemChange('SAVED', okSavedKey, 0, savedPayload(okSavedKey, { genres: [] })),
    ]),
    'perfil + saved gêneros vazios',
  );
  const vP2 = res.json.applied[0].updated_at;
  const vSaved2 = res.json.applied[1].updated_at;
  assert.strictEqual(res.json.applied.length, 2);

  // Tombstone de item: payload nulo e deleted=true.
  const tKey = key('val-tomb');
  res = ok(
    await push(u.token, p2, [itemChange('SAVED', tKey, 0, savedPayload(tKey))]),
    'cria item para tombstone',
  );
  const vItem = res.json.applied[0].updated_at;
  expectRpcError(
    await push(u.token, p2, [{ ...tombstoneChange('SAVED', tKey, vItem), payload: { name: 'x' } }]),
    'invalid_data',
    'tombstone de item com payload',
  );
  res = ok(await push(u.token, p2, [tombstoneChange('SAVED', tKey, vItem)]), 'tombstone de item');
  assert.strictEqual(res.json.applied[0].deleted, true);
  assert.strictEqual(res.json.applied[0].payload, null);

  // Perfil tombstone: itens novos são ignorados (não gravam), mas ainda validados.
  res = ok(await push(u.token, p2, [tombstoneChange('PROFILE', p2, vP2)]), 'tombstone do perfil');
  assert.strictEqual(res.json.applied[0].deleted, true);
  const ignoredKey = key('val-ignored');
  res = ok(await push(u.token, p2, [itemChange('SAVED', ignoredKey, 0, savedPayload(ignoredKey))]), 'item em perfil tombstone');
  assert.strictEqual(res.json.applied.length, 0);
  assert.deepStrictEqual(res.json.conflicts, []);
  res = ok(await ownItems(u.token, `profile_id=eq.${p2}&doc_id=eq.${sha256(ignoredKey)}`), 'item ignorado');
  assert.deepStrictEqual(res.json, []);
  expectRpcError(
    await push(u.token, p2, [itemChange('SAVED', ignoredKey, 0, savedPayload(ignoredKey, { pin: '1' }))]),
    'invalid_data',
    'item inválido em perfil tombstone ainda é recusado',
  );

  // Trigger do banco também valida escritas administrativas (service_role).
  const triggerProfile = uuid();
  let ownerRes = await asOwner('POST', '/rest/v1/cloud_items', {
    user_id: u.uid,
    profile_id: triggerProfile,
    kind: 'PROFILE',
    doc_id: triggerProfile,
    key: triggerProfile,
    schema_version: 1,
    deleted: false,
    payload: { name: 'X', pin: '1234' },
  });
  expectRpcError(ownerRes, 'invalid_data', 'trigger rejeita pin mesmo via service_role');
  ownerRes = await asOwner('POST', '/rest/v1/cloud_items', {
    user_id: u.uid,
    profile_id: triggerProfile,
    kind: 'PROFILE',
    doc_id: triggerProfile,
    key: triggerProfile,
    schema_version: 2,
    deleted: false,
    payload: { name: 'X' },
  });
  expectRpcError(ownerRes, 'remote_schema', 'trigger rejeita schema_version 2');
  const triggerRows = ok(
    await asOwnerNoPrefer(
      'GET',
      `/rest/v1/cloud_items?user_id=eq.${u.uid}&profile_id=eq.${triggerProfile}&select=*`,
    ),
    'nenhuma linha do perfil do trigger deveria existir',
  );
  assert.deepStrictEqual(triggerRows.json, []);
});

test('updated_at: timestamp do servidor estritamente crescente por documento', async () => {
  const u = await createVerifiedUser('mono');
  const profile = uuid();

  let res = ok(await push(u.token, profile, [profileChange(profile, 0, 'Ana')]), 'perfil');
  const v1 = res.json.applied[0].updated_at;
  assert.ok(Number.isInteger(v1) && Math.abs(Date.now() - v1) < 15 * 60 * 1000, `updated_at fora do relógio: ${v1}`);

  res = ok(await push(u.token, profile, [profileChange(profile, v1, 'Ana 2')]), 'update perfil 1');
  const v2 = res.json.applied[0].updated_at;
  assert.ok(v2 > v1, `updated_at deveria crescer mesmo em updates imediatos: ${v1} -> ${v2}`);

  res = ok(await push(u.token, profile, [prefChange('audio', 0, 'en')]), 'pref create');
  const p1 = res.json.applied[0].updated_at;
  res = ok(await push(u.token, profile, [prefChange('audio', p1, 'pt')]), 'pref update');
  const p2 = res.json.applied[0].updated_at;
  assert.ok(p2 > p1, `updated_at da preferência deveria crescer: ${p1} -> ${p2}`);

  // Atualiza perfil e preferência no mesmo lote: cada documento avança sua versão.
  res = ok(
    await push(u.token, profile, [profileChange(profile, v2, 'Ana 3'), prefChange('audio', p2, 'es')]),
    'lote misto',
  );
  assert.strictEqual(res.json.applied.length, 2);
  const outByKind = Object.fromEntries(res.json.applied.map((a) => [a.kind, a.updated_at]));
  assert.ok(outByKind.PROFILE > v2);
  assert.ok(outByKind.PREFERENCE > p2);

  res = ok(await ownItems(u.token, `profile_id=eq.${profile}`), 'linhas finais');
  const rows = Object.fromEntries(res.json.map((r) => [r.kind, r]));
  assert.strictEqual(rows.PROFILE.payload.name, 'Ana 3');
  assert.strictEqual(rows.PREFERENCE.payload.value, 'es');
  assert.strictEqual(rows.PROFILE.updated_at, outByKind.PROFILE);
  assert.strictEqual(rows.PREFERENCE.updated_at, outByKind.PREFERENCE);
});

test('dispositivos: upsert, revogação, remoção, validação e isolamento', async () => {
  const x = await createVerifiedUser('dev-x');
  const y = await createVerifiedUser('dev-y');

  let res = ok(await upsertDevice(x.token, 'dev-1', 'Celular', 'phone'), 'upsert device');
  let device = res.json;
  assert.strictEqual(device.device_id, 'dev-1');
  assert.strictEqual(device.platform, 'phone');
  assert.strictEqual(device.revoked, false);
  assert.ok(Number.isInteger(device.created_at) && device.created_at > 0);
  assert.ok(Number.isInteger(device.updated_at) && device.updated_at > 0);

  await sleep(3);
  res = ok(await upsertDevice(x.token, 'dev-1', 'Celular novo', 'phone'), 'update device');
  assert.strictEqual(res.json.label, 'Celular novo');
  assert.strictEqual(res.json.created_at, device.created_at);
  assert.ok(res.json.updated_at > device.updated_at, 'updated_at do dispositivo deve crescer');
  const vDevice = res.json.updated_at;

  res = ok(await ownDevices(x.token, 'select=*'), 'lista devices X');
  assert.strictEqual(res.json.length, 1);

  expectRpcError(await upsertDevice(x.token, 'dev-2', 'TV', 'tablet'), 'invalid_device', 'plataforma inválida');
  expectRpcError(await upsertDevice(x.token, 'dev-2', '', 'tv'), 'invalid_device', 'label vazio');
  expectRpcError(await upsertDevice(x.token, 'dev-2', 'x'.repeat(61), 'tv'), 'invalid_device', 'label >60');
  expectRpcError(await upsertDevice(x.token, 'x'.repeat(201), 'TV', 'tv'), 'invalid_device', 'device_id >200');

  res = ok(await revokeDevice(x.token, 'dev-1'), 'revoke device');
  res = ok(await ownDevices(x.token, 'device_id=eq.dev-1'), 'device revogado');
  assert.strictEqual(res.json[0].revoked, true);
  assert.ok(res.json[0].updated_at > vDevice, 'revogação deve avançar updated_at');

  ok(await revokeDevice(x.token, 'nao-existe'), 'revoke inexistente é idempotente');

  res = ok(await removeDevice(x.token, 'dev-1'), 'remove device');
  res = ok(await ownDevices(x.token, 'device_id=eq.dev-1'), 'device removido');
  assert.deepStrictEqual(res.json, []);
  expectRpcError(await removeDevice(x.token, ''), 'invalid_device', 'remove vazio');
  expectRpcError(await revokeDevice(x.token, ''), 'invalid_device', 'revoke vazio');

  // Isolamento: mesmo device_id em contas diferentes não se mistura.
  ok(await upsertDevice(x.token, 'shared-device', 'X', 'phone'), 'X upsert shared');
  ok(await upsertDevice(y.token, 'shared-device', 'Y', 'tv'), 'Y upsert shared');
  res = ok(await ownDevices(y.token, `user_id=eq.${x.uid}`), 'Y tentando ver devices de X');
  assert.deepStrictEqual(res.json, []);

  ok(await revokeDevice(y.token, 'shared-device'), 'Y revoga shared');
  res = ok(await ownDevices(x.token, 'device_id=eq.shared-device'), 'X shared intacto');
  assert.strictEqual(res.json[0].label, 'X');
  assert.strictEqual(res.json[0].revoked, false);
  res = ok(await ownDevices(y.token, 'device_id=eq.shared-device'), 'Y shared revogado');
  assert.strictEqual(res.json[0].revoked, true);

  ok(await removeDevice(y.token, 'shared-device'), 'Y remove shared');
  res = ok(await ownDevices(x.token, 'device_id=eq.shared-device'), 'X shared após remoção de Y');
  assert.strictEqual(res.json.length, 1);

  // Revogar o dispositivo encerra também a sessão Auth daquele aparelho (refresh token
  // inválido); a sessão de outro aparelho/da conta continua funcionando.
  const authDevice = `inst-${uuid()}`;
  const deviceSignIn = ok(
    await signInNetcine(x.email, PASSWORD, authDevice, 'Phone', '1.2.3'),
    'login Auth do dispositivo a revogar',
  );
  const deviceRefresh = deviceSignIn.json.refresh_token;
  const otherSignIn = ok(
    await signInNetcine(x.email, PASSWORD, `inst-${uuid()}`, 'Phone', '1.2.3'),
    'login Auth de outro dispositivo',
  );
  const otherRefresh = otherSignIn.json.refresh_token;
  assert.ok(deviceRefresh && otherRefresh);
  ok(await upsertDevice(x.token, authDevice, 'Celular', 'phone'), 'upsert auth device');
  ok(await revokeDevice(x.token, authDevice), 'revoke auth device');

  const revokedRefresh = await request('POST', '/auth/v1/token?grant_type=refresh_token', {
    token: ANON,
    key: ANON,
    body: { refresh_token: deviceRefresh },
  });
  assert.ok(
    revokedRefresh.status >= 400,
    `refresh token do aparelho revogado deveria falhar: ${revokedRefresh.status} ${revokedRefresh.text}`,
  );
  const otherRefreshed = ok(
    await request('POST', '/auth/v1/token?grant_type=refresh_token', {
      token: ANON,
      key: ANON,
      body: { refresh_token: otherRefresh },
    }),
    'refresh token de outro aparelho continua valendo',
  );
  assert.ok(otherRefreshed.json.access_token);
});

test('exclusão: delete_account_data e delete_account apagam dados, Auth e cascata', async () => {
  // 1) delete_account_data: apaga dados da conta, mantém o usuário Auth.
  const d = await createVerifiedUser('del-data');
  const pD = uuid();
  ok(await push(d.token, pD, [profileChange(pD, 0, 'Ana'), prefChange('audio', 0, 'en')]), 'push D');
  ok(await upsertDevice(d.token, 'dev-d', 'Celular', 'phone'), 'device D');
  assert.ok((await ownerCount(d.uid, 'cloud_items')) >= 2);
  ok(await deleteAccountData(d.token), 'delete_account_data');
  assert.strictEqual(await ownerCount(d.uid, 'cloud_items'), 0);
  assert.strictEqual(await ownerCount(d.uid, 'cloud_devices'), 0);
  assert.strictEqual(await ownerCount(d.uid, 'cloud_accounts'), 0);
  ok(await asUser(d.token, 'GET', '/auth/v1/user'), 'usuário Auth permanece após delete_account_data');
  ok(await signInReq(d.email, PASSWORD), 'login permanece após delete_account_data');

  // 2) delete_account: apaga dados, auth.users e libera o e-mail para novo cadastro.
  const e = await createVerifiedUser('del-acc');
  const pE = uuid();
  ok(await push(e.token, pE, [profileChange(pE, 0, 'Eva')]), 'push E');
  ok(await upsertDevice(e.token, 'dev-e', 'TV', 'tv'), 'device E');
  ok(await deleteAccount(e.token), 'delete_account');
  assert.strictEqual(await ownerCount(e.uid, 'cloud_items'), 0);
  assert.strictEqual(await ownerCount(e.uid, 'cloud_devices'), 0);
  assert.strictEqual(await ownerCount(e.uid, 'cloud_accounts'), 0);
  const userAfter = await asUser(e.token, 'GET', '/auth/v1/user');
  assert.ok([401, 403].includes(userAfter.status), `token antigo deveria falhar: ${userAfter.status} ${userAfter.text}`);
  const adminAfter = await adminGetUser(e.uid);
  assert.ok([404, 400].includes(adminAfter.status), `usuário Auth deveria sumir: ${adminAfter.status} ${adminAfter.text}`);
  const loginAfter = await signInReq(e.email, PASSWORD);
  assert.strictEqual(loginAfter.status, 400, `login após exclusão deveria falhar: ${loginAfter.text}`);
  assert.ok(/invalid_credentials|invalid login credentials/i.test(loginAfter.text), loginAfter.text);

  const reSignup = ok(await signUp(e.email, PASSWORD), 'recadastro com mesmo e-mail');
  assert.ok(reSignup.json.user && reSignup.json.user.id !== e.uid, 'novo cadastro deve gerar outro UID');

  // 3) B não apaga dados de A.
  const f = await createVerifiedUser('del-vitima');
  const g = await createVerifiedUser('del-intruso');
  const pF = uuid();
  ok(await push(f.token, pF, [profileChange(pF, 0, 'Vítima')]), 'push F');
  ok(await deleteAccountData(g.token), 'G apaga apenas os próprios dados');
  assert.strictEqual(await ownerCount(f.uid, 'cloud_items'), 1);
  ok(await deleteAccount(g.token), 'G apaga a própria conta');
  assert.strictEqual(await ownerCount(f.uid, 'cloud_items'), 1);
  ok(await pushState(f.token, pF, [{ kind: 'PROFILE', doc_id: pF }]), 'F continua intacto');
});

test('auth OTP: /otp + /verify com código de 6 dígitos, sem senha, sem reutilização', async () => {
  const email = uniqueEmail('otp');
  const otpReq = await request('POST', '/auth/v1/otp', {
    token: ANON,
    key: ANON,
    body: { email, create_user: true },
  });
  ok(otpReq, 'solicita OTP');

  const link = ok(
    await asOwner('POST', '/auth/v1/admin/generate_link', { type: 'magiclink', email }),
    'gera OTP de teste',
  );
  const otp = String((link.json && link.json.email_otp) || '');
  assert.ok(/^\d{6}$/.test(otp), `OTP deveria ter 6 dígitos: ${link.text}`);

  const wrongCode = otp === '000000' ? '111111' : '000000';
  const bad = await request('POST', '/auth/v1/verify', {
    token: ANON,
    key: ANON,
    body: { type: 'email', email, token: wrongCode },
  });
  assert.ok(bad.status >= 400 && bad.status < 500, `código errado deveria falhar: ${bad.status} ${bad.text}`);
  assert.ok(!bad.text.includes('access_token'), 'código errado não pode devolver sessão');

  const verified = ok(
    await request('POST', '/auth/v1/verify', {
      token: ANON,
      key: ANON,
      body: { type: 'email', email, token: otp },
    }),
    'verifica OTP',
  );
  assert.ok(verified.json && verified.json.access_token, 'OTP deveria iniciar sessão');
  assert.strictEqual(verified.json.user.email, email);
  assert.ok(verified.json.user.email_confirmed_at, 'OTP confirma o e-mail');
  const uid = verified.json.user.id;

  const reused = await request('POST', '/auth/v1/verify', {
    token: ANON,
    key: ANON,
    body: { type: 'email', email, token: otp },
  });
  assert.ok(reused.status >= 400 && reused.status < 500, 'OTP não pode ser reutilizado');

  // Novo código para a mesma conta entra de novo nela (login sem senha).
  const link2 = ok(
    await asOwner('POST', '/auth/v1/admin/generate_link', { type: 'magiclink', email }),
    'gera novo OTP',
  );
  const otp2 = String(link2.json && link2.json.email_otp);
  const verified2 = ok(
    await request('POST', '/auth/v1/verify', {
      token: ANON,
      key: ANON,
      body: { type: 'email', email, token: otp2 },
    }),
    'login por OTP',
  );
  assert.strictEqual(verified2.json.user.id, uid);
  assert.ok(!verified.json.access_token.includes(otp), 'token de sessão não carrega o código');
});

test('aviso de novo login: 1º dispositivo registra sem alerta; repetido não avisa; desconhecido enfileira', async () => {
  const created = await createVerifiedUser('login-alert');

  // O cadastro de teste não envia o User-Agent do app: entra como dispositivo "other"
  // (sem aviso, pois é a primeira sessão). Limpamos para testar o 1º login do app.
  await ok(
    await asOwner('DELETE', `/rest/v1/cloud_login_devices?user_id=eq.${created.uid}`),
    'limpa dispositivo do cadastro de teste',
  );
  await ok(
    await asOwner('DELETE', `/rest/v1/cloud_login_alerts?user_id=eq.${created.uid}`),
    'limpa avisos do cadastro de teste',
  );
  assert.strictEqual(await ownerCount(created.uid, 'cloud_login_devices'), 0);
  assert.strictEqual(await ownerCount(created.uid, 'cloud_login_alerts'), 0);

  const deviceA = `inst-${uuid()}`;
  const deviceB = `inst-${uuid()}`;
  const deviceC = `inst-${uuid()}`;

  // Primeiro login vindo do app (dispositivo A): registra como conhecido, sem alerta.
  ok(await signInNetcine(created.email, PASSWORD, deviceA, 'Phone', '1.2.2'), 'login dispositivo A');
  let devices = await ownerRows(created.uid, 'cloud_login_devices');
  assert.strictEqual(devices.length, 1);
  assert.strictEqual(devices[0].device_key, `phone:${deviceA}`);
  assert.strictEqual(devices[0].platform, 'phone');
  assert.strictEqual(devices[0].app_version, '1.2.2');
  assert.strictEqual(await ownerCount(created.uid, 'cloud_login_alerts'), 0, '1º dispositivo não gera aviso');

  // Repetir login no mesmo aparelho não gera aviso nem duplica dispositivo.
  ok(await signInNetcine(created.email, PASSWORD, deviceA, 'Phone', '1.2.3'), 'login repetido A');
  devices = await ownerRows(created.uid, 'cloud_login_devices');
  assert.strictEqual(devices.length, 1);
  assert.strictEqual(devices[0].app_version, '1.2.2');
  assert.strictEqual(await ownerCount(created.uid, 'cloud_login_alerts'), 0, 'aparelho conhecido não gera aviso');

  // Dispositivo desconhecido B: registra e enfileira exatamente um aviso pendente.
  ok(await signInNetcine(created.email, PASSWORD, deviceB, 'Phone', '1.2.3'), 'login dispositivo B');
  let alerts = await ownerRows(created.uid, 'cloud_login_alerts');
  assert.strictEqual(alerts.length, 1, 'dispositivo novo deveria gerar 1 aviso');
  assert.strictEqual(alerts[0].status, 'pending');
  assert.strictEqual(alerts[0].device_key, `phone:${deviceB}`);
  assert.strictEqual(alerts[0].platform, 'phone');
  assert.strictEqual(alerts[0].app_version, '1.2.3');
  assert.ok(alerts[0].created_at, 'aviso deve ter data/hora do servidor');
  assert.ok(alerts[0].session_id, 'aviso deve apontar a sessão de origem');
  assert.strictEqual(alerts[0].attempts, 0);

  // Login novamente no B ou no A não cria novos avisos.
  ok(await signInNetcine(created.email, PASSWORD, deviceB, 'Phone', '1.2.3'), 'login repetido B');
  ok(await signInNetcine(created.email, PASSWORD, deviceA, 'Phone', '1.2.3'), 'login repetido A 2');
  assert.strictEqual(await ownerCount(created.uid, 'cloud_login_alerts'), 1);

  // TV com instalação própria é outro dispositivo.
  ok(await signInNetcine(created.email, PASSWORD, deviceC, 'TV', '0.4.2'), 'login dispositivo C (TV)');
  alerts = await ownerRows(created.uid, 'cloud_login_alerts');
  assert.strictEqual(alerts.length, 2);
  const tvAlert = alerts.find((a) => a.device_key === `tv:${deviceC}`);
  assert.ok(tvAlert, 'alerta da TV deveria existir');
  assert.strictEqual(tvAlert.platform, 'tv');
  assert.strictEqual(tvAlert.app_version, '0.4.2');
  assert.strictEqual(tvAlert.device_name, null, 'User-Agent antigo não envia nome do aparelho');
  assert.strictEqual(tvAlert.device_model, null, 'User-Agent antigo não envia modelo');

  // App novo envia nome configurado e modelo real em base64url no User-Agent.
  const deviceD = `inst-${uuid()}`;
  const deviceName = 'POCO X7 Pro';
  const deviceModel = 'Xiaomi 2412DPC0AG';
  ok(
    await signInNetcine(created.email, PASSWORD, deviceD, 'Phone', '1.2.3', {
      name: deviceName,
      model: deviceModel,
    }),
    'login dispositivo D com nome/modelo',
  );
  alerts = await ownerRows(created.uid, 'cloud_login_alerts');
  assert.strictEqual(alerts.length, 3);
  const detailAlert = alerts.find((a) => a.device_key === `phone:${deviceD}`);
  assert.ok(detailAlert, 'alerta com detalhes deveria existir');
  assert.strictEqual(detailAlert.platform, 'phone');
  assert.strictEqual(detailAlert.device_name, deviceName);
  assert.strictEqual(detailAlert.device_model, deviceModel);
  assert.strictEqual(detailAlert.app_version, '1.2.3');
  assert.ok('ip' in detailAlert, 'alerta deve ter a coluna ip (mesmo que nula)');

  // TV com nome configurado e modelo real.
  const deviceE = `inst-${uuid()}`;
  ok(
    await signInNetcine(created.email, PASSWORD, deviceE, 'TV', '0.4.3', {
      name: 'Sala',
      model: 'TCL 55C655',
    }),
    'login TV com nome/modelo',
  );
  alerts = await ownerRows(created.uid, 'cloud_login_alerts');
  const tvDetailAlert = alerts.find((a) => a.device_key === `tv:${deviceE}`);
  assert.ok(tvDetailAlert, 'alerta da TV nova deveria existir');
  assert.strictEqual(tvDetailAlert.platform, 'tv');
  assert.strictEqual(tvDetailAlert.device_name, 'Sala');
  assert.strictEqual(tvDetailAlert.device_model, 'TCL 55C655');

  // Base64url com bytes inválidos em UTF-8 não pode quebrar o login nem o gatilho.
  const deviceF = `inst-${uuid()}`;
  const badB64 = Buffer.from([0xff, 0xfe, 0xfd]).toString('base64url');
  ok(
    await signInReq(
      created.email,
      PASSWORD,
      `Netcine/1.2.3 (Android Phone; ${deviceF}; name=${badB64}; model=${b64url('Modelo X')})`,
    ),
    'login com base64url inválido',
  );
  alerts = await ownerRows(created.uid, 'cloud_login_alerts');
  const fallbackAlert = alerts.find((a) => a.device_key === `phone:${deviceF}`);
  assert.ok(fallbackAlert, 'alerta deveria existir mesmo com nome inválido');
  assert.strictEqual(fallbackAlert.device_name, null);
  assert.strictEqual(fallbackAlert.device_model, 'Modelo X');

  // User-Agent fora do formato Netcine (web, malformado) NÃO escapa do aviso:
  // vira dispositivo "other" (hash do UA, versão "unknown") e gera alerta na 1ª vez.
  ok(await signInReq(created.email, PASSWORD, 'Mozilla/5.0 (Linux; Android 15)'), 'login web alerta');
  alerts = await ownerRows(created.uid, 'cloud_login_alerts');
  const webAlert = alerts.find((a) => a.platform === 'other');
  assert.ok(webAlert, 'login com UA fora do padrão deveria gerar aviso');
  assert.ok(webAlert.device_key.startsWith('other:'), 'device_key de UA desconhecido usa hash');
  assert.strictEqual(webAlert.app_version, 'unknown');
  assert.strictEqual(webAlert.device_name, null);
  assert.strictEqual(webAlert.device_model, null);

  // Repetir o mesmo UA fora do padrão não duplica o aviso.
  ok(await signInReq(created.email, PASSWORD, 'Mozilla/5.0 (Linux; Android 15)'), 'login web repetido');
  assert.strictEqual(await ownerCount(created.uid, 'cloud_login_alerts'), 6);

  ok(await signInReq(created.email, PASSWORD, 'Netcine/1.2.2 (Android Phone; invalido) extra'), 'UA malformado alerta');
  ok(await signInReq(created.email, PASSWORD, `Netcine/1.2.2 (Android Phone; ${deviceF}; name=%%%; model=***)`), 'UA inválido alerta');
  assert.strictEqual(await ownerCount(created.uid, 'cloud_login_alerts'), 8);
  assert.strictEqual(await ownerCount(created.uid, 'cloud_login_devices'), 9);

  // Usuário autenticado não lê nem altera a fila/gatilho diretamente.
  const token = ok(await signInNetcine(created.email, PASSWORD, deviceA), 'token do usuário').json.access_token;
  const readAlerts = await asUser(token, 'GET', '/rest/v1/cloud_login_alerts');
  assert.ok(
    [401, 403].includes(readAlerts.status) ||
      (readAlerts.ok && Array.isArray(readAlerts.json) && readAlerts.json.length === 0),
    `usuário não deve ler avisos: ${readAlerts.status} ${readAlerts.text}`,
  );
  const readDevices = await asUser(token, 'GET', '/rest/v1/cloud_login_devices');
  assert.ok(
    [401, 403].includes(readDevices.status) ||
      (readDevices.ok && Array.isArray(readDevices.json) && readDevices.json.length === 0),
    `usuário não deve ler dispositivos de login: ${readDevices.status} ${readDevices.text}`,
  );
  const insertAlert = await asUser(token, 'POST', '/rest/v1/cloud_login_alerts', {
    user_id: created.uid,
    device_key: 'phone:forjado',
    platform: 'phone',
    app_version: '0.0.1',
  });
  assert.ok(
    [401, 403, 404].includes(insertAlert.status),
    `usuário não deve inserir aviso: ${insertAlert.status} ${insertAlert.text}`,
  );

  // Excluir a conta remove dispositivos e avisos em cascata.
  ok(await adminDeleteUser(created.uid), 'admin apaga conta');
  assert.strictEqual(await ownerCount(created.uid, 'cloud_login_alerts'), 0);
  assert.strictEqual(await ownerCount(created.uid, 'cloud_login_devices'), 0);
});

test('account lookup: RPC só com service_role, indica conta com senha e limita consultas por e-mail', async () => {
  const email = uniqueEmail('lookup');
  const ipHash = sha256(`ip-${RUN}-lookup`);

  denied(
    await asAnon('POST', '/rest/v1/rpc/cloud_account_lookup', {
      p_email: email,
      p_ip_hash: ipHash,
    }),
    'lookup anon',
  );

  const absent = ok(
    await asOwner('POST', '/rest/v1/rpc/cloud_account_lookup', {
      p_email: email,
      p_ip_hash: ipHash,
    }),
    'lookup ausente',
  );
  assert.strictEqual(absent.json.exists, false);
  assert.strictEqual(absent.json.has_password, false);
  assert.strictEqual(absent.json.has_google, false);

  const created = ok(await adminCreateUser(email, PASSWORD, true), 'admin cria conta lookup').json;
  try {
    const found = ok(
      await asOwner('POST', '/rest/v1/rpc/cloud_account_lookup', {
        p_email: created.email || email,
        p_ip_hash: ipHash,
      }),
      'lookup existente',
    );
    assert.deepStrictEqual(found.json, {
      exists: true,
      has_password: true,
      has_google: false,
    });

    // Duas consultas já foram feitas para o mesmo e-mail; mais oito fecham o limite de 10/hora.
    for (let i = 0; i < 8; i += 1) {
      ok(
        await asOwner('POST', '/rest/v1/rpc/cloud_account_lookup', {
          p_email: email,
          p_ip_hash: ipHash,
        }),
        `lookup dentro do limite ${i + 3}`,
      );
    }
    const limited = await asOwner('POST', '/rest/v1/rpc/cloud_account_lookup', {
      p_email: email,
      p_ip_hash: ipHash,
    });
    expectRpcError(limited, 'rate_limited', 'lookup acima do limite');
  } finally {
    ok(await adminDeleteUser(created.id), 'admin apaga conta lookup');
  }
});

// ------------------------------------------------------------------ execução

async function main() {
  let failed = 0;
  for (const t of tests) {
    try {
      await t.fn();
      console.log(`ok - ${t.name}`);
    } catch (err) {
      failed += 1;
      console.error(`not ok - ${t.name}`);
      console.error(String(err && err.stack ? err.stack : err).split('\n').slice(0, 8).join('\n'));
    }
  }
  console.log(`\n${tests.length - failed}/${tests.length} testes passaram (${RUN}).`);
  if (failed > 0) process.exit(1);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
