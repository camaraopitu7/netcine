//! Núcleo do Netcine.
//!
//! Faz o trabalho pesado de dados do app, fora da JVM:
//!  - `rank_streams`: filtra, remove duplicados e ordena as fontes de vídeo
//!    (dublado em português primeiro, depois a melhor qualidade).
//!  - `dedupe_metas`: remove títulos repetidos vindos de vários add-ons.
//!
//! A ponte com o Kotlin é feita por JNI (funções `Java_com_lumen_app_NativeCore_*`).

use jni::objects::{JObject, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use serde_json::{json, Value};
use std::collections::HashSet;
use std::panic::{catch_unwind, AssertUnwindSafe};

// "português" sozinho não vale: aparece também em "legendado em português".
const DUB_MARKS: [&str; 7] = ["dublado", "dual", "pt-br", "ptbr", "dub pt", "audio pt", "🇧🇷"];
const BAD_MARKS: [&str; 6] = ["hdcam", "camrip", "telesync", "hdts", "telecine", " cam "];
const AD_MARKS: [&str; 6] = [
    "audiodescri",
    "audio descri",
    "audio-descri",
    "descriptive audio",
    "audiodescripci",
    "descriptive video",
];

fn resolution(text: &str) -> u32 {
    if text.contains("2160") || text.contains("4k") || text.contains("uhd") {
        2160
    } else if text.contains("1080") {
        1080
    } else if text.contains("720") {
        720
    } else if text.contains("480") || text.contains("576") {
        480
    } else if text.contains("360") {
        360
    } else {
        0
    }
}

fn quality_label(res: u32) -> &'static str {
    match res {
        2160 => "4K",
        1080 => "1080p",
        720 => "720p",
        480 => "480p",
        360 => "360p",
        _ => "",
    }
}

fn score(res: u32, dubbed: bool, hdr: bool, bad: bool, not_web_ready: bool) -> i64 {
    // 1080p vale mais que 4K de propósito: roda liso em qualquer celular.
    let mut s: i64 = match res {
        2160 => 380,
        1080 => 400,
        720 => 300,
        480 => 150,
        360 => 80,
        _ => 120,
    };
    if dubbed {
        s += 1000;
    }
    if hdr {
        s += 10;
    }
    if bad {
        s -= 600;
    }
    if not_web_ready {
        s -= 300;
    }
    s
}

/// Recebe um array JSON de fontes e devolve outro, filtrado e ordenado.
/// Cada item ganha os campos `quality`, `dubbed` e `score`.
pub fn rank_streams(input: &str) -> String {
    let parsed: Value = match serde_json::from_str(input) {
        Ok(v) => v,
        Err(_) => return "[]".to_string(),
    };
    let items = match parsed.as_array() {
        Some(a) => a,
        None => return "[]".to_string(),
    };

    let mut seen: HashSet<String> = HashSet::new();
    let mut out: Vec<(i64, Value)> = Vec::new();

    for item in items {
        let obj = match item.as_object() {
            Some(o) => o,
            None => continue,
        };
        let url = obj
            .get("url")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim()
            .to_string();
        // O player embutido só toca links diretos (http/https).
        if !(url.starts_with("http://") || url.starts_with("https://")) {
            continue;
        }
        if !seen.insert(url) {
            continue;
        }

        let text = ["name", "title", "description"]
            .iter()
            .filter_map(|k| obj.get(*k).and_then(Value::as_str))
            .collect::<Vec<_>>()
            .join(" ")
            .to_lowercase();

        let res = resolution(&text);
        let dubbed = DUB_MARKS.iter().any(|m| text.contains(m));
        let hdr = text.contains("hdr");
        let audio_description = AD_MARKS.iter().any(|m| text.contains(m));
        let bad = BAD_MARKS.iter().any(|m| text.contains(m));
        let not_web_ready = obj
            .get("notWebReady")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        let sc = score(res, dubbed, hdr, bad, not_web_ready);

        let mut o = obj.clone();
        o.insert("quality".into(), json!(quality_label(res)));
        o.insert("dubbed".into(), json!(dubbed));
        o.insert("audioDescription".into(), json!(audio_description));
        o.insert("score".into(), json!(sc));
        out.push((sc, Value::Object(o)));
    }

    // sort_by é estável: empates mantêm a ordem original do add-on.
    out.sort_by(|a, b| b.0.cmp(&a.0));
    let list: Vec<Value> = out.into_iter().map(|(_, v)| v).collect();
    serde_json::to_string(&list).unwrap_or_else(|_| "[]".to_string())
}

/// Recebe um array de objetos com `id` e devolve só o primeiro de cada id.
pub fn dedupe_metas(input: &str) -> String {
    let parsed: Value = match serde_json::from_str(input) {
        Ok(v) => v,
        Err(_) => return "[]".to_string(),
    };
    let items = match parsed.as_array() {
        Some(a) => a,
        None => return "[]".to_string(),
    };
    let mut seen: HashSet<String> = HashSet::new();
    let mut out: Vec<Value> = Vec::new();
    for item in items {
        let id = item.get("id").and_then(Value::as_str).unwrap_or("");
        if id.is_empty() || !seen.insert(id.to_string()) {
            continue;
        }
        out.push(item.clone());
    }
    serde_json::to_string(&out).unwrap_or_else(|_| "[]".to_string())
}

// ---------------------------------------------------------------- JNI

fn read_arg(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(|j| j.into()).unwrap_or_default()
}

fn respond(env: &mut JNIEnv, out: String) -> jstring {
    match env.new_string(out) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_lumen_app_NativeCore_rankStreamsNative<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    input: JString<'local>,
) -> jstring {
    let text = read_arg(&mut env, &input);
    let out = catch_unwind(AssertUnwindSafe(|| rank_streams(&text)))
        .unwrap_or_else(|_| "[]".to_string());
    respond(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_lumen_app_NativeCore_dedupeMetasNative<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    input: JString<'local>,
) -> jstring {
    let text = read_arg(&mut env, &input);
    let out = catch_unwind(AssertUnwindSafe(|| dedupe_metas(&text)))
        .unwrap_or_else(|_| "[]".to_string());
    respond(&mut env, out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dublado_vem_primeiro_e_links_invalidos_saem() {
        let input = r#"[
            {"name":"A 1080p","url":"http://a"},
            {"name":"B 720p Dublado","url":"http://b"},
            {"name":"torrent","url":"magnet:?xt=1"},
            {"name":"dup","url":"http://a"}
        ]"#;
        let out: Value = serde_json::from_str(&rank_streams(input)).unwrap();
        let arr = out.as_array().unwrap();
        assert_eq!(arr.len(), 2);
        assert_eq!(arr[0]["url"], "http://b");
        assert_eq!(arr[0]["dubbed"], true);
        assert_eq!(arr[1]["quality"], "1080p");
    }

    #[test]
    fn detecta_audiodescricao() {
        let input = r#"[
            {"name":"Filme 1080p Audiodescrição","url":"http://ad"},
            {"name":"Filme","url":"http://n"}
        ]"#;
        let out: Value = serde_json::from_str(&rank_streams(input)).unwrap();
        let ad = out
            .as_array()
            .unwrap()
            .iter()
            .find(|v| v["url"] == "http://ad")
            .unwrap();
        assert_eq!(ad["audioDescription"], true);
    }

    #[test]
    fn cam_fica_por_ultimo() {
        let input = r#"[
            {"name":"HDCAM 1080p","url":"http://x"},
            {"name":"WEB 720p","url":"http://y"}
        ]"#;
        let out: Value = serde_json::from_str(&rank_streams(input)).unwrap();
        assert_eq!(out[0]["url"], "http://y");
    }

    #[test]
    fn dedupe_mantem_o_primeiro() {
        let input = r#"[{"id":"tt1"},{"id":"tt2"},{"id":"tt1"},{"nome":"sem id"}]"#;
        let out: Value = serde_json::from_str(&dedupe_metas(input)).unwrap();
        assert_eq!(out.as_array().unwrap().len(), 2);
    }

    #[test]
    fn entrada_invalida_nao_quebra() {
        assert_eq!(rank_streams("não é json"), "[]");
        assert_eq!(dedupe_metas("{}"), "[]");
    }
}
