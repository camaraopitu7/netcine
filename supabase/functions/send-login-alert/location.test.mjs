import test from "node:test";
import assert from "node:assert/strict";
import {
  formatLocation,
  isPublicIp,
  lookupApproximateLocation,
  normalizeIp,
  parseGeoResponse,
} from "./location.mjs";

test("normaliza IP de sessão vindo como inet/texto", () => {
  assert.equal(normalizeIp(" 203.0.113.7 "), "203.0.113.7");
  assert.equal(normalizeIp("203.0.113.7/32"), "203.0.113.7");
  assert.equal(normalizeIp("[2001:4860:4860::8888]"), "2001:4860:4860::8888");
  assert.equal(normalizeIp("fe80::1%wlan0"), "fe80::1");
  assert.equal(normalizeIp(null), "");
});

test("só consulta IP público (rejeita privados, loopback, link-local e inválidos)", () => {
  for (const ip of ["8.8.8.8", "1.1.1.1", "177.70.10.20", "2001:4860:4860::8888", "2804:14d:1::1"]) {
    assert.equal(isPublicIp(ip), true, `${ip} deveria ser público`);
  }
  for (const ip of [
    "",
    "nao-e-ip",
    "127.0.0.1",
    "10.1.2.3",
    "172.16.0.1",
    "172.31.255.255",
    "192.168.0.10",
    "169.254.1.1",
    "100.64.0.1",
    "0.0.0.0",
    "224.0.0.1",
    "255.255.255.255",
    "::1",
    "::",
    "fc00::1",
    "fd12:3456::1",
    "fe80::1",
    "ff02::1",
    "2001:db8::1",
  ]) {
    assert.equal(isPublicIp(ip), false, `${ip} não deveria ser público`);
  }
});

test("formata localização em pt-BR e valida fuso", () => {
  assert.equal(
    formatLocation({ success: true, city: "São Paulo", region: "São Paulo", region_code: "SP", country: "Brasil" }),
    "São Paulo, SP, Brasil",
  );
  assert.equal(
    formatLocation({ success: true, region: "Distrito Federal", country: "Brasil" }),
    "Distrito Federal, Brasil",
  );
  assert.equal(formatLocation({ success: false }), null);
  const geo = parseGeoResponse({
    success: true,
    city: "Recife",
    region_code: "PE",
    country: "Brasil",
    timezone: { id: "America/Recife" },
  });
  assert.deepEqual(geo, { location: "Recife, PE, Brasil", timeZone: "America/Recife" });
  const badTz = parseGeoResponse({
    success: true,
    city: "Recife",
    region_code: "PE",
    country: "Brasil",
    timezone: { id: "Fuso/Invalido" },
  });
  assert.deepEqual(badTz, { location: "Recife, PE, Brasil", timeZone: null });
});

test("consulta o ipwho.is em pt-BR só para IP público e tolera falhas", async () => {
  const calls = [];
  const okFetch = async (url, init) => {
    calls.push({ url, init });
    return {
      ok: true,
      json: async () => ({
        success: true,
        city: "São Paulo",
        region_code: "SP",
        country: "Brasil",
        timezone: { id: "America/Sao_Paulo" },
      }),
    };
  };
  const found = await lookupApproximateLocation("200.1.2.3/32", okFetch, 1234);
  assert.deepEqual(found, { location: "São Paulo, SP, Brasil", timeZone: "America/Sao_Paulo" });
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, "https://ipwho.is/200.1.2.3?lang=pt-BR");
  assert.ok(calls[0].init.signal, "consulta deve ter timeout/abort");

  let privateCalls = 0;
  const noFetch = async () => {
    privateCalls += 1;
    throw new Error("não deveria consultar IP privado");
  };
  assert.equal(await lookupApproximateLocation("192.168.1.5", noFetch), null);
  assert.equal(await lookupApproximateLocation("", noFetch), null);
  assert.equal(privateCalls, 0);

  assert.equal(await lookupApproximateLocation("8.8.8.8", async () => ({ ok: false, json: async () => ({}) })), null);
  assert.equal(await lookupApproximateLocation("8.8.8.8", async () => { throw new Error("timeout"); }), null);
  assert.equal(await lookupApproximateLocation("8.8.8.8", async () => ({ ok: true, json: async () => { throw new Error("json"); } })), null);
  assert.equal(await lookupApproximateLocation("8.8.8.8", async () => ({ ok: true, json: async () => ({ success: false }) })), null);
});
