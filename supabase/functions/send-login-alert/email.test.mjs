import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync, readdirSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import {
  deviceLabel,
  escapeHtml,
  formatLoginTime,
  renderLoginAlertEmail,
} from "./email.mjs";

test("formata data/hora em português no horário de Brasília", () => {
  assert.equal(formatLoginTime("2026-12-27T21:04:00Z"), "27 de dezembro de 2026 às 18:04");
  assert.equal(formatLoginTime("2026-01-01T02:05:00Z"), "31 de dezembro de 2025 às 23:05");
  assert.equal(formatLoginTime("data-invalida"), "");
});

test("rótulo do dispositivo e escape de HTML", () => {
  assert.equal(deviceLabel("phone"), "Celular Android");
  assert.equal(deviceLabel("tv"), "TV Android");
  assert.equal(escapeHtml('<script>"x"&\'y\'</script>'), "&lt;script&gt;&quot;x&quot;&amp;&#39;y&#39;&lt;/script&gt;");
});

test("aviso de novo login tem NETCINE, dispositivo, data/hora e 'não foi você'", () => {
  const mail = renderLoginAlertEmail({
    platform: "phone",
    appVersion: "1.2.3",
    occurredAt: "2026-12-27T21:04:00Z",
  });
  assert.equal(mail.subject, "Novo login na sua conta Netcine");
  for (const body of [mail.html, mail.text]) {
    assert.match(body, /NETCINE/);
    assert.match(body, /Celular Android/);
    assert.match(body, /Netcine 1\.2\.3/);
    assert.match(body, /27 de dezembro de 2026 às 18:04/);
    assert.match(body, /Se não foi você/);
    assert.match(body, /Proteger minha conta/);
  }
  assert.match(mail.html, /<!DOCTYPE html>/);
  assert.match(mail.html, /background-color:#000000/);
  assert.match(mail.html, /href="https:\/\/camaraopitu7\.github\.io\/netcine\/"/);
});

test("aviso de TV usa rótulo de TV e aceita URL de segurança http(s)", () => {
  const mail = renderLoginAlertEmail({
    platform: "tv",
    appVersion: "0.4.2",
    occurredAt: "2026-12-27T21:04:00Z",
    securityUrl: "https://netcine.example/conta?x=1&y=2",
  });
  assert.match(mail.html, /TV Android/);
  assert.match(mail.html, /Netcine 0\.4\.2/);
  assert.match(mail.html, /href="https:\/\/netcine\.example\/conta\?x=1&amp;y=2"/);
  assert.match(mail.text, /TV Android/);
});

test("não menciona Netflix nem restrições de região/residência", () => {
  for (const platform of ["phone", "tv", "desconhecida"]) {
    const mail = renderLoginAlertEmail({
      platform,
      appVersion: "1.2.2",
      occurredAt: "2026-12-27T21:04:00Z",
    });
    const all = `${mail.subject}\n${mail.html}\n${mail.text}`;
    assert.equal(/netflix/i.test(all), false, "o aviso não pode mencionar Netflix");
    assert.equal(/regi(ão|ões)|residência|residencia|país/i.test(all), false);
  }
});

test("valida e sanitiza entradas não confiáveis", () => {
  const mail = renderLoginAlertEmail({
    platform: "outra",
    appVersion: "<b>1.2.3</b>",
    occurredAt: "2026-12-27T21:04:00Z",
    securityUrl: "javascript:alert(1)",
  });
  assert.match(mail.html, /Celular Android/);
  assert.match(mail.html, /Netcine b1\.2\.3b/);
  assert.equal(mail.html.includes("<b>"), false);
  assert.equal(mail.html.includes("javascript:"), false);
  assert.match(mail.html, /href="https:\/\/camaraopitu7\.github\.io\/netcine\/"/);
});

test("templates de Auth do Supabase em PT-BR, escuros e sem menções à Netflix", () => {
  const here = dirname(fileURLToPath(import.meta.url));
  const templatesDir = join(here, "..", "..", "email-templates");
  const files = readdirSync(templatesDir).filter((f) => f.endsWith(".html")).sort();
  assert.deepEqual(files, ["confirm-signup.html", "magic-link.html", "recovery.html"]);
  for (const file of files) {
    const html = readFileSync(join(templatesDir, file), "utf8");
    assert.match(html, /<html lang="pt-BR">/, `${file} deve estar em pt-BR`);
    assert.match(html, /NETCINE/, `${file} deve ter a marca NETCINE`);
    assert.match(html, /background-color:#000000/, `${file} deve ter fundo escuro`);
    assert.equal(/netflix/i.test(html), false, `${file} não pode mencionar Netflix`);
  }
  const magic = readFileSync(join(templatesDir, "magic-link.html"), "utf8");
  assert.match(magic, /\{\{\s*\.Token\s*\}\}/);
  assert.match(magic, /15 minutos/);
  for (const file of ["confirm-signup.html", "recovery.html"]) {
    const html = readFileSync(join(templatesDir, file), "utf8");
    assert.match(html, /\{\{\s*\.ConfirmationURL\s*\}\}/, `${file} deve usar ConfirmationURL`);
  }
});
