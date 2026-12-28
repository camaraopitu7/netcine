/**
 * Modelo puro do e-mail de aviso de login em dispositivo desconhecido.
 * Sem dependências de Deno/Node: pode ser importado pela Edge Function e testado
 * diretamente com `node --test`.
 */

const DEFAULT_SECURITY_URL = "https://camaraopitu7.github.io/netcine/";
const DEFAULT_TIME_ZONE = "America/Sao_Paulo";
const MAX_DEVICE_CHARS = 80;
const MAX_LOCATION_CHARS = 100;

/** Ícone oficial do Netcine (letra N vermelha, PNG transparente) hospedado no GitHub Pages. */
export const NETCINE_LOGO_URL = "https://camaraopitu7.github.io/netcine/icons/mark.png";

/** Escapa texto/atributo para HTML. */
export function escapeHtml(value) {
  return String(value ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

function cleanText(value, max) {
  return String(value ?? "")
    .replace(/[\u0000-\u001f\u007f]/g, " ")
    .replace(/\s+/g, " ")
    .trim()
    .slice(0, max);
}

function validTimeZone(raw) {
  const zone = cleanText(raw, 64);
  if (!zone) return null;
  try {
    new Intl.DateTimeFormat("pt-BR", { timeZone: zone }).format(new Date());
    return zone;
  } catch (_) {
    return null;
  }
}

/** Data/hora em português do Brasil no fuso informado (padrão: Brasília). */
export function formatLoginTime(input, timeZone = DEFAULT_TIME_ZONE) {
  const date = input instanceof Date ? input : new Date(input);
  if (Number.isNaN(date.getTime())) return "";
  const zone = validTimeZone(timeZone) ?? DEFAULT_TIME_ZONE;
  const parts = new Intl.DateTimeFormat("pt-BR", {
    timeZone: zone,
    day: "2-digit",
    month: "long",
    year: "numeric",
    hour: "2-digit",
    minute: "2-digit",
    hourCycle: "h23",
  }).formatToParts(date);
  const get = (type) => (parts.find((p) => p.type === type)?.value ?? "").trim();
  const hour = get("hour").padStart(2, "0");
  const minute = get("minute").padStart(2, "0");
  return `${get("day")} de ${get("month")} de ${get("year")} às ${hour}:${minute}`;
}

/** Nome amigável da plataforma enviada pelo app (ou cliente não identificado). */
export function deviceLabel(platform) {
  if (platform === "tv") return "TV Android";
  if (platform === "phone") return "Celular Android";
  return "Dispositivo não identificado";
}

function safeHttpUrl(raw) {
  const value = String(raw ?? "").trim();
  if (!/^https?:\/\//i.test(value)) return DEFAULT_SECURITY_URL;
  return value;
}

function detailRows(input, whenLine) {
  const platform = input.platform === "tv" ? "tv" : input.platform === "phone" ? "phone" : "other";
  const name = cleanText(input.deviceName, MAX_DEVICE_CHARS);
  const model = cleanText(input.deviceModel, MAX_DEVICE_CHARS);
  const location = cleanText(input.location, MAX_LOCATION_CHARS) || "Localização indisponível";
  const same = Boolean(name && model && name.toLocaleLowerCase("pt-BR") === model.toLocaleLowerCase("pt-BR"));

  const rows = [["Tipo de dispositivo", deviceLabel(platform)]];
  if (name && !same) rows.push(["Nome do aparelho", name]);
  rows.push(["Modelo", model || "Não informado"]);
  rows.push(["Localização aproximada", location]);
  rows.push(["Data e hora", whenLine]);
  return rows;
}

function renderDetailRowsHtml(rows) {
  return rows
    .map(([label, value], index) => {
      const labelPadding = index === 0 ? "16px 20px 6px 20px" : "14px 20px 6px 20px";
      const separator = index === 0 ? "" : "border-top:1px solid #333333;";
      return `                <tr>
                  <td style="padding:${labelPadding};${separator}font-family:Arial,Helvetica,sans-serif;font-size:12px;line-height:16px;letter-spacing:0.6px;text-transform:uppercase;color:#999999;">${escapeHtml(label)}</td>
                </tr>
                <tr>
                  <td style="padding:0 20px 14px 20px;font-family:Arial,Helvetica,sans-serif;font-size:16px;line-height:22px;font-weight:700;color:#FFFFFF;">${escapeHtml(value)}</td>
                </tr>`;
    })
    .join("\n");
}

/**
 * Gera assunto, HTML e texto do aviso de novo login.
 *
 * @param {object} input
 * @param {"phone"|"tv"|string} [input.platform]
 * @param {string} [input.appVersion] mantido por compatibilidade; não aparece no corpo
 * @param {string} [input.deviceName] nome configurado nas configurações do aparelho
 * @param {string} [input.deviceModel] modelo real (fabricante + Build.MODEL)
 * @param {string} [input.location] localização aproximada já formatada
 * @param {string} [input.timeZone] fuso IANA da localização, se conhecido
 * @param {string|Date} [input.occurredAt]
 * @param {string} [input.securityUrl]
 * @returns {{ subject: string, html: string, text: string }}
 */
export function renderLoginAlertEmail(input = {}) {
  const zone = validTimeZone(input.timeZone);
  const timeZone = zone ?? DEFAULT_TIME_ZONE;
  const when = formatLoginTime(input.occurredAt ?? new Date(), timeZone);
  const timeZoneLabel = zone ? "horário local" : "horário de Brasília";
  const whenLine = when ? `${when} (${timeZoneLabel})` : `Agora (${timeZoneLabel})`;
  const securityUrl = safeHttpUrl(input.securityUrl);
  const subject = "Novo login na sua conta Netcine";
  const rows = detailRows(input, whenLine);
  const rowsHtml = renderDetailRowsHtml(rows);
  const logoUrl = escapeHtml(NETCINE_LOGO_URL);

  const html = `<!DOCTYPE html>
<html lang="pt-BR">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <meta name="color-scheme" content="dark">
  <title>${escapeHtml(subject)}</title>
</head>
<body style="margin:0;padding:0;background-color:#000000;">
  <div style="display:none;max-height:0;overflow:hidden;opacity:0;font-size:1px;color:#000000;">
    Sua conta Netcine foi acessada em um novo dispositivo.
  </div>
  <table role="presentation" width="100%" cellpadding="0" cellspacing="0" border="0" style="background-color:#000000;margin:0;padding:0;">
    <tr>
      <td align="center" style="padding:28px 16px 36px 16px;">
        <table role="presentation" width="100%" cellpadding="0" cellspacing="0" border="0" style="max-width:600px;background-color:#000000;">
          <tr>
            <td style="padding:0 8px 22px 8px;line-height:0;font-size:0;">
              <img src="${logoUrl}" width="36" height="50" alt="Netcine" style="display:block;width:36px;height:50px;border:0;outline:none;text-decoration:none;background-color:transparent;">
            </td>
          </tr>
          <tr>
            <td style="padding:0 8px 8px 8px;">
              <h1 style="margin:0;font-family:Arial,Helvetica,sans-serif;font-size:26px;line-height:32px;font-weight:800;color:#FFFFFF;">Novo login detectado</h1>
            </td>
          </tr>
          <tr>
            <td style="padding:0 8px 22px 8px;">
              <p style="margin:0;font-family:Arial,Helvetica,sans-serif;font-size:16px;line-height:24px;color:#CCCCCC;">
                Sua conta Netcine foi acessada em um dispositivo que ainda não conhecíamos. Se foi você, pode ignorar este e-mail.
              </p>
            </td>
          </tr>
          <tr>
            <td style="padding:0 0 22px 0;">
              <table role="presentation" width="100%" cellpadding="0" cellspacing="0" border="0" style="background-color:#1F1F1F;border-radius:6px;">
${rowsHtml}
              </table>
            </td>
          </tr>
          <tr>
            <td style="padding:0 8px 10px 8px;">
              <h2 style="margin:0;font-family:Arial,Helvetica,sans-serif;font-size:19px;line-height:25px;font-weight:800;color:#FFFFFF;">Se não foi você</h2>
            </td>
          </tr>
          <tr>
            <td style="padding:0 8px 24px 8px;">
              <p style="margin:0;font-family:Arial,Helvetica,sans-serif;font-size:15px;line-height:22px;color:#CCCCCC;">
                Alguém pode ter acesso à sua conta. Entre no Netcine e remova os dispositivos que você não reconhece na seção Conta. Se você usa senha, altere-a. Se precisar de ajuda, responda a este e-mail.
              </p>
            </td>
          </tr>
          <tr>
            <td style="padding:0 8px 28px 8px;">
              <table role="presentation" cellpadding="0" cellspacing="0" border="0">
                <tr>
                  <td align="center" bgcolor="#E50914" style="border-radius:4px;">
                    <a href="${escapeHtml(securityUrl)}" target="_blank" style="display:inline-block;padding:14px 26px;font-family:Arial,Helvetica,sans-serif;font-size:16px;line-height:18px;font-weight:700;color:#FFFFFF;text-decoration:none;border-radius:4px;">Proteger minha conta</a>
                  </td>
                </tr>
              </table>
            </td>
          </tr>
          <tr>
            <td style="padding:0 8px 8px 8px;">
              <p style="margin:0;font-family:Arial,Helvetica,sans-serif;font-size:12px;line-height:18px;color:#8C8C8C;">
                Você recebeu este e-mail porque sua conta Netcine foi acessada a partir de um novo dispositivo. Se foi você, nenhuma ação é necessária.
              </p>
            </td>
          </tr>
          <tr>
            <td style="padding:16px 8px 0 8px;border-top:1px solid #222222;">
              <p style="margin:0;font-family:Arial,Helvetica,sans-serif;font-size:12px;line-height:18px;color:#8C8C8C;">
                Netcine &middot; aviso automático de segurança da conta
              </p>
            </td>
          </tr>
        </table>
      </td>
    </tr>
  </table>
</body>
</html>`;

  const text = [
    "NETCINE",
    "",
    "Novo login detectado",
    "Sua conta Netcine foi acessada em um dispositivo que ainda não conhecíamos. Se foi você, pode ignorar este e-mail.",
    "",
    ...rows.map(([label, value]) => `${label}: ${value}`),
    "",
    "Se não foi você",
    "Alguém pode ter acesso à sua conta. Entre no Netcine e remova os dispositivos que você não reconhece na seção Conta. Se você usa senha, altere-a. Se precisar de ajuda, responda a este e-mail.",
    "",
    "Proteger minha conta: " + securityUrl,
    "",
    "Você recebeu este e-mail porque sua conta Netcine foi acessada a partir de um novo dispositivo.",
  ].join("\n");

  return { subject, html, text };
}
