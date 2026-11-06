use api::media_hooks::parse_media_path;
use api::registry::{NewStream, Orientation, StreamRegistry, Timeouts, Status};
use api::{build_router, AppState, Config};
use axum::{body::Body, http::{Request, StatusCode}, Router};
use serde_json::{json, Value};
use std::sync::{Arc, Mutex};
use std::time::Instant;
use tower::ServiceExt;

fn setup() -> (Router, AppState, String, String) {
    let state = AppState {
        registry: Arc::new(Mutex::new(StreamRegistry::new(Timeouts::default()))),
        config: Arc::new(Config::from_lookup(|_| None)),
    };
    let c = state
        .registry
        .lock()
        .unwrap()
        .create(
            NewStream { name: "Ravi".into(), title: "Hello".into(), orientation: Orientation::Portrait },
            Instant::now(),
        )
        .unwrap();
    (build_router(state.clone()), state, c.id, c.manage_token)
}

async fn post(app: &Router, uri: &str, body: Value) -> StatusCode {
    let req = Request::builder()
        .method("POST")
        .uri(uri)
        .header("content-type", "application/json")
        .body(Body::from(body.to_string()))
        .unwrap();
    app.clone().oneshot(req).await.unwrap().status()
}

async fn auth(app: &Router, action: &str, path: &str, ip: &str) -> StatusCode {
    // Mirrors the fields MediaMTX 1.21.3 sends, plus unknown ones that must be ignored.
    post(
        app,
        "/internal/media/auth",
        json!({"ip": ip, "user": "", "password": "", "token": "", "action": action,
               "path": path, "protocol": "rtmp", "id": "x", "query": "", "userAgent": "u"}),
    )
    .await
}

fn status(state: &AppState, id: &str) -> Status {
    state.registry.lock().unwrap().get(id, Instant::now()).unwrap().status
}

#[tokio::test]
async fn publish_allowed_only_for_known_id_and_token() {
    let (app, _, id, tok) = setup();
    assert_eq!(auth(&app, "publish", &format!("live/{id}_{tok}"), "203.0.113.9").await, StatusCode::OK);
    assert_eq!(auth(&app, "publish", &format!("live/{id}_wrong"), "203.0.113.9").await, StatusCode::UNAUTHORIZED);
    assert_eq!(auth(&app, "publish", &format!("live/nope_{tok}"), "203.0.113.9").await, StatusCode::UNAUTHORIZED);
    assert_eq!(auth(&app, "publish", "garbage", "203.0.113.9").await, StatusCode::UNAUTHORIZED);
}

#[tokio::test]
async fn publish_rejected_after_end() {
    let (app, state, id, tok) = setup();
    state.registry.lock().unwrap().end(&id, &tok, Instant::now()).unwrap();
    assert_eq!(auth(&app, "publish", &format!("live/{id}_{tok}"), "203.0.113.9").await, StatusCode::UNAUTHORIZED);
}

#[tokio::test]
async fn read_allowed_only_from_loopback() {
    let (app, _, id, tok) = setup();
    let p = format!("live/{id}_{tok}");
    assert_eq!(auth(&app, "read", &p, "127.0.0.1").await, StatusCode::OK);
    assert_eq!(auth(&app, "read", &p, "::1").await, StatusCode::OK);
    assert_eq!(auth(&app, "read", &p, "203.0.113.9").await, StatusCode::UNAUTHORIZED);
    assert_eq!(auth(&app, "read", &p, "not an ip").await, StatusCode::UNAUTHORIZED);
}

#[tokio::test]
async fn other_actions_rejected() {
    let (app, _, id, tok) = setup();
    let p = format!("live/{id}_{tok}");
    assert_eq!(auth(&app, "playback", &p, "127.0.0.1").await, StatusCode::UNAUTHORIZED);
    assert_eq!(auth(&app, "api", &p, "127.0.0.1").await, StatusCode::UNAUTHORIZED);
}

#[tokio::test]
async fn hooks_move_stream_through_lifecycle() {
    let (app, state, id, tok) = setup();
    let body = json!({"path": format!("live/{id}_{tok}")});
    assert_eq!(post(&app, "/internal/media/online", body.clone()).await, StatusCode::OK);
    assert_eq!(status(&state, &id), Status::Starting);
    assert_eq!(post(&app, "/internal/media/hls-ready", body.clone()).await, StatusCode::OK);
    assert_eq!(status(&state, &id), Status::Live);
    assert_eq!(post(&app, "/internal/media/offline", body).await, StatusCode::OK);
    assert_eq!(status(&state, &id), Status::Reconnecting);
}

#[tokio::test]
async fn hook_with_wrong_token_changes_nothing() {
    let (app, state, id, _) = setup();
    let bad = json!({"path": format!("live/{id}_wrong")});
    assert_eq!(post(&app, "/internal/media/hls-ready", bad).await, StatusCode::OK);
    assert_eq!(status(&state, &id), Status::Starting);
    assert_eq!(post(&app, "/internal/media/hls-ready", json!({"nonsense": 1})).await, StatusCode::OK);
    assert_eq!(status(&state, &id), Status::Starting);
}

#[test]
fn parse_media_path_cases() {
    assert_eq!(parse_media_path("live/a_b"), Some(("a".into(), "b".into())));
    for bad in ["live/a", "other/a_b", "live/_b", "live/a_", ""] {
        assert_eq!(parse_media_path(bad), None, "{bad}");
    }
}

#[test]
fn restored_stream_is_live_with_placeholder_labels() {
    let mut r = StreamRegistry::new(Timeouts::default());
    let t = Instant::now();
    r.restore("abc", "tok", t, 5);
    let i = r.get("abc", t).unwrap();
    assert_eq!((i.status, i.name.as_str(), i.title.as_str()), (Status::Live, "Live stream", "Live stream"));
    assert!(r.authorize_publish("abc", "tok"));
    assert!(r.end("abc", "tok", t).is_ok());
    assert_eq!(r.get("abc", t).unwrap().status, Status::Ended);
}
