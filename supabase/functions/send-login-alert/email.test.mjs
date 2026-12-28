import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync, readdirSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import {
  NETCINE_LOGO_URL,
  deviceLabel,
  escapeHtml,
  formatLoginTime,
  renderLoginAlertEmail,
} from "./email.mjs";

test("formata data/hora em português no horário pedido, com fallback Brasília", () => {
  assert.equal(formatLoginTime("2026-12-27T21:04:00Z"), "27 de dezembro de 2026 às 18:04");
  assert.equal(formatLoginTime("2026-01-01T02:05:00Z"), "31 de dezembro de 2025 às 23:05");
  assert.equal(formatLoginTime("2026-12-27T21:04:00Z", "America/Manaus"), "27 de dezembro de 2026 às 17:04");
  assert.equal(formatLoginTime("2026-12-27T21:04:00Z", "fuso-invalido"), "27 de dezembro de 2026 às 18:04");
  assert.equal(formatLoginTime("data-invalida"), "");
});

test("rótulo do dispositivo e escape de HTML", () => {
  assert.equal(deviceLabel("phone"), "Celular Android");
  assert.equal(deviceLabel("tv"), "TV Android");
  assert.equal(deviceLabel("other"), "Dispositivo não identificado");
  assert.equal(escapeHtml('<script>"x"&\'y\'</script>'), "&lt;script&gt;&quot;x&quot;&amp;&#39;y&#39;&lt;/script&gt;");
});

test("aviso de novo login tem logo, tipo, nome, modelo, localização, data/hora e 'não foi você'", () => {
  const mail = renderLoginAlertEmail({
    platform: "phone",
    appVersion: "1.2.3",
    deviceName: "POCO X7 Pro",
    deviceModel: "Xiaomi 2412DPC0AG",
    location: "São Paulo, SP, Brasil",
    timeZone: "America/Sao_Paulo",
    occurredAt: "2026-12-27T21:04:00Z",
  });
  assert.equal(mail.subject, "Novo login na sua conta Netcine");
  assert.match(mail.html, new RegExp(`<img[^>]+src="${NETCINE_LOGO_URL.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}"`));
  assert.match(mail.html, /alt="Netcine"/);
  assert.equal(mail.html.includes(">NETCINE<"), false, "topo do HTML deve usar o ícone, não o texto NETCINE");
  assert.match(mail.html, /background-color:transparent/);
  for (const body of [mail.html, mail.text]) {
    assert.match(body, /Celular Android/);
    assert.match(body, /POCO X7 Pro/);
    assert.match(body, /Xiaomi 2412DPC0AG/);
    assert.match(body, /São Paulo, SP, Brasil/);
    assert.match(body, /27 de dezembro de 2026 às 18:04/);
    assert.match(body, /horário local/);
    assert.match(body, /Se não foi você/);
    assert.match(body, /Proteger minha conta/);
    assert.equal(/Aplicativo:/i.test(body), false, "não deve exibir o campo Aplicativo");
    assert.equal(/Netcine 1\.2\.3/.test(body), false, "não deve exibir versão do app no corpo");
  }
  assert.match(mail.html, /<!DOCTYPE html>/);
  assert.match(mail.html, /background-color:#000000/);
  assert.match(mail.html, /Tipo de dispositivo/);
  assert.match(mail.html, /Nome do aparelho/);
  assert.match(mail.html, /Modelo/);
  assert.match(mail.html, /Localização aproximada/);
  assert.match(mail.html, /Data e hora/);
  assert.match(mail.html, /href="https:\/\/camaraopitu7\.github\.io\/netcine\/"/);
});

test("aviso de TV identifica TV Android, modelo real e aceita URL de segurança http(s)", () => {
  const mail = renderLoginAlertEmail({
    platform: "tv",
    appVersion: "0.4.2",
    deviceName: "Sala",
    deviceModel: "TCL 55C655",
    location: "Recife, PE, Brasil",
    timeZone: "America/Recife",
    occurredAt: "2026-12-27T21:04:00Z",
    securityUrl: "https://netcine.example/conta?x=1&y=2",
  });
  assert.match(mail.html, /TV Android/);
  assert.match(mail.html, /Sala/);
  assert.match(mail.html, /TCL 55C655/);
  assert.match(mail.html, /Recife, PE, Brasil/);
  assert.match(mail.html, /27 de dezembro de 2026 às 18:04/);
  assert.match(mail.html, /horário local/);
  assert.match(mail.html, /href="https:\/\/netcine\.example\/conta\?x=1&amp;y=2"/);
  assert.match(mail.text, /TV Android/);
  assert.match(mail.text, /TCL 55C655/);
});

test("aparelho antigo sem nome/modelo/localização mostra tipo e indisponibilidade", () => {
  const mail = renderLoginAlertEmail({
    platform: "phone",
    appVersion: "1.2.2",
    occurredAt: "2026-12-27T21:04:00Z",
  });
  assert.match(mail.text, /Tipo de dispositivo: Celular Android/);
  assert.match(mail.text, /Modelo: Não informado/);
  assert.match(mail.text, /Localização aproximada: Localização indisponível/);
  assert.match(mail.text, /horário de Brasília/);
  assert.match(mail.html, />Tipo de dispositivo</);
  assert.match(mail.html, />Celular Android</);
  assert.match(mail.html, />Modelo</);
  assert.match(mail.html, />Não informado</);
  assert.match(mail.html, />Localização aproximada</);
  assert.match(mail.html, />Localização indisponível</);
});

test("nome igual ao modelo não é repetido", () => {
  const mail = renderLoginAlertEmail({
    platform: "phone",
    deviceName: "Xiaomi 2412DPC0AG",
    deviceModel: "Xiaomi 2412DPC0AG",
    occurredAt: "2026-12-27T21:04:00Z",
  });
  assert.equal((mail.html.match(/Xiaomi 2412DPC0AG/g) || []).length, 1);
  assert.equal(mail.html.includes("Nome do aparelho"), false);
  assert.match(mail.html, /Modelo/);
});

test("não menciona Netflix nem restrições de região/residência", () => {
  for (const platform of ["phone", "tv", "desconhecida"]) {
    const mail = renderLoginAlertEmail({
      platform,
      appVersion: "1.2.2",
      deviceName: "Aparelho",
      deviceModel: "Marca Modelo",
      location: "Curitiba, PR, Brasil",
      occurredAt: "2026-12-27T21:04:00Z",
    });
    const all = `${mail.subject}\n${mail.html}\n${mail.text}`;
    assert.equal(/netflix/i.test(all), false, "o aviso não pode mencionar Netflix");
    assert.equal(/restri(ção|ções)|residência|residencia/i.test(all), false);
  }
});

test("valida e sanitiza entradas não confiáveis", () => {
  const mail = renderLoginAlertEmail({
    platform: "outra",
    appVersion: "<b>1.2.3</b>",
    deviceName: '<script>alert("nome")</script>',
    deviceModel: '<img src=x onerror=alert(1)>',
    location: "javascript:alert(1)",
    timeZone: "fuso-invalido",
    occurredAt: "2026-12-27T21:04:00Z",
    securityUrl: "javascript:alert(1)",
  });
  assert.match(mail.html, /Dispositivo não identificado/);
  assert.equal(mail.html.includes("<script>alert"), false);
  assert.equal(mail.html.includes("<img src=x"), false);
  assert.equal(mail.html.includes('href="javascript:'), false);
  assert.match(mail.html, /&lt;script&gt;alert\(&quot;nome&quot;\)&lt;\/script&gt;/);
  assert.match(mail.html, /javascript:alert\(1\)/);
  assert.match(mail.html, /href="https:\/\/camaraopitu7\.github\.io\/netcine\/"/);
  assert.match(mail.html, /horário de Brasília/);
});

test("templates de Auth do Supabase em PT-BR, escuros, com ícone no topo e sem Netflix", () => {
  const here = dirname(fileURLToPath(import.meta.url));
  const templatesDir = join(here, "..", "..", "email-templates");
  const files = readdirSync(templatesDir).filter((f) => f.endsWith(".html")).sort();
  assert.deepEqual(files, ["confirm-signup.html", "magic-link.html", "recovery.html"]);
  for (const file of files) {
    const html = readFileSync(join(templatesDir, file), "utf8");
    assert.match(html, /<html lang="pt-BR">/, `${file} deve estar em pt-BR`);
    assert.match(html, /<img[^>]+src="https:\/\/camaraopitu7\.github\.io\/netcine\/icons\/mark\.png"/, `${file} deve usar o ícone do Netcine no topo`);
    assert.match(html, /alt="Netcine"/, `${file} deve ter texto alternativo`);
    assert.equal(html.includes(">NETCINE<"), false, `${file} não deve usar o texto NETCINE no topo`);
    assert.match(html, /background-color:#000000/, `${file} deve ter fundo escuro`);
    assert.equal(/netflix/i.test(html), false, `${file} não pode mencionar Netflix`);
  }
  const magic = readFileSync(join(templatesDir, "magic-link.html"), "utf8");
  assert.match(magic, /\{\{\s*\.Token\s*\}\}/);
  assert.match(magic, /15 minutos/);
  for (const file of ["confirm-signup.html", "recovery.html"]) {
    const html = readFileSync(join(templatesDir, file), "utf8");
    assert.match(html, /\{\{\s*\.Token\s*\}\}/, `${file} deve mostrar o código OTP`);
    assert.equal(/\{\{\s*\.ConfirmationURL\s*\}\}/.test(html), false, `${file} não deve usar link`);
    assert.match(html, /6 dígitos/);
  }
});
