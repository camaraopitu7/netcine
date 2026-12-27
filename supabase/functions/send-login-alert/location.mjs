/**
 * Localização aproximada por IP para o aviso de novo login.
 *
 * O IP nunca é registrado em log nem enviado ao e-mail: apenas consultamos o
 * ipwho.is (HTTPS, sem chave) para obter cidade/estado/país e o fuso aproximado.
 * IPs privados, loopback, link-local e reservados não saem do servidor.
 */

const DEFAULT_TIMEOUT_MS = 4000;
const MAX_FIELD_CHARS = 80;

function cleanText(value, max = MAX_FIELD_CHARS) {
  return String(value ?? "")
    .replace(/[\u0000-\u001f\u007f]/g, " ")
    .replace(/\s+/g, " ")
    .trim()
    .slice(0, max);
}

/** Remove espaços, colchetes, zona IPv6 e sufixo CIDR de um IP de sessão. */
export function normalizeIp(raw) {
  let value = String(raw ?? "").trim();
  if (value.startsWith("[") && value.endsWith("]")) value = value.slice(1, -1);
  value = value.replace(/%.*$/, "").replace(/\/\d+$/, "");
  return value.trim();
}

function parseIPv4(ip) {
  const match = /^(0|[1-9]\d{0,2})\.(0|[1-9]\d{0,2})\.(0|[1-9]\d{0,2})\.(0|[1-9]\d{0,2})$/.exec(ip);
  if (!match) return null;
  const octets = match.slice(1).map(Number);
  if (octets.some((n) => n > 255)) return null;
  return octets;
}

function isPublicIPv4(ip) {
  const o = parseIPv4(ip);
  if (!o) return false;
  const [a, b, c] = o;
  if (a === 0 || a === 10 || a === 127) return false;
  if (a === 100 && b >= 64 && b <= 127) return false; // CGNAT (RFC 6598)
  if (a === 169 && b === 254) return false;
  if (a === 172 && b >= 16 && b <= 31) return false;
  if (a === 192 && b === 0 && (c === 0 || c === 2)) return false;
  if (a === 192 && b === 168) return false;
  if (a === 198 && (b === 18 || b === 19)) return false;
  if (a === 198 && b === 51 && c === 100) return false;
  if (a === 203 && b === 0 && c === 113) return false;
  if (a >= 224) return false;
  return true;
}

function parseIPv6(ip) {
  const lower = ip.toLowerCase();
  if (!/^[0-9a-f:]+$/.test(lower)) return null;
  try {
    // O parser de URL valida a sintaxe IPv6 em Node e Deno.
    new URL(`http://[${lower}]/`);
    return lower;
  } catch (_) {
    return null;
  }
}

function isPublicIPv6(ip) {
  const lower = parseIPv6(ip);
  if (!lower) return false;
  if (lower === "::" || lower === "::1") return false;
  if (lower.startsWith("::ffff:")) {
    const mapped = lower.slice("::ffff:".length);
    return parseIPv4(mapped) ? isPublicIPv4(mapped) : false;
  }
  if (lower.includes(":")) {
    // IPv4 embutido fora do prefixo mapeado (ex.: NAT64/6to4) não é tratado aqui.
    if (lower.includes(".")) return false;
  }
  if (/^f[cd][0-9a-f]{0,2}:/.test(lower)) return false; // fc00::/7 (ULA)
  if (/^fe[89ab][0-9a-f]?:/.test(lower)) return false; // fe80::/10 (link-local)
  if (/^ff[0-9a-f]{0,2}:/.test(lower)) return false; // ff00::/8 (multicast)
  if (/^2001:db8:/.test(lower)) return false; // documentação
  return true;
}

/** true somente para IP global roteável (IPv4 ou IPv6). */
export function isPublicIp(raw) {
  const ip = normalizeIp(raw);
  if (!ip) return false;
  if (ip.includes(":")) return isPublicIPv6(ip);
  return isPublicIPv4(ip);
}

/** Monta "Cidade, UF, País" a partir da resposta do ipwho.is em pt-BR. */
export function formatLocation(data) {
  if (!data || data.success !== true) return null;
  const parts = [
    cleanText(data.city),
    cleanText(data.region_code) || cleanText(data.region),
    cleanText(data.country),
  ].filter(Boolean);
  return parts.length ? parts.join(", ") : null;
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

/** Extrai localização e fuso válidos; devolve null se a resposta não servir. */
export function parseGeoResponse(data) {
  if (!data || data.success !== true) return null;
  const location = formatLocation(data);
  if (!location) return null;
  return {
    location,
    timeZone: validTimeZone(data?.timezone?.id),
  };
}

/**
 * Consulta aproximada; nunca lança e nunca registra o IP.
 * @param {string} rawIp
 * @param {typeof fetch} [fetchImpl]
 * @param {number} [timeoutMs]
 * @returns {Promise<{ location: string, timeZone: string | null } | null>}
 */
export async function lookupApproximateLocation(
  rawIp,
  fetchImpl = fetch,
  timeoutMs = DEFAULT_TIMEOUT_MS,
) {
  const ip = normalizeIp(rawIp);
  if (!isPublicIp(ip)) return null;
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetchImpl(`https://ipwho.is/${encodeURIComponent(ip)}?lang=pt-BR`, {
      method: "GET",
      headers: { Accept: "application/json" },
      signal: controller.signal,
    });
    if (!res || !res.ok) return null;
    const data = await res.json();
    return parseGeoResponse(data);
  } catch (_) {
    return null;
  } finally {
    clearTimeout(timer);
  }
}
