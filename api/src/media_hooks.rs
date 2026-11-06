//! Endpoints called by MediaMTX (auth) and by its run hooks. They are only
//! reachable on the internal network: `api` publishes no port and Caddy does
//! not proxy `/internal`.

use crate::routes::AppState;
use axum::{body::Bytes, extract::State, http::StatusCode, routing::post, Router};
use serde::Deserialize;
use std::net::IpAddr;
use std::time::{Instant, SystemTime, UNIX_EPOCH};

/// Splits `live/<id>_<token>` into `(id, token)`. Ids and tokens never contain `_`.
pub fn parse_media_path(path: &str) -> Option<(String, String)> {
    let (id, token) = path.strip_prefix("live/")?.split_once('_')?;
    (!id.is_empty() && !token.is_empty()).then(|| (id.to_string(), token.to_string()))
}

/// The subset of MediaMTX's auth request we use; other fields are ignored.
#[derive(Deserialize)]
struct AuthReq {
    #[serde(default)]
    action: String,
    #[serde(default)]
    path: String,
    #[serde(default)]
    ip: String,
}

async fn auth(State(s): State<AppState>, body: Bytes) -> StatusCode {
    let Ok(req) = serde_json::from_slice::<AuthReq>(&body) else {
        return StatusCode::UNAUTHORIZED;
    };
    let allowed = match req.action.as_str() {
        "publish" => parse_media_path(&req.path)
            .is_some_and(|(id, token)| s.registry.lock().unwrap().authorize_publish(&id, &token)),
        // Only the FFmpeg process inside the media container reads RTMP.
        "read" => req.ip.parse::<IpAddr>().is_ok_and(|ip| ip.to_canonical().is_loopback()),
        _ => false,
    };
    if allowed { StatusCode::OK } else { StatusCode::UNAUTHORIZED }
}

#[derive(Deserialize)]
struct HookReq {
    path: String,
}

#[derive(Clone, Copy)]
enum Hook {
    Online,
    HlsReady,
    Offline,
}

/// Always 200 so MediaMTX logs stay quiet; unknown streams or tokens change nothing.
async fn hook(s: AppState, body: Bytes, kind: Hook) -> StatusCode {
    let Ok(req) = serde_json::from_slice::<HookReq>(&body) else {
        return StatusCode::OK;
    };
    let Some((id, token)) = parse_media_path(&req.path) else {
        return StatusCode::OK;
    };
    let mut reg = s.registry.lock().unwrap();
    if !reg.authorize_publish(&id, &token) {
        return StatusCode::OK;
    }
    let now = Instant::now();
    match kind {
        Hook::Online => reg.on_online(&id, now),
        Hook::HlsReady => {
            let unix = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_secs());
            reg.on_hls_ready(&id, now, unix)
        }
        Hook::Offline => reg.on_offline(&id, now),
    }
    StatusCode::OK
}

pub fn router() -> Router<AppState> {
    Router::new()
        .route("/internal/media/auth", post(auth))
        .route("/internal/media/online", post(|st: State<AppState>, b: Bytes| hook(st.0, b, Hook::Online)))
        .route("/internal/media/hls-ready", post(|st: State<AppState>, b: Bytes| hook(st.0, b, Hook::HlsReady)))
        .route("/internal/media/offline", post(|st: State<AppState>, b: Bytes| hook(st.0, b, Hook::Offline)))
}
