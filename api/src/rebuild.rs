//! Restart recovery: re-adopt streams that are still publishing in MediaMTX.

use crate::media_hooks::parse_media_path;
use serde::Deserialize;
use std::path::Path;

#[derive(Deserialize)]
struct PathList {
    #[serde(default)]
    items: Vec<PathItem>,
}

#[derive(Deserialize)]
struct PathItem {
    name: String,
    #[serde(default)]
    online: bool,
}

/// `(id, token)` of every online `live/<id>_<token>` path in a `/v3/paths/list` response.
pub fn streams_from_paths(json: &str) -> Vec<(String, String)> {
    let Ok(list) = serde_json::from_str::<PathList>(json) else {
        return Vec::new();
    };
    list.items.iter().filter(|i| i.online).filter_map(|i| parse_media_path(&i.name)).collect()
}

/// Fetches the raw `/v3/paths/list` body from MediaMTX.
pub async fn fetch_paths(api_url: &str) -> Result<String, reqwest::Error> {
    reqwest::get(format!("{api_url}/v3/paths/list?itemsPerPage=1000"))
        .await?
        .error_for_status()?
        .text()
        .await
}

/// Deletes every directory under `hls_root` whose name is not in `keep_ids`.
pub fn purge_orphans(hls_root: &Path, keep_ids: &[String]) {
    let Ok(entries) = std::fs::read_dir(hls_root) else { return };
    for entry in entries.flatten() {
        if keep_ids.iter().any(|k| entry.file_name() == k.as_str()) {
            continue;
        }
        let path = entry.path();
        let result = if path.is_dir() { std::fs::remove_dir_all(&path) } else { std::fs::remove_file(&path) };
        if let Err(e) = result {
            eprintln!("cannot remove {}: {e}", path.display());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    // Item shape captured from MediaMTX 1.21.3 GET /v3/paths/list; the offline
    // entry is the same item with "online": false.
    const SAMPLE: &str = r#"{"itemCount":4,"pageCount":1,"items":[
      {"name":"live/abc_def","confName":"all_others","ready":true,"available":true,"online":true,
       "source":{"type":"rtmpConn","id":"9c775b2a"},"tracks":["H264"],"readers":[],"inboundBytes":25098},
      {"name":"live/off1_tok","confName":"all_others","ready":false,"available":false,"online":false,
       "source":null,"tracks":[],"readers":[]},
      {"name":"other/x_y","confName":"all_others","ready":true,"online":true},
      {"name":"live/bad","confName":"all_others","ready":true,"online":true}]}"#;

    #[test]
    fn rebuild_keeps_online_live_paths_only() {
        assert_eq!(streams_from_paths(SAMPLE), vec![("abc".to_string(), "def".to_string())]);
        assert!(streams_from_paths("not json").is_empty());
    }

    #[test]
    fn purge_keeps_only_listed_dirs() {
        let dir = tempfile::tempdir().unwrap();
        for d in ["keep", "drop"] {
            std::fs::create_dir(dir.path().join(d)).unwrap();
        }
        purge_orphans(dir.path(), &["keep".to_string()]);
        assert!(dir.path().join("keep").exists());
        assert!(!dir.path().join("drop").exists());
    }
}
