//! Núcleo do Netcine.
//!
//! Faz o trabalho pesado de dados do app, fora da JVM:
//!  - `rank_streams`: filtra, remove duplicados e ordena as fontes de vídeo
//!    (dublado em português primeiro, depois a melhor qualidade).
//!  - `dedupe_metas`: remove títulos repetidos vindos de vários add-ons.
//!
//! A ponte com o Kotlin é feita por JNI (funções `Java_com_lumen_app_NativeCore_*`).
//!
//! Otimizações desta versão (o resultado é idêntico ao anterior):
//!  - o JSON é lido uma única vez e os objetos são alterados no lugar, sem `clone()`;
//!  - o texto de cada fonte é minúsculo uma única vez e reaproveitado em todas as buscas;
//!  - a ordenação usa chave pré-calculada, estável (empates mantêm a ordem do add-on);
//!  - a saída é escrita direto no buffer, com capacidade já reservada;
//!  - nenhuma alocação por item além do texto de busca.

use jni::objects::{JObject, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use serde_json::{Map, Value};
use std::collections::HashSet;
use std::panic::{catch_unwind, AssertUnwindSafe};

// "português" sozinho não vale: aparece também em "legendado em português".
// "dual" sozinho também não vale: releases indianas marcam "DUAL" para hindi+inglês.
// O idioma declarado em `audioLanguages` (ex.: ["pt-BR"]) confirma a dublagem.
const DUB_MARKS: [&str; 10] = [
    "dublado",
    "dublada",
    "dublagem",
    "pt-br",
    "ptbr",
    "dub pt",
    "audio pt",
    "audio em portugues",
    "audio portugues",
    "🇧🇷",
];
const BAD_MARKS: [&str; 6] = ["hdcam", "camrip", "telesync", "hdts", "telecine", " cam "];
const AD_MARKS: [&str; 28] = [
    "audiodescri",
    "audiodescrito",
    "audiodescrita",
    "audionarra",
    "audio descri",
    "audio-descri",
    "audio descrito",
    "audio description",
    "audio-description",
    "audio described",
    "audio narração",
    "audio narracao",
    "áudio descrição",
    "áudio-descrição",
    "áudio descrito",
    "audio descricao",
    "audio-descricao",
    "descrição de áudio",
    "descricao de audio",
    "audiodescricao",
    "audiodescrição",
    "descriptive audio",
    "descriptive video",
    "descriptive version",
    "described video",
    "narração descritiva",
    "narracao descritiva",
    "dvs",
];

#[inline]
fn has_any(text: &str, marks: &[&str]) -> bool {
    marks.iter().any(|m| text.contains(m))
}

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

fn score(res: u32, dubbed: bool, hdr: bool, bad: bool) -> i64 {
    // Fase 6: dublado em pt-BR primeiro; depois 4K > 1080p > 720p > 480p > 360p.
    // O 4K é aproveitado quando vem junto das outras fontes; 480p continua na
    // lista como reserva quando não há fonte melhor.
    let mut s: i64 = match res {
        2160 => 460,
        1080 => 420,
        720 => 380,
        480 => 300,
        360 => 100,
        _ => 250,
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
    // "notWebReady" não entra aqui: o app só recebe links diretos http(s) e
    // toca todos no player embutido. Muitos add-ons marcam bons servidores 1080p
    // com esse aviso; penalizar fazia um 720p lento passar na frente deles.
    s
}

/// Junta `name`, `title` e `description` em um único texto minúsculo.
/// Minusculiza direto no buffer de saída, sem criar o texto intermediário:
/// esta é a função mais chamada pelo ranking de fontes.
fn search_text(obj: &Map<String, Value>) -> String {
    let mut len = 0usize;
    for key in ["name", "title", "description", "filename", "file"] {
        if let Some(s) = obj.get(key).and_then(Value::as_str) {
            len += s.len() + 1;
        }
    }
    let mut text = String::with_capacity(len);
    for key in ["name", "title", "description", "filename", "file"] {
        if let Some(s) = obj.get(key).and_then(Value::as_str) {
            if !text.is_empty() {
                text.push(' ');
            }
            for ch in s.chars() {
                for lower in ch.to_lowercase() {
                    text.push(lower);
                }
            }
        }
    }
    text
}

/// Texto visível do título (sem URL, filename ou descrição) para evidência de áudio.
fn label_text(obj: &Map<String, Value>) -> String {
    let mut text = String::new();
    for key in ["name", "title"] {
        if let Some(s) = obj.get(key).and_then(Value::as_str) {
            if !text.is_empty() {
                text.push(' ');
            }
            for ch in s.chars() {
                for lower in ch.to_lowercase() {
                    text.push(lower);
                }
            }
        }
    }
    text
}

fn parse_array(input: &str) -> Option<Vec<Value>> {
    match serde_json::from_str::<Value>(input) {
        Ok(Value::Array(a)) => Some(a),
        _ => None,
    }
}

fn is_pt_lang(raw: &str) -> bool {
    let t = raw.trim().to_lowercase();
    if t.is_empty() {
        return false;
    }
    if t == "pt"
        || t.starts_with("pt-")
        || t.starts_with("pt_")
        || t == "ptbr"
        || t == "por"
        || t == "pob"
        || t.contains("portug")
    {
        return true;
    }
    // "[pt]", "pt_BR", "pt-BR" em rótulos.
    t.split(|c: char| !c.is_alphanumeric())
        .any(|tok| tok == "pt" || tok == "ptbr" || tok == "pob")
}

fn declared_audio_langs(obj: &Map<String, Value>) -> Vec<String> {
    let mut out = Vec::new();
    let mut push_text = |text: &str| {
        for part in text.split(|c| c == ',' || c == ';' || c == '/' || c == '|') {
            let p = part.trim();
            if !p.is_empty() {
                out.push(p.to_string());
            }
        }
    };
    match obj.get("audioLanguages") {
        Some(Value::Array(list)) => {
            for v in list {
                if let Some(s) = v.as_str() {
                    push_text(s);
                }
            }
        }
        Some(Value::String(text)) => push_text(text),
        _ => {}
    }
    out
}

/// O add-on declarou áudio em português? Aceita array (`["pt-BR","en"]`) ou texto.
fn has_pt_audio(obj: &Map<String, Value>) -> bool {
    // Só metadado declarado pelo add-on. URL, nome de arquivo e descrição não
    // são adivinhados como idioma de áudio (evita "pt" de "Pt.1" ou legenda pt).
    declared_audio_langs(obj).iter().any(|l| is_pt_lang(l))
}

/// Recebe um array JSON de fontes e devolve outro, filtrado e ordenado.
/// Cada item ganha os campos `quality`, `dubbed`, `audioDescription` e `score`.
pub fn rank_streams(input: &str) -> String {
    let items = match parse_array(input) {
        Some(a) => a,
        None => return "[]".to_string(),
    };

    let mut seen: HashSet<String> = HashSet::with_capacity(items.len());
    let mut out: Vec<(i64, Value)> = Vec::with_capacity(items.len());

    for item in items {
        // Consome o item: o objeto é alterado no lugar, sem cópia.
        let mut obj = match item {
            Value::Object(o) => o,
            _ => continue,
        };

        let url = match obj.get("url").and_then(Value::as_str) {
            Some(u) => u.trim(),
            None => "",
        };
        // O player embutido só toca links diretos (http/https).
        if !(url.starts_with("http://") || url.starts_with("https://")) {
            continue;
        }
        if !seen.insert(url.to_string()) {
            continue;
        }

        let text = search_text(&obj);
        let label = label_text(&obj);
        let res = resolution(&text);
        let flag = |k: &str| obj.get(k).and_then(Value::as_bool).unwrap_or(false);
        let explicit_dub = flag("dubbed") || flag("adPortuguese");
        let text_dub = label.lines().any(|line| {
            let sub_line = line.contains("legenda") || line.contains("subtitl") || line.contains("subs");
            if sub_line && !["dublado", "dublada", "dublagem"].iter().any(|m| line.contains(m)) {
                false
            } else {
                has_any(line, &DUB_MARKS)
            }
        });
        // Quando o add-on declara a lista de idiomas de áudio, ela é a
        // autoridade: título "Dublado" não pode contradizer ["en"].
        let declared = declared_audio_langs(&obj);
        let dubbed = explicit_dub
            || if !declared.is_empty() {
                declared.iter().any(|l| is_pt_lang(l))
            } else {
                text_dub
            };
        let hdr = text.contains("hdr");
        let audio_description = flag("audioDescription") || flag("ad") || has_any(&text, &AD_MARKS);
        let bad = has_any(&text, &BAD_MARKS);
        let sc = score(res, dubbed, hdr, bad);

        obj.insert("quality".into(), Value::from(quality_label(res)));
        obj.insert("dubbed".into(), Value::from(dubbed));
        obj.insert("audioDescription".into(), Value::from(audio_description));
        obj.insert("score".into(), Value::from(sc));
        out.push((sc, Value::Object(obj)));
    }

    // sort_by é estável: empates mantêm a ordem original do add-on.
    out.sort_by(|a, b| b.0.cmp(&a.0));
    let list: Vec<Value> = out.into_iter().map(|(_, v)| v).collect();
    serde_json::to_string(&list).unwrap_or_else(|_| "[]".to_string())
}

/// Recebe um array de objetos com `id` e devolve só o primeiro de cada id.
pub fn dedupe_metas(input: &str) -> String {
    let items = match parse_array(input) {
        Some(a) => a,
        None => return "[]".to_string(),
    };
    let mut seen: HashSet<String> = HashSet::with_capacity(items.len());
    let mut out: Vec<Value> = Vec::with_capacity(items.len());
    for item in items {
        let keep = match item.get("id").and_then(Value::as_str) {
            Some(id) if !id.is_empty() => seen.insert(id.to_string()),
            _ => false,
        };
        if keep {
            out.push(item);
        }
    }
    serde_json::to_string(&out).unwrap_or_else(|_| "[]".to_string())
}

// ---------------------------------------------------------------- JNI

/// Limite de entrada vinda do Kotlin pela fronteira JNI (4 MiB em bytes UTF-8).
const MAX_JNI_INPUT_BYTES: usize = 4 * 1024 * 1024;

fn read_arg(env: &mut JNIEnv, s: &JString) -> String {
    // A checagem principal é feita no Kotlin antes do JNI; aqui é defesa em profundidade.
    env.get_string(s)
        .map(|j| {
            let text: String = j.into();
            if text.len() > MAX_JNI_INPUT_BYTES { String::new() } else { text }
        })
        .unwrap_or_default()
}

fn too_large(text: &str) -> bool {
    text.len() > MAX_JNI_INPUT_BYTES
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
    if too_large(&text) {
        return respond(&mut env, "[]".to_string());
    }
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
    if too_large(&text) {
        return respond(&mut env, "[]".to_string());
    }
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
    fn empate_mantem_a_ordem_do_addon() {
        let input = r#"[
            {"name":"WEB 720p","url":"http://1"},
            {"name":"WEB 720p","url":"http://2"},
            {"name":"WEB 720p","url":"http://3"}
        ]"#;
        let out: Value = serde_json::from_str(&rank_streams(input)).unwrap();
        let urls: Vec<&str> = out
            .as_array()
            .unwrap()
            .iter()
            .map(|v| v["url"].as_str().unwrap())
            .collect();
        assert_eq!(urls, ["http://1", "http://2", "http://3"]);
    }

    #[test]
    fn url_com_espacos_e_comparada_sem_eles() {
        let input = r#"[
            {"name":"A","url":"  http://a  "},
            {"name":"B","url":"http://a"}
        ]"#;
        let out: Value = serde_json::from_str(&rank_streams(input)).unwrap();
        assert_eq!(out.as_array().unwrap().len(), 1);
    }

    #[test]
    fn dedupe_mantem_o_primeiro() {
        let input = r#"[{"id":"tt1"},{"id":"tt2"},{"id":"tt1"},{"nome":"sem id"}]"#;
        let out: Value = serde_json::from_str(&dedupe_metas(input)).unwrap();
        assert_eq!(out.as_array().unwrap().len(), 2);
    }

    #[test]
    fn maiusculas_com_acento_ainda_detectam_dublado_e_ad() {
        let input = r#"[
            {"name":"FILME 1080P DUBLADO ÁUDIO DESCRIÇÃO","url":"http://pt"}
        ]"#;
        let out: Value = serde_json::from_str(&rank_streams(input)).unwrap();
        let item = &out.as_array().unwrap()[0];
        assert_eq!(item["dubbed"], true);
        assert_eq!(item["audioDescription"], true);
    }

    #[test]
    fn idioma_pt_declarado_conta_como_dublado() {
        let input = r#"[
            {"name":"Servidor A","title":"Stranger Things T01E01","audioLanguages":["pt-BR","en"],"url":"http://pt"},
            {"name":"Servidor B","title":"Outer Banks","audioLanguages":["en"],"url":"http://en"},
            {"name":"Servidor C","title":"Filme","audioLanguages":"pt-BR, en","url":"http://pt2"}
        ]"#;
        let out: Value = serde_json::from_str(&rank_streams(input)).unwrap();
        let arr = out.as_array().unwrap();
        let by_url = |u: &str| arr.iter().find(|v| v["url"] == u).unwrap();
        assert_eq!(by_url("http://pt")["dubbed"], true);
        assert_eq!(by_url("http://en")["dubbed"], false);
        assert_eq!(by_url("http://pt2")["dubbed"], true);
    }

    #[test]
    fn idioma_nao_e_adivinhado_por_url_filename_ou_descricao() {
        let input = r#"[
            {"name":"Iracemaflix","title":"Stranger Things S01E01","url":"https://cdn.example/series/abc/1080p/pt_Portugu%C3%AAs.m3u8"},
            {"name":"Iracemaflix","title":"Stranger Things S01E01","filename":"Stranger.Things.S01E01.DUBLADO.mkv","url":"https://cdn.example/series/abc/1080p/en_English.m3u8"},
            {"name":"Outro","title":"Filme","description":"Versão dublada em português","url":"https://cdn.example/audio_en_pt/1080p/index.m3u8"},
            {"name":"Declarado","title":"Filme","audioLanguages":["pt-BR"],"url":"https://cdn.example/audio_en_pt/outro.m3u8"},
            {"name":"Explicito","title":"Filme","dubbed":true,"url":"https://cdn.example/sem_marca.m3u8"}
        ]"#;
        let out: Value = serde_json::from_str(&rank_streams(input)).unwrap();
        let arr = out.as_array().unwrap();
        let by_url = |part: &str| arr.iter().find(|v| v["url"].as_str().unwrap().contains(part)).unwrap();
        assert_eq!(by_url("pt_Portugu")["dubbed"], false);
        assert_eq!(by_url("en_English")["dubbed"], false);
        assert_eq!(by_url("audio_en_pt/1080p/index")["dubbed"], false);
        assert_eq!(by_url("audio_en_pt/outro.m3u8")["dubbed"], true);
        assert_eq!(by_url("sem_marca")["dubbed"], true);
    }

    #[test]
    fn rotulo_visivel_de_dublado_conta_como_evidencia() {
        let input = r#"[
            {"name":"Servidor A","title":"Stranger Things S01E01 Dublado","url":"http://dub"},
            {"name":"Servidor B","title":"Legendas pt-BR","url":"http://sub"}
        ]"#;
        let out: Value = serde_json::from_str(&rank_streams(input)).unwrap();
        let arr = out.as_array().unwrap();
        let by_url = |u: &str| arr.iter().find(|v| v["url"] == u).unwrap();
        assert_eq!(by_url("http://dub")["dubbed"], true);
        assert_eq!(by_url("http://sub")["dubbed"], false);
    }

    #[test]
    fn dual_sem_portugues_nao_e_dublado() {
        let input = r#"[
            {"name":"Movies4u","title":"The Night Agent S01E01 WEB-DL NF DUAL","url":"http://x"}
        ]"#;
        let out: Value = serde_json::from_str(&rank_streams(input)).unwrap();
        assert_eq!(out.as_array().unwrap()[0]["dubbed"], false);
    }

    #[test]
    fn fase6_4k_vem_antes_de_1080p_720p_e_480p() {
        let input = r#"[
            {"name":"A 480p Dublado","url":"http://a"},
            {"name":"B 1080p Dublado","url":"http://b"},
            {"name":"C 4K Dublado","url":"http://c"},
            {"name":"D 720p Dublado","url":"http://d"}
        ]"#;
        let out: Value = serde_json::from_str(&rank_streams(input)).unwrap();
        let urls: Vec<&str> = out
            .as_array()
            .unwrap()
            .iter()
            .map(|v| v["url"].as_str().unwrap())
            .collect();
        assert_eq!(urls, ["http://c", "http://b", "http://d", "http://a"]);
    }

    #[test]
    fn entrada_invalida_nao_quebra() {
        assert_eq!(rank_streams("não é json"), "[]");
        assert_eq!(dedupe_metas("{}"), "[]");
    }

    #[test]
    fn payload_acima_de_4_mib_e_rejeitado() {
        assert!(!too_large(&"a".repeat(MAX_JNI_INPUT_BYTES)));
        assert!(too_large(&"a".repeat(MAX_JNI_INPUT_BYTES + 1)));
    }
}
