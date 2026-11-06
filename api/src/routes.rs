use crate::config::Config;
use crate::registry::{
    EndError, HeartbeatError, NewStream, Orientation, StreamInfo, StreamRegistry, ValidationError,
};
use axum::{
    body::Bytes,
    extract::{DefaultBodyLimit, Path, State},
    http::{header::AUTHORIZATION, HeaderMap, StatusCode},
    routing::{get, post},
    Json, Router,
};
use serde::{de::DeserializeOwned, Deserialize, Serialize};
use serde_json::{json, Value};
use std::sync::{Arc, Mutex};
use std::time::Instant;

const BODY_LIMIT: usize = 16 * 1024;

#[derive(Clone)]
pub struct AppState {
    pub registry: Arc<Mutex<StreamRegistry>>,
    pub config: Arc<Config>,
}

type ApiError = (StatusCode, Json<Value>);

fn err(status: StatusCode, msg: &str) -> ApiError {
    (status, Json(json!({ "error": msg })))
}

fn parse<T: DeserializeOwned>(body: &Bytes) -> Result<T, ApiError> {
    serde_json::from_slice(body).map_err(|e| err(StatusCode::BAD_REQUEST, &format!("invalid request body: {e}")))
}

#[derive(Serialize)]
struct StreamView {
    #[serde(flatten)]
    info: StreamInfo,
    hls_url: String,
}

fn view(c: &Config, info: StreamInfo) -> StreamView {
    let hls_url = hls_url(c, &info.id);
    StreamView { info, hls_url }
}

fn hls_url(c: &Config, id: &str) -> String {
    format!("{}/hls/{}/master.m3u8", c.public_http_url, id)
}

#[derive(Deserialize)]
struct CreateReq {
    name: String,
    title: String,
    orientation: Orientation,
}

async fn create(State(s): State<AppState>, body: Bytes) -> Result<(StatusCode, Json<Value>), ApiError> {
    let req: CreateReq = parse(&body)?;
    let created = s
        .registry
        .lock()
        .unwrap()
        .create(
            NewStream { name: req.name, title: req.title, orientation: req.orientation },
            Instant::now(),
        )
        .map_err(|e| match e {
            ValidationError::Name => err(StatusCode::BAD_REQUEST, "name must be 1-50 characters"),
            ValidationError::Title => err(StatusCode::BAD_REQUEST, "title must be 1-100 characters"),
        })?;
    Ok((
        StatusCode::CREATED,
        Json(json!({
            "id": created.id,
            "manage_token": created.manage_token,
            "rtmp_url": format!("{}/live/{}_{}", s.config.public_rtmp_url, created.id, created.manage_token),
            "hls_url": hls_url(&s.config, &created.id),
        })),
    ))
}

async fn list(State(s): State<AppState>) -> Json<Value> {
    let streams: Vec<_> = s
        .registry
        .lock()
        .unwrap()
        .list_visible(Instant::now())
        .into_iter()
        .map(|i| view(&s.config, i))
        .collect();
    Json(json!({ "streams": streams }))
}

async fn detail(State(s): State<AppState>, Path(id): Path<String>) -> Result<Json<StreamView>, ApiError> {
    let info = s.registry.lock().unwrap().get(&id, Instant::now());
    info.map(|i| Json(view(&s.config, i))).ok_or_else(|| err(StatusCode::NOT_FOUND, "stream not found"))
}

async fn end(State(s): State<AppState>, Path(id): Path<String>, headers: HeaderMap) -> Result<StatusCode, ApiError> {
    let token = headers
        .get(AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.strip_prefix("Bearer "))
        .unwrap_or("");
    let result = s.registry.lock().unwrap().end(&id, token, Instant::now());
    match result {
        Ok(()) => Ok(StatusCode::NO_CONTENT),
        Err(EndError::NotFound) => Err(err(StatusCode::NOT_FOUND, "stream not found")),
        Err(EndError::Forbidden) => Err(err(StatusCode::FORBIDDEN, "invalid manage token")),
    }
}

#[derive(Deserialize)]
struct HeartbeatReq {
    viewer_id: String,
}

async fn heartbeat(State(s): State<AppState>, Path(id): Path<String>, body: Bytes) -> Result<Json<Value>, ApiError> {
    let req: HeartbeatReq = parse(&body)?;
    let result = s.registry.lock().unwrap().heartbeat(&id, &req.viewer_id, Instant::now());
    match result {
        Ok(n) => Ok(Json(json!({ "viewer_count": n }))),
        Err(HeartbeatError::NotFound) => Err(err(StatusCode::NOT_FOUND, "stream not found")),
        Err(HeartbeatError::Ended) => Err(err(StatusCode::GONE, "stream has ended")),
        Err(HeartbeatError::BadViewerId) => Err(err(StatusCode::BAD_REQUEST, "viewer_id must be 1-64 bytes")),
    }
}

async fn health() -> Json<Value> {
    Json(json!({ "status": "ok" }))
}

pub fn build_router(state: AppState) -> Router {
    Router::new()
        .merge(crate::media_hooks::router())
        .route("/health", get(health))
        .route("/v1/streams", post(create).get(list))
        .route("/v1/streams/{id}", get(detail))
        .route("/v1/streams/{id}/end", post(end))
        .route("/v1/streams/{id}/heartbeat", post(heartbeat))
        .layer(DefaultBodyLimit::max(BODY_LIMIT))
        .with_state(state)
}
