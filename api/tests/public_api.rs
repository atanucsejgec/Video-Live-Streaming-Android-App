use api::registry::{StreamRegistry, Timeouts};
use api::{build_router, AppState, Config};
use axum::{body::Body, http::{Request, StatusCode}, Router};
use http_body_util::BodyExt;
use serde_json::{json, Value};
use std::sync::{Arc, Mutex};
use std::time::Instant;
use tower::ServiceExt;

fn state() -> AppState {
    let config = Config::from_lookup(|k| match k {
        "PUBLIC_HTTP_URL" => Some("http://h.test:8080/".into()),
        "PUBLIC_RTMP_URL" => Some("rtmp://r.test:1935/".into()),
        _ => None,
    });
    AppState {
        registry: Arc::new(Mutex::new(StreamRegistry::new(Timeouts::default()))),
        config: Arc::new(config),
    }
}

async fn call(app: &Router, method: &str, uri: &str, auth: Option<&str>, body: Option<Value>) -> (StatusCode, Value, String) {
    let mut b = Request::builder().method(method).uri(uri);
    if let Some(a) = auth {
        b = b.header("authorization", a);
    }
    if body.is_some() {
        b = b.header("content-type", "application/json");
    }
    let req = b.body(body.map_or(Body::empty(), |v| Body::from(v.to_string()))).unwrap();
    let resp = app.clone().oneshot(req).await.unwrap();
    let status = resp.status();
    let bytes = resp.into_body().collect().await.unwrap().to_bytes();
    let text = String::from_utf8_lossy(&bytes).to_string();
    (status, serde_json::from_str(&text).unwrap_or(Value::Null), text)
}

fn new_body() -> Value {
    json!({"name": "Ravi", "title": "Hello", "orientation": "portrait"})
}

async fn create(app: &Router) -> (String, String) {
    let (st, v, _) = call(app, "POST", "/v1/streams", None, Some(new_body())).await;
    assert_eq!(st, StatusCode::CREATED);
    (v["id"].as_str().unwrap().into(), v["manage_token"].as_str().unwrap().into())
}

#[tokio::test]
async fn create_returns_urls_with_configured_hosts() {
    let app = build_router(state());
    let (st, v, _) = call(&app, "POST", "/v1/streams", None, Some(new_body())).await;
    assert_eq!(st, StatusCode::CREATED);
    let (id, tok) = (v["id"].as_str().unwrap(), v["manage_token"].as_str().unwrap());
    assert_eq!(v["rtmp_url"], format!("rtmp://r.test:1935/live/{id}_{tok}"));
    assert_eq!(v["hls_url"], format!("http://h.test:8080/hls/{id}/master.m3u8"));
}

#[tokio::test]
async fn invalid_name_is_400_with_error_body() {
    let app = build_router(state());
    let (st, v, _) = call(&app, "POST", "/v1/streams", None, Some(json!({"name":"  ","title":"t","orientation":"portrait"}))).await;
    assert_eq!(st, StatusCode::BAD_REQUEST);
    assert!(v["error"].is_string());
}

#[tokio::test]
async fn unknown_orientation_and_malformed_body_are_400() {
    let app = build_router(state());
    let (st, v, _) = call(&app, "POST", "/v1/streams", None, Some(json!({"name":"n","title":"t","orientation":"sideways"}))).await;
    assert_eq!(st, StatusCode::BAD_REQUEST);
    assert!(v["error"].is_string());
    let req = Request::builder().method("POST").uri("/v1/streams").body(Body::from("nope")).unwrap();
    assert_eq!(app.clone().oneshot(req).await.unwrap().status(), StatusCode::BAD_REQUEST);
}

#[tokio::test]
async fn oversized_body_is_rejected() {
    let app = build_router(state());
    let big = json!({"name": "x".repeat(20_000), "title":"t","orientation":"portrait"});
    let (st, _, _) = call(&app, "POST", "/v1/streams", None, Some(big)).await;
    assert_eq!(st, StatusCode::PAYLOAD_TOO_LARGE);
}

#[tokio::test]
async fn list_shows_only_live_and_never_exposes_secrets() {
    let st = state();
    let app = build_router(st.clone());
    let (id, tok) = create(&app).await;
    let (_, v, _) = call(&app, "GET", "/v1/streams", None, None).await;
    assert_eq!(v["streams"].as_array().unwrap().len(), 0);
    st.registry.lock().unwrap().on_hls_ready(&id, Instant::now(), 42);
    let (code, v, text) = call(&app, "GET", "/v1/streams", None, None).await;
    assert_eq!(code, StatusCode::OK);
    let s = &v["streams"][0];
    assert_eq!(s["id"], id.as_str());
    assert_eq!(s["status"], "live");
    assert_eq!(s["started_at_unix"], 42);
    assert_eq!(s["viewer_count"], 0);
    assert_eq!(s["hls_url"], format!("http://h.test:8080/hls/{id}/master.m3u8"));
    assert!(!text.contains("manage_token") && !text.contains("rtmp_url") && !text.contains(&tok));
    let (_, _, detail) = call(&app, "GET", &format!("/v1/streams/{id}"), None, None).await;
    assert!(!detail.contains("manage_token") && !detail.contains("rtmp_url"));
}

#[tokio::test]
async fn end_without_or_with_wrong_token_is_403() {
    let app = build_router(state());
    let (id, _) = create(&app).await;
    let uri = format!("/v1/streams/{id}/end");
    assert_eq!(call(&app, "POST", &uri, None, None).await.0, StatusCode::FORBIDDEN);
    assert_eq!(call(&app, "POST", &uri, Some("Bearer wrong"), None).await.0, StatusCode::FORBIDDEN);
    assert_eq!(call(&app, "POST", &uri, Some("Basic abc"), None).await.0, StatusCode::FORBIDDEN);
    let (_, v, _) = call(&app, "GET", &format!("/v1/streams/{id}"), None, None).await;
    assert_eq!(v["status"], "starting");
}

#[tokio::test]
async fn end_then_detail_shows_ended() {
    let app = build_router(state());
    let (id, tok) = create(&app).await;
    let (st, _, _) = call(&app, "POST", &format!("/v1/streams/{id}/end"), Some(&format!("Bearer {tok}")), None).await;
    assert_eq!(st, StatusCode::NO_CONTENT);
    let (st, v, _) = call(&app, "GET", &format!("/v1/streams/{id}"), None, None).await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(v["status"], "ended");
}

#[tokio::test]
async fn heartbeat_returns_count_and_410_after_end() {
    let app = build_router(state());
    let (id, tok) = create(&app).await;
    let uri = format!("/v1/streams/{id}/heartbeat");
    let (st, v, _) = call(&app, "POST", &uri, None, Some(json!({"viewer_id":"a"}))).await;
    assert_eq!((st, v["viewer_count"].clone()), (StatusCode::OK, json!(1)));
    let (_, v, _) = call(&app, "POST", &uri, None, Some(json!({"viewer_id":"a"}))).await;
    assert_eq!(v["viewer_count"], 1);
    let (_, v, _) = call(&app, "POST", &uri, None, Some(json!({"viewer_id":"b"}))).await;
    assert_eq!(v["viewer_count"], 2);
    assert_eq!(call(&app, "POST", &uri, None, Some(json!({"viewer_id":""}))).await.0, StatusCode::BAD_REQUEST);
    assert_eq!(call(&app, "POST", &uri, None, Some(json!({}))).await.0, StatusCode::BAD_REQUEST);
    call(&app, "POST", &format!("/v1/streams/{id}/end"), Some(&format!("Bearer {tok}")), None).await;
    assert_eq!(call(&app, "POST", &uri, None, Some(json!({"viewer_id":"a"}))).await.0, StatusCode::GONE);
}

#[tokio::test]
async fn unknown_stream_is_404_everywhere() {
    let app = build_router(state());
    assert_eq!(call(&app, "GET", "/v1/streams/nope", None, None).await.0, StatusCode::NOT_FOUND);
    assert_eq!(call(&app, "POST", "/v1/streams/nope/end", Some("Bearer x"), None).await.0, StatusCode::NOT_FOUND);
    assert_eq!(call(&app, "POST", "/v1/streams/nope/heartbeat", None, Some(json!({"viewer_id":"a"}))).await.0, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn health_is_ok() {
    let app = build_router(state());
    let (st, _, text) = call(&app, "GET", "/health", None, None).await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(text, r#"{"status":"ok"}"#);
}
