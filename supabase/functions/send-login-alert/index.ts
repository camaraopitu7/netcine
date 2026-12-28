// Edge Function: envia o e-mail de aviso de login em dispositivo desconhecido.
//
// Fluxo:
//  - Database Webhook (INSERT em public.cloud_login_alerts) chama esta função com o
//    payload padrão `{ type, table, record, old_record }`.
//  - Também aceita `{ "mode": "pending" }` para reprocessar a fila pendente (cron/manual).
//
// Segredos (configurados no painel do Supabase, nunca no app):
//  - LOGIN_ALERT_WEBHOOK_SECRET  header `x-netcine-webhook-secret` (obrigatório)
//  - GMAIL_USER                  conta Gmail autenticada no SMTP (ex.: conta@gmail.com)
//  - GMAIL_APP_PASSWORD          senha de app do Gmail (nunca a senha da conta)
//  - LOGIN_ALERT_FROM            remetente, ex.: `Netcine <conta@gmail.com>`
//  - LOGIN_ALERT_REPLY_TO        opcional
//  - LOGIN_ALERT_SECURITY_URL    opcional (padrão: site do Netcine)
//  - SMTP_HOSTNAME / SMTP_PORT   opcionais (padrão: smtp.gmail.com / 465)
//  - SUPABASE_URL / SUPABASE_SERVICE_ROLE_KEY são injetados pelo Supabase.
//
// Nenhum segredo, e-mail ou token é gravado em log.

import { SMTPClient } from "https://deno.land/x/denomailer@1.6.0/mod.ts";
import { renderLoginAlertEmail } from "./email.mjs";
import { lookupApproximateLocation } from "./location.mjs";

interface AlertRow {
  id: number | string;
  user_id: string;
  session_id?: string | null;
  device_key: string;
  platform: "phone" | "tv" | string;
  app_version: string;
  device_name?: string | null;
  device_model?: string | null;
  ip?: string | null;
  created_at: string;
  status: string;
  attempts: number;
  last_error?: string | null;
}

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json; charset=utf-8" },
  });

function secretsEqual(a: string, b: string): boolean {
  const aa = new TextEncoder().encode(a);
  const bb = new TextEncoder().encode(b);
  if (aa.length !== bb.length) return false;
  let diff = 0;
  for (let i = 0; i < aa.length; i += 1) diff |= aa[i] ^ bb[i];
  return diff === 0;
}

function config() {
  const supabaseUrl = (Deno.env.get("SUPABASE_URL") ?? "").replace(/\/+$/, "");
  const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";
  const smtpPort = Number(Deno.env.get("SMTP_PORT") ?? "465");
  return {
    supabaseUrl,
    serviceKey,
    webhookSecret: Deno.env.get("LOGIN_ALERT_WEBHOOK_SECRET") ?? "",
    smtpHostname: Deno.env.get("SMTP_HOSTNAME") ?? "smtp.gmail.com",
    smtpPort: Number.isInteger(smtpPort) && smtpPort > 0 ? smtpPort : 465,
    smtpUsername: Deno.env.get("GMAIL_USER") ?? "",
    smtpPassword: Deno.env.get("GMAIL_APP_PASSWORD") ?? "",
    from: Deno.env.get("LOGIN_ALERT_FROM") ?? "",
    replyTo: Deno.env.get("LOGIN_ALERT_REPLY_TO") ?? "",
    securityUrl: Deno.env.get("LOGIN_ALERT_SECURITY_URL") ?? "",
  };
}

type Cfg = ReturnType<typeof config>;

function mailConfigured(cfg: Cfg): boolean {
  return Boolean(cfg.smtpHostname && cfg.smtpUsername && cfg.smtpPassword && cfg.from);
}

async function rest(
  cfg: Cfg,
  path: string,
  init: RequestInit = {},
): Promise<Response> {
  const headers = new Headers(init.headers);
  headers.set("apikey", cfg.serviceKey);
  headers.set("Authorization", `Bearer ${cfg.serviceKey}`);
  if (init.body && !headers.has("Content-Type")) {
    headers.set("Content-Type", "application/json");
  }
  return fetch(`${cfg.supabaseUrl}/rest/v1/${path}`, { ...init, headers });
}

async function claimAlert(cfg: Cfg, id: string): Promise<AlertRow | null> {
  const res = await rest(
    cfg,
    `cloud_login_alerts?id=eq.${encodeURIComponent(id)}&status=eq.pending&select=*`,
    {
      method: "PATCH",
      headers: { Prefer: "return=representation" },
      body: JSON.stringify({ status: "sending" }),
    },
  );
  if (!res.ok) throw new Error(`claim_failed_${res.status}`);
  const rows = await res.json();
  return Array.isArray(rows) && rows.length > 0 ? (rows[0] as AlertRow) : null;
}

async function patchAlert(
  cfg: Cfg,
  id: string,
  fields: Record<string, unknown>,
): Promise<void> {
  const res = await rest(
    cfg,
    `cloud_login_alerts?id=eq.${encodeURIComponent(id)}`,
    {
      method: "PATCH",
      headers: { Prefer: "return=minimal" },
      body: JSON.stringify(fields),
    },
  );
  if (!res.ok) throw new Error(`update_failed_${res.status}`);
}

async function recipientEmail(cfg: Cfg, userId: string): Promise<string | null> {
  const res = await fetch(
    `${cfg.supabaseUrl}/auth/v1/admin/users/${encodeURIComponent(userId)}`,
    {
      headers: {
        apikey: cfg.serviceKey,
        Authorization: `Bearer ${cfg.serviceKey}`,
        Accept: "application/json",
      },
    },
  );
  if (res.status === 404) return null;
  if (!res.ok) throw new Error(`auth_admin_${res.status}`);
  const user = await res.json();
  const email = typeof user?.email === "string" ? user.email.trim() : "";
  return email || null;
}

async function sendWithSmtp(
  cfg: Cfg,
  to: string,
  mail: { subject: string; html: string; text: string },
): Promise<void> {
  const client = new SMTPClient({
    connection: {
      hostname: cfg.smtpHostname,
      port: cfg.smtpPort,
      tls: cfg.smtpPort === 465,
      auth: {
        username: cfg.smtpUsername,
        password: cfg.smtpPassword,
      },
    },
  });
  try {
    await client.send({
      from: cfg.from,
      to,
      subject: mail.subject,
      content: mail.text,
      html: mail.html,
      ...(cfg.replyTo ? { replyTo: cfg.replyTo } : {}),
    });
  } finally {
    try {
      await client.close();
    } catch (_) {
      // Fechar a conexão não pode esconder o erro real do envio.
    }
  }
}

async function processAlert(cfg: Cfg, id: string) {
  const alert = await claimAlert(cfg, id);
  if (!alert) return { id, result: "skipped" };

  const baseAttempts = Number.isFinite(Number(alert.attempts))
    ? Number(alert.attempts)
    : 0;
  const attempts = baseAttempts + 1;
  let recipient = "";
  let geo: Awaited<ReturnType<typeof lookupApproximateLocation>> = null;

  try {
    // Apaga o IP da fila antes de qualquer outra chamada de rede: ele fica em memória
    // só o tempo da consulta de localização e não sobrevive a retentativas.
    const ip = alert.ip;
    if (ip) {
      await patchAlert(cfg, id, { ip: null });
      geo = await lookupApproximateLocation(ip);
    }
    const to = await recipientEmail(cfg, alert.user_id);
    recipient = to || "";
    if (!to) {
      await patchAlert(cfg, id, {
        status: "skipped",
        attempts,
        last_error: "recipient_unavailable",
        ip: null,
      });
      return { id, result: "skipped" };
    }

    const mail = renderLoginAlertEmail({
      platform: alert.platform,
      appVersion: alert.app_version,
      deviceName: alert.device_name ?? "",
      deviceModel: alert.device_model ?? "",
      location: geo?.location ?? "",
      timeZone: geo?.timeZone ?? undefined,
      occurredAt: alert.created_at,
      securityUrl: cfg.securityUrl || undefined,
    });
    await sendWithSmtp(cfg, to, mail);
    await patchAlert(cfg, id, {
      status: "sent",
      attempts,
      sent_at: new Date().toISOString(),
      last_error: null,
      ip: null,
    });
    return { id, result: "sent" };
  } catch (err) {
    const message = String(err instanceof Error ? err.message : err)
      .split(cfg.smtpPassword || "\u0000")
      .join("***")
      .split(recipient || "\u0000")
      .join("***")
      .replace(/\s+/g, " ")
      .slice(0, 280);
    const exhausted = attempts >= 3;
    try {
      await patchAlert(cfg, id, {
        status: exhausted ? "failed" : "pending",
        attempts,
        last_error: message,
        ...(exhausted ? { ip: null } : {}),
      });
    } catch (_) {
      // Falha ao atualizar a fila não pode virar log com dados sensíveis.
    }
    return { id, result: exhausted ? "failed" : "retry", error: message };
  }
}

async function pendingIds(cfg: Cfg): Promise<string[]> {
  const res = await rest(
    cfg,
    "cloud_login_alerts?status=eq.pending&order=created_at.asc&limit=20&select=id",
  );
  if (!res.ok) throw new Error(`pending_failed_${res.status}`);
  const rows = await res.json();
  return Array.isArray(rows)
    ? rows.map((r) => String(r?.id ?? "")).filter((id) => /^\d+$/.test(id))
    : [];
}

Deno.serve(async (req) => {
  if (req.method !== "POST") return json({ error: "method_not_allowed" }, 405);

  const cfg = config();
  if (!cfg.webhookSecret) return json({ error: "webhook_secret_not_configured" }, 500);
  const provided = req.headers.get("x-netcine-webhook-secret") ?? "";
  if (!secretsEqual(provided, cfg.webhookSecret)) {
    return json({ error: "unauthorized" }, 401);
  }
  if (!cfg.supabaseUrl || !cfg.serviceKey) {
    return json({ error: "supabase_env_missing" }, 500);
  }

  let payload: any;
  try {
    payload = await req.json();
  } catch (_) {
    return json({ error: "invalid_json" }, 400);
  }

  const recordId = payload?.record?.id;
  if (recordId !== undefined && recordId !== null) {
    const id = String(recordId);
    if (!/^\d+$/.test(id)) return json({ error: "invalid_alert_id" }, 400);
    if (!mailConfigured(cfg)) return json({ error: "mail_not_configured" }, 503);
    try {
      const outcome = await processAlert(cfg, id);
      if (outcome.result === "retry" || outcome.result === "failed") {
        return json({ ok: false, outcome }, outcome.result === "retry" ? 502 : 500);
      }
      return json({ ok: true, outcome });
    } catch (_) {
      return json({ ok: false, error: "processing_failed" }, 500);
    }
  }

  if (payload?.mode === "pending") {
    if (!mailConfigured(cfg)) return json({ error: "mail_not_configured" }, 503);
    try {
      const ids = await pendingIds(cfg);
      const results = [];
      for (const id of ids) results.push(await processAlert(cfg, id));
      return json({ ok: true, processed: results.length, results });
    } catch (_) {
      return json({ ok: false, error: "processing_failed" }, 500);
    }
  }

  return json({ error: "unsupported_payload" }, 400);
});
