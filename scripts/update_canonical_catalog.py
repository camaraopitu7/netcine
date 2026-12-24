#!/usr/bin/env python3
"""Gera o catálogo editorial canônico do Netcine (fase 5).

Fonte pública e estática: catálogos em pt-BR do FenixFlix (populares, recentes e
datas especiais). O resultado é gravado em dois lugares com o mesmo conteúdo:

- catalog/canonical_catalog.json  (servido pelo raw.githubusercontent.com)
- netcine/app/src/main/assets/canonical_catalog.json  (embutido no APK)

O app lê o embutido na primeira abertura e revalida o remoto em segundo plano.
Se a rede falhar, mantém o arquivo anterior (nunca esvazia o catálogo).
"""
from __future__ import annotations

import json
import os
import sys
import time
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REPO_OUT = ROOT / "catalog" / "canonical_catalog.json"
ASSET_OUT = ROOT / "netcine" / "app" / "src" / "main" / "assets" / "canonical_catalog.json"

UA = (
    "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
)
FENIX_BASE = (
    "https://fenixflix.fenixhub.online/"
    "qualities=1080p,720p,sd%7Caudio=dublado%7C"
    "catalogs=populares_movie,populares_series,recentes_movie,recentes_series,sazonal_movie,episodios_novos%7C"
    "fallback=1"
)

# (id da fileira, título exibido, tipo, catálogo de origem, limite de itens)
ROWS = [
    ("em_alta_filmes", "Em alta: filmes", "movie", "populares_fenix", 20),
    ("em_alta_series", "Em alta: séries", "series", "populares_fenix", 20),
    ("lancamentos_filmes", "Lançamentos: filmes", "movie", "recentes_servidor", 20),
    ("lancamentos_series", "Lançamentos: séries", "series", "recentes_servidor", 20),
    ("datas_especiais", "Datas especiais", "movie", "sazonal_fenix", 12),
]


def fetch_json(url: str, attempts: int = 3) -> dict | None:
    for attempt in range(attempts):
        try:
            req = urllib.request.Request(
                url,
                headers={
                    "User-Agent": UA,
                    "Accept": "application/json, text/plain, */*",
                    "Accept-Language": "pt-BR,pt;q=0.9,en;q=0.5",
                },
            )
            with urllib.request.urlopen(req, timeout=25) as resp:
                if resp.status != 200:
                    continue
                return json.loads(resp.read().decode("utf-8"))
        except Exception as exc:  # rede instável: tenta de novo com pausa
            if attempt == attempts - 1:
                print(f"falha ao buscar {url}: {exc}", file=sys.stderr)
            else:
                time.sleep(1.5 * (attempt + 1))
    return None


def clean_text(value, limit: int) -> str | None:
    if not isinstance(value, str):
        return None
    text = " ".join(value.split())
    if not text or text.lower() == "null":
        return None
    return text if len(text) <= limit else text[: limit - 1].rstrip() + "…"


def clean_item(raw: dict, row_type: str) -> dict | None:
    if not isinstance(raw, dict):
        return None
    mid = str(raw.get("id") or "").strip()
    name = clean_text(raw.get("name"), 120)
    if not mid or not name:
        return None
    typ = "series" if row_type == "series" else "movie"
    item = {"id": mid, "type": typ, "name": name}
    poster = clean_text(raw.get("poster"), 500)
    if poster and poster.startswith("http"):
        item["poster"] = poster
    background = clean_text(raw.get("background"), 500)
    if background and background.startswith("http"):
        item["background"] = background
    description = clean_text(raw.get("description"), 280)
    if description:
        item["description"] = description
    release = clean_text(raw.get("releaseInfo"), 32)
    if release:
        item["releaseInfo"] = release
    rating = raw.get("imdbRating") or raw.get("rating")
    if isinstance(rating, (int, float)) or (isinstance(rating, str) and rating.strip()):
        r = str(rating).strip()
        if r and r.lower() != "null":
            item["rating"] = r
    genres = raw.get("genres")
    if isinstance(genres, list):
        gs = [str(g).strip() for g in genres if str(g).strip()][:6]
        if gs:
            item["genres"] = gs
    return item


def load_existing() -> dict[str, dict]:
    for path in (ASSET_OUT, REPO_OUT):
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            rows = {}
            for row in data.get("rows", []):
                title = str(row.get("title") or "").strip()
                items = [it for it in row.get("items", []) if isinstance(it, dict) and it.get("id") and it.get("name")]
                if title and items:
                    rows[title] = {"title": title, "type": row.get("type", "movie"), "items": items}
            if rows:
                return rows
        except Exception:
            continue
    return {}


def main() -> int:
    previous = load_existing()
    out_rows = []
    for row_id, title, typ, catalog, limit in ROWS:
        url = f"{FENIX_BASE}/catalog/{typ}/{catalog}.json"
        data = fetch_json(url)
        raw_items = data.get("metas", []) if isinstance(data, dict) else []
        items = []
        seen = set()
        for raw in raw_items:
            item = clean_item(raw, typ)
            if not item or item["id"] in seen:
                continue
            seen.add(item["id"])
            items.append(item)
            if len(items) >= limit:
                break
        if not items:
            # Mantém a fileira anterior em vez de publicar um catálogo vazio.
            old = previous.get(title)
            if old:
                items = old["items"][:limit]
            else:
                continue
        out_rows.append(
            {
                "id": row_id,
                "title": title,
                "type": typ,
                "items": items,
            }
        )
    if not out_rows:
        print("Nenhuma fileira disponível; catálogo anterior mantido.", file=sys.stderr)
        return 0
    payload = {
        "version": 1,
        "updated": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "source": "FenixFlix (catálogos públicos em pt-BR)",
        "rows": out_rows,
    }
    text = json.dumps(payload, ensure_ascii=False, indent=2) + "\n"

    # Ignora o campo "updated" na comparação para evitar commits só de horário.
    def stable(s: str) -> str:
        try:
            d = json.loads(s)
            d.pop("updated", None)
            return json.dumps(d, ensure_ascii=False, sort_keys=True)
        except Exception:
            return ""

    changed = any(
        not path.exists() or stable(path.read_text(encoding="utf-8")) != stable(text)
        for path in (REPO_OUT, ASSET_OUT)
    )
    if not changed:
        print("Sem mudanças no catálogo canônico.")
        return 0
    for path in (REPO_OUT, ASSET_OUT):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")
        print(f"Catálogo gravado em {path.relative_to(ROOT)} ({sum(len(r['items']) for r in out_rows)} títulos)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
