/*
 * Testes de segurança (regras Firestore) e de autenticação (Auth) do Netcine
 * contra o Firebase Emulator Suite. Execute com os emuladores ativos:
 *   npx -y firebase-tools@latest emulators:exec --only auth,firestore \
 *     --project demo-netcine "node firebase-tests/run.js"
 *
 * Nenhuma credencial real é usada: projeto `demo-*`, e-mails aleatórios em example.com.
 */
'use strict';

const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const assert = require('assert');

const {
  initializeTestEnvironment,
  assertSucceeds,
  assertFails,
} = require('@firebase/rules-unit-testing');

const {
  initializeApp,
  deleteApp,
} = require('firebase/app');

const {
  getAuth,
  connectAuthEmulator,
  createUserWithEmailAndPassword,
  signInWithEmailAndPassword,
  signOut,
  sendEmailVerification,
  sendPasswordResetEmail,
  deleteUser,
} = require('firebase/auth');

const {
  getFirestore,
  connectFirestoreEmulator,
  doc,
  setDoc,
  getDoc,
  updateDoc,
  deleteDoc,
  serverTimestamp,
  Timestamp,
  collection,
  addDoc,
  getDocs,
} = require('firebase/firestore');

const PROJECT_ID = 'demo-netcine';
const HOST = '127.0.0.1';
const FIRESTORE_PORT = 8080;
const AUTH_PORT = 9099;

const UID_A = 'contaTesteA';
const UID_B = 'contaTesteB';
const PROFILE_ID = '11111111-2222-4333-8444-555555555555';
const PROFILE_ID_2 = '22222222-3333-4444-8555-666666666666';

const sha256 = (v) => crypto.createHash('sha256').update(v, 'utf8').digest('hex');

const results = [];

async function test(name, fn) {
  try {
    await fn();
    results.push({ name, ok: true });
    console.log(`OK   ${name}`);
  } catch (error) {
    results.push({ name, ok: false, error });
    console.error(`FAIL ${name}\n     ${error && error.message ? error.message : error}`);
  }
}

// O contexto de regras já devolve uma instância do Firestore ligada ao emulador
// com o token do usuário (ou sem autenticação); não passar por getFirestore().
function firestoreFor(uid, emailVerified = true) {
  // As regras exigem request.auth.token.email_verified == true (gate de verificação).
  return testEnv.authenticatedContext(uid, { email_verified: emailVerified }).firestore();
}

function anonFirestore() {
  return testEnv.unauthenticatedContext().firestore();
}

function profilePath(uid, profileId = PROFILE_ID) {
  return `users/${uid}/profiles/${profileId}`;
}

function itemPath(uid, collection, key, profileId = PROFILE_ID) {
  const id = collection === 'preferences' ? key : sha256(key);
  return `users/${uid}/profiles/${profileId}/${collection}/${id}`;
}

function profileDoc(uid, extra = {}, profileId = PROFILE_ID) {
  return {
    schemaVersion: 1,
    key: profileId,
    deleted: false,
    updatedAt: serverTimestamp(),
    name: 'Maria',
    ...extra,
  };
}

function base(uid, collection, key, extra = {}, profileId = PROFILE_ID) {
  return {
    schemaVersion: 1,
    key,
    deleted: false,
    updatedAt: serverTimestamp(),
    ...extra,
  };
}

function savedFields(extra = {}) {
  return {
    id: 'tt1234567',
    type: 'movie',
    name: 'Filme de Teste',
    genres: ['Ação', 'Drama'],
    ...extra,
  };
}

function historyFields(extra = {}) {
  return {
    id: 'tt1234567',
    type: 'series',
    name: 'Série de Teste',
    genres: ['Drama'],
    season: 1,
    episode: 2,
    epTitle: 'Episódio',
    pos: 1000,
    dur: 2000,
    t: 1700000000000,
    done: false,
    videoId: 'video-1',
    entryUpdatedAt: 1700000000000,
    ...extra,
  };
}

async function putProfile(uid, profileId = PROFILE_ID, extra = {}) {
  const db = firestoreFor(uid);
  await assertSucceeds(setDoc(doc(db, profilePath(uid, profileId)), profileDoc(uid, extra, profileId)));
}

let testEnv;
let authApp;
let auth;

async function runFirestoreTests() {
  const KEY_HIST = 'imdb:tt1234567|s1|e2';
  const KEY_SAVED = 'imdb:tt1234567';
  const KEY_RATING = 'imdb:tt7654321';
  const KEY_TRAILER = 'imdb:tt9999999';

  await test('regras: sem autenticação não lê nem escreve', async () => {
    const db = anonFirestore();
    await assertFails(getDoc(doc(db, profilePath(UID_A))));
    await assertFails(setDoc(doc(db, profilePath(UID_A)), profileDoc(UID_A)));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'saved', KEY_SAVED)), base(UID_A, 'saved', KEY_SAVED, savedFields())));
    await assertFails(getDoc(doc(db, `users/${UID_A}/devices/dev-1`)));
  });

  await test('regras: dono cria/atualiza/lê perfil; outra conta é bloqueada', async () => {
    await putProfile(UID_A);
    const dbA = firestoreFor(UID_A);
    const dbB = firestoreFor(UID_B);
    await assertSucceeds(getDoc(doc(dbA, profilePath(UID_A))));
    await assertFails(getDoc(doc(dbB, profilePath(UID_A))));
    await assertFails(setDoc(doc(dbB, profilePath(UID_A)), profileDoc(UID_B)));
    // Cada conta só cria/lê o próprio caminho.
    await assertSucceeds(setDoc(doc(dbB, profilePath(UID_B)), profileDoc(UID_B)));
    await assertSucceeds(getDoc(doc(dbB, profilePath(UID_B))));
    // O dono pode atualizar o próprio perfil (updatedAt novo do servidor).
    await assertSucceeds(setDoc(doc(dbA, profilePath(UID_A)), profileDoc(UID_A, { name: 'Maria Clara' })));
    // B pode ter um segundo perfil próprio, mas continua sem acesso ao caminho de A.
    const dbB2 = firestoreFor(UID_B);
    await assertSucceeds(setDoc(doc(dbB2, profilePath(UID_B, PROFILE_ID_2)), profileDoc(UID_B, {}, PROFILE_ID_2)));
    await assertSucceeds(getDoc(doc(dbB2, profilePath(UID_B, PROFILE_ID_2))));
    await assertFails(getDoc(doc(dbB2, profilePath(UID_A))));
  });

  await test('regras: validações do perfil (tamanho, tipo, campos extras, PIN, imutáveis, tombstone)', async () => {
    const db = firestoreFor(UID_A);
    const otherProfile = '33333333-4444-4555-8666-777777777777';
    const ref = doc(db, profilePath(UID_A, otherProfile));

    await assertFails(setDoc(ref, profileDoc(UID_A, { name: '' }, otherProfile)));
    await assertFails(setDoc(ref, profileDoc(UID_A, { name: 'x'.repeat(21) }, otherProfile)));
    await assertFails(setDoc(ref, profileDoc(UID_A, { pin: '1234' }, otherProfile)));
    await assertFails(setDoc(ref, profileDoc(UID_A, { schemaVersion: 2 }, otherProfile)));
    await assertFails(setDoc(ref, profileDoc(UID_A, { key: PROFILE_ID }, otherProfile)));
    await assertFails(setDoc(ref, profileDoc(UID_A, { updatedAt: Timestamp.fromMillis(1700000000000) }, otherProfile)));
    await assertFails(setDoc(ref, profileDoc(UID_A, { name: null }, otherProfile)));

    await assertSucceeds(setDoc(ref, profileDoc(UID_A, {}, otherProfile)));
    // Imutáveis em update.
    await assertFails(setDoc(ref, profileDoc(UID_A, { key: PROFILE_ID }, otherProfile)));
    await assertFails(setDoc(ref, profileDoc(UID_A, { schemaVersion: 2 }, otherProfile)));
    // Tombstone: apenas campos comuns; com name é recusado.
    await assertFails(setDoc(ref, {
      schemaVersion: 1,
      key: otherProfile,
      deleted: true,
      updatedAt: serverTimestamp(),
      name: 'Maria',
    }));
    await assertSucceeds(setDoc(ref, {
      schemaVersion: 1,
      key: otherProfile,
      deleted: true,
      updatedAt: serverTimestamp(),
    }));
    // Recriar depois do tombstone conhecido é permitido pela regra de conteúdo.
    await assertSucceeds(setDoc(ref, profileDoc(UID_A, { name: 'Nova' }, otherProfile)));
    await assertSucceeds(deleteDoc(ref));
    // UUID inválido no caminho.
    await assertFails(setDoc(doc(db, profilePath(UID_A, 'nao-e-uuid')), profileDoc(UID_A, {}, 'nao-e-uuid')));
  });

  await test('regras: histórico válido, limites, PIN rejeitado e tombstone', async () => {
    const db = firestoreFor(UID_A);
    const ref = doc(db, itemPath(UID_A, 'history', KEY_HIST));
    const hist = (extra = {}) => base(UID_A, 'history', KEY_HIST, historyFields(extra));

    await assertFails(setDoc(ref, hist({ pin: '1234' })));
    await assertFails(setDoc(ref, hist({ salt: 'abc' })));
    await assertFails(setDoc(ref, hist({ done: 'sim' })));
    await assertFails(setDoc(ref, hist({ season: -1 })));
    await assertFails(setDoc(ref, hist({ episode: 10001 })));
    await assertFails(setDoc(ref, hist({ pos: -5 })));
    await assertFails(setDoc(ref, hist({ entryUpdatedAt: -1 })));
    await assertFails(setDoc(ref, hist({ genres: new Array(21).fill('Drama') })));
    await assertFails(setDoc(ref, hist({ genres: ['x'.repeat(61)] })));
    await assertFails(setDoc(ref, hist({ genres: [''] })));
    await assertFails(setDoc(ref, hist({ poster: 'x'.repeat(801) })));
    const missingEntryUpdated = hist();
    delete missingEntryUpdated.entryUpdatedAt;
    await assertFails(setDoc(ref, missingEntryUpdated));
    const missingDone = hist();
    delete missingDone.done;
    await assertFails(setDoc(ref, missingDone));
    // docId que não é SHA-256 hex.
    await assertFails(setDoc(doc(db, `users/${UID_A}/profiles/${PROFILE_ID}/history/curto`), hist()));

    await assertSucceeds(setDoc(ref, hist()));
    await assertSucceeds(getDoc(doc(firestoreFor(UID_A), itemPath(UID_A, 'history', KEY_HIST))));
    await assertFails(getDoc(doc(firestoreFor(UID_B), itemPath(UID_A, 'history', KEY_HIST))));
    // Imutabilidade de key/schemaVersion.
    await assertFails(setDoc(ref, base(UID_A, 'history', 'imdb:tt0000001|s1|e1', historyFields())));
    // Atualização normal.
    await assertSucceeds(setDoc(ref, hist({ done: true, completedAt: 1700000005000, pos: 2000 })));
    // Tombstone sem campos de payload.
    await assertFails(setDoc(ref, {
      schemaVersion: 1,
      key: KEY_HIST,
      deleted: true,
      updatedAt: serverTimestamp(),
      done: true,
    }));
    await assertSucceeds(setDoc(ref, {
      schemaVersion: 1,
      key: KEY_HIST,
      deleted: true,
      updatedAt: serverTimestamp(),
    }));
  });

  await test('regras: salvos, trailers e avaliações', async () => {
    const db = firestoreFor(UID_A);
    const savedRef = doc(db, itemPath(UID_A, 'saved', KEY_SAVED));
    await assertFails(setDoc(savedRef, base(UID_A, 'saved', KEY_SAVED, savedFields({ pin: '1' }))));
    // Gêneros vazios são válidos (títulos sem gênero no catálogo), mas precisam ser lista.
    await assertSucceeds(setDoc(savedRef, base(UID_A, 'saved', KEY_SAVED, savedFields({ genres: [] }))));
    await assertFails(setDoc(savedRef, base(UID_A, 'saved', KEY_SAVED, savedFields({ genres: 'Drama' }))));
    await assertFails(setDoc(savedRef, base(UID_A, 'saved', KEY_SAVED, savedFields({ name: '' }))));
    await assertFails(setDoc(savedRef, base(UID_A, 'saved', KEY_SAVED, savedFields({ id: 'x'.repeat(201) }))));
    const missingGenres = base(UID_A, 'saved', KEY_SAVED, savedFields());
    delete missingGenres.genres;
    await assertFails(setDoc(savedRef, missingGenres));
    await assertSucceeds(setDoc(savedRef, base(UID_A, 'saved', KEY_SAVED, savedFields({ poster: 'https://img.example/a.jpg' }))));
    await assertFails(getDoc(doc(firestoreFor(UID_B), itemPath(UID_A, 'saved', KEY_SAVED))));
    await assertSucceeds(setDoc(savedRef, {
      schemaVersion: 1,
      key: KEY_SAVED,
      deleted: true,
      updatedAt: serverTimestamp(),
    }));

    const trailerRef = doc(db, itemPath(UID_A, 'trailers', KEY_TRAILER));
    await assertSucceeds(setDoc(trailerRef, base(UID_A, 'trailer', KEY_TRAILER, savedFields())));

    const ratingRef = doc(db, itemPath(UID_A, 'ratings', KEY_RATING));
    const rating = (extra = {}) => base(UID_A, 'ratings', KEY_RATING, {
      value: 2,
      title: savedFields(),
      ...extra,
    });
    await assertSucceeds(setDoc(ratingRef, rating()));
    await assertFails(setDoc(ratingRef, rating({ value: 3 })));
    await assertFails(setDoc(ratingRef, rating({ value: '2' })));
    await assertFails(setDoc(ratingRef, rating({ value: 0 })));
    await assertFails(setDoc(ratingRef, rating({ title: { ...savedFields(), pin: '1' } })));
    await assertFails(setDoc(ratingRef, rating({ title: { id: 'tt1', type: 'movie', name: 'X' } })));
    await assertFails(setDoc(ratingRef, base(UID_A, 'ratings', KEY_RATING, { value: 1, title: { ...savedFields(), extra: true } })));
    await assertSucceeds(setDoc(ratingRef, rating({ value: -1 })));
    await assertSucceeds(setDoc(ratingRef, {
      schemaVersion: 1,
      key: KEY_RATING,
      deleted: true,
      updatedAt: serverTimestamp(),
    }));
  });

  await test('regras: preferências (allowlist, enums, limites, PIN negado, tombstone)', async () => {
    const db = firestoreFor(UID_A);
    const pref = (key, value, extra = {}) =>
      base(UID_A, 'preferences', key, { value, ...extra });

    await assertSucceeds(setDoc(doc(db, itemPath(UID_A, 'preferences', 'autonext')), pref('autonext', 'true')));
    await assertSucceeds(setDoc(doc(db, itemPath(UID_A, 'preferences', 'autopreview')), pref('autopreview', 'false')));
    await assertSucceeds(setDoc(doc(db, itemPath(UID_A, 'preferences', 'audio')), pref('audio', 'es')));
    await assertSucceeds(setDoc(doc(db, itemPath(UID_A, 'preferences', 'sub')), pref('sub', 'off')));
    await assertSucceeds(setDoc(doc(db, itemPath(UID_A, 'preferences', 'subsize')), pref('subsize', 'large')));
    await assertSucceeds(setDoc(doc(db, itemPath(UID_A, 'preferences', 'substyle')), pref('substyle', 'yellow')));
    await assertSucceeds(setDoc(doc(db, itemPath(UID_A, 'preferences', 'gameid')), pref('gameid', 'João_123')));
    await assertSucceeds(setDoc(doc(db, itemPath(UID_A, 'preferences', 'parental')), pref('parental', '14')));
    await assertSucceeds(setDoc(doc(db, itemPath(UID_A, 'preferences', 'displang')), pref('displang', 'pt')));
    await assertSucceeds(setDoc(doc(db, itemPath(UID_A, 'preferences', 'adtitles')), pref('adtitles', 'imdb:tt1\nimdb:tt2')));
    await assertSucceeds(setDoc(doc(db, itemPath(UID_A, 'preferences', 'adtitles')), pref('adtitles', 'x'.repeat(8192))));

    // Chaves proibidas (PIN e dados locais) nem sequer têm caminho permitido.
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'pin')), pref('pin', '1234')));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'salt')), pref('salt', 'abc')));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'avatar')), pref('avatar', 'p1')));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'photo')), pref('photo', '/x')));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'history')), pref('history', '[]')));

    // Valores inválidos / tamanhos.
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'autonext')), pref('autonext', 'sim')));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'audio')), pref('audio', 'fr')));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'sub')), pref('sub', 'fr')));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'subsize')), pref('subsize', 'huge')));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'substyle')), pref('substyle', 'blue')));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'parental')), pref('parental', '15')));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'displang')), pref('displang', 'en-US')));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'gameid')), pref('gameid', 'x'.repeat(21))));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'audio')), pref('audio', 'x'.repeat(65))));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'adtitles')), pref('adtitles', 'x'.repeat(8193))));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'audio')), pref('audio', 'pt', { pin: '1' })));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'audio')), pref('audio', 'pt', { key: 'sub' })));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'adofftitles')), pref('adofftitles', 123)));
    await assertFails(getDoc(doc(firestoreFor(UID_B), itemPath(UID_A, 'preferences', 'parental'))));

    await assertSucceeds(setDoc(doc(db, itemPath(UID_A, 'preferences', 'audio')), {
      schemaVersion: 1,
      key: 'audio',
      deleted: true,
      updatedAt: serverTimestamp(),
    }));
  });

  await test('regras: dispositivos (metadados sem dados sensíveis, revogação e isolamento)', async () => {
    const dbA = firestoreFor(UID_A);
    const dbB = firestoreFor(UID_B);
    const device = (id = 'device-abc123', extra = {}) => ({
      deviceId: id,
      label: 'Celular de Teste',
      platform: 'phone',
      schemaVersion: 1,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
      revoked: false,
      ...extra,
    });
    const ref = doc(dbA, `users/${UID_A}/devices/device-abc123`);

    await assertFails(setDoc(ref, device('outro-id')));
    await assertFails(setDoc(ref, device('device-abc123', { platform: 'pc' })));
    await assertFails(setDoc(ref, device('device-abc123', { label: '' })));
    await assertFails(setDoc(ref, device('device-abc123', { label: 'x'.repeat(61) })));
    await assertFails(setDoc(ref, device('device-abc123', { revoked: 'nao' })));
    await assertFails(setDoc(ref, device('device-abc123', { token: 'segredo' })));
    await assertFails(setDoc(ref, device('device-abc123', { schemaVersion: 2 })));
    await assertFails(setDoc(ref, device('device-abc123', { createdAt: Timestamp.fromMillis(1700000000000) })));

    await assertSucceeds(setDoc(ref, device()));
    await assertSucceeds(setDoc(doc(dbA, `users/${UID_A}/devices/tv-xyz789`), device('tv-xyz789', { platform: 'tv', label: 'TV Sala' })));
    await assertSucceeds(getDoc(doc(dbA, `users/${UID_A}/devices/device-abc123`)));
    await assertFails(getDoc(doc(dbB, `users/${UID_A}/devices/device-abc123`)));
    await assertFails(setDoc(doc(dbB, `users/${UID_A}/devices/device-abc123`), device()));

    // Atualização de revogação preserva createdAt e campos obrigatórios.
    await assertSucceeds(updateDoc(ref, { revoked: true, updatedAt: serverTimestamp() }));
    await assertFails(updateDoc(ref, { createdAt: serverTimestamp(), updatedAt: serverTimestamp() }));
    // Revogação monotônica: true -> false é rejeitado pelas regras.
    await assertFails(updateDoc(ref, { revoked: false, updatedAt: serverTimestamp() }));
    await assertSucceeds(deleteDoc(doc(dbA, `users/${UID_A}/devices/tv-xyz789`)));
  });

  await test('regras: documento users/{uid} e negação por padrão', async () => {
    const dbA = firestoreFor(UID_A);
    const dbB = firestoreFor(UID_B);
    const userRef = doc(dbA, `users/${UID_A}`);
    const userDoc = (extra = {}) => ({
      schemaVersion: 1,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
      ...extra,
    });
    await assertFails(setDoc(userRef, userDoc({ extra: true })));
    await assertFails(setDoc(userRef, userDoc({ schemaVersion: 2 })));
    await assertSucceeds(setDoc(userRef, userDoc()));
    await assertSucceeds(getDoc(userRef));
    await assertFails(getDoc(doc(dbB, `users/${UID_A}`)));
    await assertSucceeds(deleteDoc(userRef));

    // Caminhos não modelados negam tudo (inclusive para o dono autenticado).
    await assertFails(setDoc(doc(dbA, `users/${UID_A}/privado/segredo`), { x: 1 }));
    await assertFails(getDoc(doc(dbA, `users/${UID_A}/privado/segredo`)));
    await assertFails(setDoc(doc(dbA, `users/${UID_A}/profiles/${PROFILE_ID}/outra/coisa`), { x: 1 }));
    await assertFails(setDoc(doc(dbA, 'publico/global'), { x: 1 }));
    await assertFails(getDoc(doc(dbA, 'publico/global')));
    await assertFails(addDoc(collection(dbA, `users/${UID_A}/profiles/${PROFILE_ID}/history`), historyFields()));
  });

  // ------------------------------------------------------------ Fase 5: migração consentida

  await test('regras: Fase 5 — estado de migração, buscas, avatar, foto e backups locais não existem na nuvem', async () => {
    const db = firestoreFor(UID_A);
    const mig = '44444444-5555-4666-8777-888888888888';

    // Caminhos auxiliares/estado de migração e dados que nunca saem do aparelho.
    await assertFails(setDoc(doc(db, `users/${UID_A}/migration/${mig}`), { schemaVersion: 1, status: 'PENDING' }));
    await assertFails(setDoc(doc(db, `users/${UID_A}/migrations/${mig}`), { uid: UID_A, items: [] }));
    await assertFails(setDoc(doc(db, `users/${UID_A}/profiles/${mig}/migration/state`), { status: 'PENDING' }));
    await assertFails(setDoc(doc(db, `users/${UID_A}/profiles/${mig}/searches/${sha256('busca-local')}`), { query: 'busca-local' }));
    await assertFails(setDoc(doc(db, `users/${UID_A}/profiles/${mig}/avatars/a`), { spec: 'avatar' }));
    await assertFails(setDoc(doc(db, `users/${UID_A}/profiles/${mig}/photos/a`), { path: '/foto.jpg' }));
    await assertFails(setDoc(doc(db, `users/${UID_A}/backups/${mig}`), { schemaVersion: 1, userData: {} }));

    // Perfil não aceita PIN/hash/salt/avatar/foto/buscas/estado de migração/credenciais.
    for (const extra of [
      { pin: '1234' },
      { pinHash: 'hash' },
      { salt: 'salt' },
      { avatar: 'avatar' },
      { photo: '/foto.jpg' },
      { searches: ['busca'] },
      { migration: true },
      { migrationState: 'PENDING' },
      { linkedAccount: UID_A },
      { ownerUid: UID_A },
      { email: 'a@example.com' },
      { token: 'token' },
    ]) {
      await assertFails(setDoc(doc(db, profilePath(UID_A, mig)), profileDoc(UID_A, extra, mig)));
    }
    assert.strictEqual((await getDoc(doc(db, profilePath(UID_A, mig)))).exists(), false);

    // Itens não aceitam campos locais/credenciais extras.
    await assertFails(setDoc(
      doc(db, itemPath(UID_A, 'history', 'imdb:tt-mig|s1|e1', mig)),
      base(UID_A, 'history', 'imdb:tt-mig|s1|e1', historyFields({ avatar: 'a' }), mig),
    ));
    await assertFails(setDoc(
      doc(db, itemPath(UID_A, 'history', 'imdb:tt-mig|s1|e2', mig)),
      base(UID_A, 'history', 'imdb:tt-mig|s1|e2', historyFields({ pin: '1' }), mig),
    ));
    await assertFails(setDoc(
      doc(db, itemPath(UID_A, 'saved', 'imdb:tt-mig-saved', mig)),
      base(UID_A, 'saved', 'imdb:tt-mig-saved', savedFields({ searches: [] }), mig),
    ));
    await assertFails(setDoc(
      doc(db, itemPath(UID_A, 'ratings', 'imdb:tt-mig-rating', mig)),
      base(UID_A, 'ratings', 'imdb:tt-mig-rating', { value: 2, title: { ...savedFields(), pin: '1' } }, mig),
    ));
    await assertFails(setDoc(
      doc(db, itemPath(UID_A, 'trailers', 'imdb:tt-mig-trailer', mig)),
      base(UID_A, 'trailers', 'imdb:tt-mig-trailer', savedFields({ email: 'a@example.com' }), mig),
    ));

    // Preferências: allowlist fechada, sem chave/local sensível e sem campo extra.
    for (const prefKey of ['pin', 'salt', 'avatar', 'photo', 'searches', 'migration', 'email', 'token', 'history']) {
      await assertFails(setDoc(
        doc(db, itemPath(UID_A, 'preferences', prefKey, mig)),
        base(UID_A, 'preferences', prefKey, { value: '1' }, mig),
      ));
    }
    await assertFails(setDoc(
      doc(db, itemPath(UID_A, 'preferences', 'audio', mig)),
      base(UID_A, 'preferences', 'sub', { value: 'en' }, mig),
    ));
    await assertFails(setDoc(
      doc(db, itemPath(UID_A, 'preferences', 'audio', mig)),
      base(UID_A, 'preferences', 'audio', { value: 'en', pin: '1' }, mig),
    ));
    await assertFails(setDoc(
      doc(db, itemPath(UID_A, 'preferences', 'audio', mig)),
      base(UID_A, 'preferences', 'audio', { value: 'pt', extra: true }, mig),
    ));

    // Dispositivo não aceita e-mail, token, UID ou estado de migração.
    for (const extra of [{ email: 'a@example.com' }, { token: 't' }, { migration: true }, { uid: UID_A }]) {
      await assertFails(setDoc(doc(db, `users/${UID_A}/devices/dev-mig`), {
        deviceId: 'dev-mig',
        label: 'Aparelho',
        platform: 'phone',
        schemaVersion: 1,
        createdAt: serverTimestamp(),
        updatedAt: serverTimestamp(),
        revoked: false,
        ...extra,
      }));
    }
  });

  await test('regras: Fase 5 — isolamento total entre contas em perfis, itens, preferências e dispositivos', async () => {
    const iso = '55555555-6666-4777-8888-999999999999';
    const key = 'imdb:tt-iso';
    const dbA = firestoreFor(UID_A);
    await assertSucceeds(setDoc(doc(dbA, profilePath(UID_A, iso)), profileDoc(UID_A, {}, iso)));
    await assertSucceeds(setDoc(
      doc(dbA, itemPath(UID_A, 'preferences', 'audio', iso)),
      base(UID_A, 'preferences', 'audio', { value: 'en' }, iso),
    ));
    await assertSucceeds(setDoc(
      doc(dbA, itemPath(UID_A, 'saved', key, iso)),
      base(UID_A, 'saved', key, savedFields(), iso),
    ));
    await assertSucceeds(setDoc(doc(dbA, `users/${UID_A}/devices/dev-iso`), {
      deviceId: 'dev-iso',
      label: 'TV',
      platform: 'tv',
      schemaVersion: 1,
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
      revoked: false,
    }));

    const dbB = firestoreFor(UID_B);
    const deny = async (label, promise) => {
      try {
        await promise;
      } catch (_) {
        return;
      }
      throw new Error(`operação deveria ser negada: ${label}`);
    };
    // B não lê nenhum documento nem lista coleções de A.
    for (const p of [
      `users/${UID_A}`,
      profilePath(UID_A, iso),
      itemPath(UID_A, 'preferences', 'audio', iso),
      itemPath(UID_A, 'saved', key, iso),
      `users/${UID_A}/devices/dev-iso`,
    ]) {
      await deny(`getDoc ${p}`, getDoc(doc(dbB, p)));
    }
    for (const c of [
      `users/${UID_A}/profiles`,
      `users/${UID_A}/profiles/${iso}/saved`,
      `users/${UID_A}/profiles/${iso}/preferences`,
      `users/${UID_A}/devices`,
      `users/${UID_A}/migration`,
    ]) {
      await deny(`getDocs ${c}`, getDocs(collection(dbB, c)));
    }
    // B não cria, atualiza, grava tombstone nem apaga nada no espaço de A.
    await deny(
      'B cria perfil no espaço de A',
      setDoc(doc(dbB, profilePath(UID_A, iso)), profileDoc(UID_B, { name: 'Invasor' }, iso)),
    );
    await deny(
      'B cria item no espaço de A',
      setDoc(
        doc(dbB, itemPath(UID_A, 'saved', key, iso)),
        base(UID_B, 'saved', key, savedFields({ name: 'Invasor' }), iso),
      ),
    );
    await deny(
      'B altera preferência de A',
      setDoc(
        doc(dbB, itemPath(UID_A, 'preferences', 'audio', iso)),
        base(UID_B, 'preferences', 'audio', { value: 'es' }, iso),
      ),
    );
    await deny(
      'B altera dispositivo de A',
      setDoc(doc(dbB, `users/${UID_A}/devices/dev-iso`), {
        deviceId: 'dev-iso',
        label: 'TV',
        platform: 'tv',
        schemaVersion: 1,
        createdAt: serverTimestamp(),
        updatedAt: serverTimestamp(),
        revoked: true,
      }),
    );
    await deny(
      'B grava tombstone no perfil de A',
      setDoc(doc(dbB, itemPath(UID_A, 'saved', key, iso)), {
        schemaVersion: 1,
        key,
        deleted: true,
        updatedAt: serverTimestamp(),
      }),
    );
    await deny('B apaga perfil de A', deleteDoc(doc(dbB, profilePath(UID_A, iso))));
    await deny('B apaga dispositivo de A', deleteDoc(doc(dbB, `users/${UID_A}/devices/dev-iso`)));
    // B não grava no próprio espaço declarando dados de outra conta (campo extra é negado).
    await deny(
      'B grava campo de dono estranho',
      setDoc(doc(dbB, profilePath(UID_B, iso)), profileDoc(UID_A, { ownerUid: UID_A }, iso)),
    );
    // B não grava em caminho auxiliar de A (fora do esquema).
    await deny(
      'B grava em caminho auxiliar de A',
      setDoc(doc(dbB, `users/${UID_A}/migration/${iso}`), { status: 'PENDING' }),
    );
    // Os dados de A permanecem íntegros e legíveis pelo dono.
    await assertSucceeds(getDoc(doc(dbA, itemPath(UID_A, 'preferences', 'audio', iso))));
    const ownerView = await getDoc(doc(dbA, `users/${UID_A}/devices/dev-iso`));
    assert.strictEqual(ownerView.exists(), true);
  });

  await test('regras: Fase 5 — tombstones, imutáveis, UUID/docId e updatedAt do servidor', async () => {
    const db = firestoreFor(UID_A);
    const tomb = '66666666-7777-4888-8999-aaaaaaaaaaaa';
    const key = 'imdb:tt-tomb';
    const past = Timestamp.fromMillis(1700000000000);
    await assertSucceeds(setDoc(doc(db, profilePath(UID_A, tomb)), profileDoc(UID_A, {}, tomb)));

    // UUID só em minúsculas; caminho/docId só em SHA-256 minúsculo.
    const upper = '66666666-7777-4888-8999-AAAAAAAAAAAA';
    await assertFails(setDoc(doc(db, profilePath(UID_A, upper)), profileDoc(UID_A, {}, upper)));
    await assertFails(setDoc(doc(db, profilePath(UID_A, 'nao-e-uuid')), profileDoc(UID_A, {}, 'nao-e-uuid')));
    await assertFails(setDoc(
      doc(db, `users/${UID_A}/profiles/${tomb}/saved/${sha256(key).toUpperCase()}`),
      base(UID_A, 'saved', key, savedFields(), tomb),
    ));
    await assertSucceeds(setDoc(
      doc(db, itemPath(UID_A, 'saved', key, tomb)),
      base(UID_A, 'saved', key, savedFields(), tomb),
    ));
    await assertSucceeds(setDoc(
      doc(db, itemPath(UID_A, 'preferences', 'audio', tomb)),
      base(UID_A, 'preferences', 'audio', { value: 'en' }, tomb),
    ));
    await assertSucceeds(setDoc(
      doc(db, itemPath(UID_A, 'trailers', key, tomb)),
      base(UID_A, 'trailers', key, savedFields(), tomb),
    ));

    // Preferência exige key igual ao docId; updatedAt é sempre do servidor.
    await assertFails(setDoc(
      doc(db, itemPath(UID_A, 'preferences', 'sub', tomb)),
      base(UID_A, 'preferences', 'audio', { value: 'en' }, tomb),
    ));
    await assertFails(setDoc(
      doc(db, itemPath(UID_A, 'saved', key, tomb)),
      base(UID_A, 'saved', key, savedFields({ updatedAt: past }), tomb),
    ));
    await assertFails(setDoc(
      doc(db, itemPath(UID_A, 'preferences', 'audio', tomb)),
      base(UID_A, 'preferences', 'audio', { value: 'en', updatedAt: past }, tomb),
    ));

    // key/schemaVersion imutáveis em update.
    await assertFails(setDoc(
      doc(db, itemPath(UID_A, 'saved', key, tomb)),
      base(UID_A, 'saved', 'imdb:tt-outra', savedFields(), tomb),
    ));
    await assertFails(setDoc(
      doc(db, itemPath(UID_A, 'saved', key, tomb)),
      base(UID_A, 'saved', key, savedFields({ schemaVersion: 2 }), tomb),
    ));

    // Tombstone não pode carregar payload/editável e deleted precisa ser bool.
    for (const collection of ['saved', 'trailers']) {
      await assertFails(setDoc(doc(db, itemPath(UID_A, collection, key, tomb)), {
        schemaVersion: 1,
        key,
        deleted: true,
        updatedAt: serverTimestamp(),
        ...savedFields(),
      }));
    }
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'audio', tomb)), {
      schemaVersion: 1,
      key: 'audio',
      deleted: true,
      updatedAt: serverTimestamp(),
      value: 'en',
    }));
    await assertFails(setDoc(doc(db, itemPath(UID_A, 'preferences', 'audio', tomb)), {
      schemaVersion: 1,
      key: 'audio',
      deleted: 'sim',
      updatedAt: serverTimestamp(),
    }));

    // Perfil: tombstone sem name, imutáveis e limites de nome.
    await assertFails(setDoc(doc(db, profilePath(UID_A, tomb)), profileDoc(UID_A, { deleted: true, name: 'Ainda Vivo' }, tomb)));
    await assertFails(setDoc(doc(db, profilePath(UID_A, tomb)), profileDoc(UID_A, { deleted: true }, tomb)));
    await assertFails(setDoc(doc(db, profilePath(UID_A, tomb)), profileDoc(UID_A, { name: 'x'.repeat(22) }, tomb)));
    await assertFails(setDoc(doc(db, profilePath(UID_A, tomb)), profileDoc(UID_A, { key: '77777777-8888-4999-8aaa-bbbbbbbbbbbb' }, tomb)));
    await assertFails(setDoc(doc(db, profilePath(UID_A, tomb)), profileDoc(UID_A, { schemaVersion: 2 }, tomb)));

    // Tombstones válidos continuam permitidos para todos os tipos.
    for (const collection of ['saved', 'trailers']) {
      await assertSucceeds(setDoc(doc(db, itemPath(UID_A, collection, key, tomb)), {
        schemaVersion: 1,
        key,
        deleted: true,
        updatedAt: serverTimestamp(),
      }));
    }
    await assertSucceeds(setDoc(doc(db, itemPath(UID_A, 'preferences', 'audio', tomb)), {
      schemaVersion: 1,
      key: 'audio',
      deleted: true,
      updatedAt: serverTimestamp(),
    }));
    await assertSucceeds(setDoc(doc(db, profilePath(UID_A, tomb)), {
      schemaVersion: 1,
      key: tomb,
      deleted: true,
      updatedAt: serverTimestamp(),
    }));
  });

  await test('regras: conta sem e-mail verificado não lê nem grava dados', async () => {
    const dbUnverified = firestoreFor(UID_A, false);
    const fresh = '88888888-9999-4aaa-8bbb-cccccccccccc';
    await assertFails(getDoc(doc(dbUnverified, profilePath(UID_A, fresh))));
    await assertFails(setDoc(doc(dbUnverified, profilePath(UID_A, fresh)), profileDoc(UID_A, {}, fresh)));
    await assertFails(setDoc(
      doc(dbUnverified, itemPath(UID_A, 'preferences', 'audio', fresh)),
      base(UID_A, 'preferences', 'audio', { value: 'en' }, fresh),
    ));
    await assertFails(deleteDoc(doc(dbUnverified, profilePath(UID_A, fresh))));
    // O mesmo UID com e-mail verificado continua autorizado.
    const dbVerified = firestoreFor(UID_A, true);
    await assertSucceeds(setDoc(doc(dbVerified, profilePath(UID_A, fresh)), profileDoc(UID_A, {}, fresh)));
    await assertSucceeds(getDoc(doc(dbVerified, profilePath(UID_A, fresh))));
  });
}

async function runAuthTests() {
  const unique = `${Date.now()}-${Math.floor(Math.random() * 100000)}`;
  const email = `netcine-${unique}@example.com`;
  const password = 'SenhaForte!123';

  await test('auth: cadastro, sessão persistida, logout e login', async () => {
    const credential = await createUserWithEmailAndPassword(auth, email, password);
    assert.ok(credential.user);
    assert.strictEqual(credential.user.email, email);
    assert.strictEqual(credential.user.emailVerified, false);
    assert.strictEqual(auth.currentUser.uid, credential.user.uid);

    await sendEmailVerification(credential.user);
    await sendPasswordResetEmail(auth, email);

    await signOut(auth);
    assert.strictEqual(auth.currentUser, null);

    await assert.rejects(
      signInWithEmailAndPassword(auth, email, 'senha-errada'),
      (error) => String(error.code).includes('auth/'),
    );
    const signed = await signInWithEmailAndPassword(auth, email, password);
    assert.strictEqual(signed.user.email, email);
    assert.ok(signed.user.uid.length > 0);
  });

  await test('auth: e-mail duplicado é recusado', async () => {
    await assert.rejects(
      createUserWithEmailAndPassword(auth, email, password),
      (error) => error.code === 'auth/email-already-in-use' || String(error.code).includes('auth/'),
    );
  });

  await test('auth: redefinição de senha anti-enumeração e exclusão de conta', async () => {
    // O Auth Emulator responde auth/user-not-found para conta inexistente; o app
    // traduz esse código em sucesso (anti-enumeração). O teste aceita o sucesso do
    // emulador ou exatamente esse código, nunca outro erro.
    try {
      await sendPasswordResetEmail(auth, `inexistente-${unique}@example.com`);
    } catch (error) {
      assert.strictEqual(error.code, 'auth/user-not-found');
    }
    await sendPasswordResetEmail(auth, email);
    // Reautenticação e exclusão do usuário atual (mesmo fluxo do app).
    const user = auth.currentUser;
    assert.ok(user);
    await deleteUser(user);
    assert.strictEqual(auth.currentUser, null);
    await assert.rejects(signInWithEmailAndPassword(auth, email, password));
  });
}

async function main() {
  const rules = fs.readFileSync(path.join(__dirname, '..', 'firestore.rules'), 'utf8');
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      host: HOST,
      port: FIRESTORE_PORT,
      rules,
    },
  });

  authApp = initializeApp({
    apiKey: 'demo-api-key',
    authDomain: `${PROJECT_ID}.firebaseapp.com`,
    projectId: PROJECT_ID,
  }, `netcine-auth-tests-${Date.now()}`);
  auth = getAuth(authApp);
  connectAuthEmulator(auth, `http://${HOST}:${AUTH_PORT}`, { disableWarnings: true });

  try {
    await testEnv.clearFirestore();
    await runFirestoreTests();
    await runAuthTests();
  } finally {
    try { await testEnv.clearFirestore(); } catch (_) { /* limpeza best-effort */ }
    try { await testEnv.cleanup(); } catch (_) { /* idempotente */ }
    try { await deleteApp(authApp); } catch (_) { /* idempotente */ }
  }

  const failed = results.filter((r) => !r.ok);
  console.log(`\n${results.length} testes executados, ${failed.length} falha(s).`);
  if (failed.length > 0) {
    for (const f of failed) {
      console.error(`- ${f.name}: ${f.error && f.error.message ? f.error.message : f.error}`);
    }
    process.exit(1);
  }
}

main().catch((error) => {
  console.error('Erro fatal nos testes Firebase:', error);
  process.exit(1);
});
