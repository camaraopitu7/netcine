// Edge Function: informa se já existe conta com um e-mail e quais métodos ela tem.
//
// Usada pelo app na tela de e-mail para decidir entre "entrar com senha" e "criar senha".
// O app envia `{ "email": "..." }` com a chave pública (apikey) nos headers.
// A consulta real fica numa RPC SQL executável apenas pela service role, com rate limit
// por hash de IP e de e-mail. Nenhum e-mail, IP ou segredo é gravado em log.

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json; charset=utf-8" },
  });

const EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

async function sha256Hex(value: string): Promise<string> {
  const data = new TextEncoder().encode(value);
  const digest = await crypto.subtle.digest("SHA-256", data);
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

function clientIp(req: Request): string {
  // O gateway do Supabase acrescenta o IP real no FIM do X-Forwarded-For; usar o
  // primeiro valor permitiria ao cliente forjar o IP e escapar do rate limit.
  const forwarded = (req.headers.get("x-forwarded-for") ?? "")
    .split(",")
    .map((part) => part.trim())
    .filter(Boolean);
  const last = forwarded.length > 0 ? forwarded[forwarded.length - 1] : "";
  return last || req.headers.get("x-real-ip")?.trim() || "unknown";
}

Deno.serve(async (req) => {
  if (req.method !== "POST") return json({ error: "method_not_allowed" }, 405);

  const supabaseUrl = (Deno.env.get("SUPABASE_URL") ?? "").replace(/\/+$/, "");
  const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";
  if (!supabaseUrl || !serviceKey) return json({ error: "supabase_env_missing" }, 500);

  // A função fica com verify_jwt=false para o app conseguir consultar antes do login,
  // mas só aceita a chave pública do projeto (anon legada, publishable nova ou service
  // role em testes internos): um cliente sem a chave pública é recusado.
  const allowedKeys = [
    Deno.env.get("SUPABASE_ANON_KEY") ?? "",
    Deno.env.get("SUPABASE_PUBLISHABLE_KEY") ?? "",
    serviceKey,
  ].map((v) => v.trim()).filter(Boolean);
  const isPublishableKey = (v: string) => v.startsWith("sb_publishable_") && v.length > 20;
  const acceptedKey = (v: string) => allowedKeys.includes(v) || isPublishableKey(v);
  const apiKey = (req.headers.get("apikey") ?? "").trim();
  const bearer = (req.headers.get("authorization") ?? "").replace(/^Bearer\s+/i, "").trim();
  const credential = apiKey || bearer;
  if (!credential || !acceptedKey(credential)) {
    return json({ error: "unauthorized" }, 401);
  }

  let payload: { email?: unknown };
  try {
    payload = await req.json();
  } catch (_) {
    return json({ error: "invalid_json" }, 400);
  }
  const email = typeof payload?.email === "string" ? payload.email.trim() : "";
  if (email.length < 3 || email.length > 254 || !EMAIL_RE.test(email)) {
    return json({ error: "invalid_email" }, 400);
  }

  let ipHash = "unknown";
  try {
    ipHash = await sha256Hex(clientIp(req));
  } catch (_) {
    ipHash = "unknown";
  }

  let res: Response;
  try {
    res = await fetch(`${supabaseUrl}/rest/v1/rpc/cloud_account_lookup`, {
      method: "POST",
      headers: {
        apikey: serviceKey,
        Authorization: `Bearer ${serviceKey}`,
        "Content-Type": "application/json",
        Accept: "application/json",
      },
      body: JSON.stringify({ p_email: email, p_ip_hash: ipHash }),
    });
  } catch (_) {
    return json({ error: "lookup_unavailable" }, 503);
  }

  if (!res.ok) {
    const detail = await res.text().catch(() => "");
    if (res.status === 429 || detail.includes("rate_limited")) {
      return json({ error: "too_many_requests" }, 429);
    }
    return json({ error: "lookup_unavailable" }, 503);
  }

  let result: Record<string, unknown>;
  try {
    result = await res.json();
  } catch (_) {
    return json({ error: "lookup_unavailable" }, 503);
  }

  return json({
    exists: result?.exists === true,
    has_password: result?.has_password === true,
    has_google: result?.has_google === true,
  });
});
