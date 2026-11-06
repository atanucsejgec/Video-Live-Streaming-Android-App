use api::{
    build_router, rebuild,
    registry::{StreamRegistry, Timeouts},
    sweeper, AppState, Config,
};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

/// MediaMTX may start after the API, so retry for about 10 seconds.
async fn restore_streams(state: &AppState) {
    let mut body = None;
    for attempt in 0..10 {
        match rebuild::fetch_paths(&state.config.mediamtx_api_url).await {
            Ok(b) => {
                body = Some(b);
                break;
            }
            Err(e) => eprintln!("restart recovery attempt {} failed: {e}", attempt + 1),
        }
        tokio::time::sleep(Duration::from_secs(1)).await;
    }
    let Some(body) = body else {
        // Without the path list we cannot tell which HLS dirs are live, so keep them all.
        eprintln!("restart recovery skipped: MediaMTX unreachable");
        return;
    };
    let streams = rebuild::streams_from_paths(&body);
    let unix = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_secs());
    {
        let mut reg = state.registry.lock().unwrap();
        for (id, token) in &streams {
            reg.restore(id, token, Instant::now(), unix);
        }
    }
    let ids: Vec<String> = streams.into_iter().map(|(id, _)| id).collect();
    rebuild::purge_orphans(&state.config.hls_root, &ids);
    println!("restored {} live stream(s)", ids.len());
}

#[tokio::main]
async fn main() {
    let config = Config::from_env();
    let listener = tokio::net::TcpListener::bind(&config.bind_addr)
        .await
        .unwrap_or_else(|e| panic!("cannot bind {}: {e}", config.bind_addr));
    println!("listening on {}", config.bind_addr);
    let state = AppState {
        registry: Arc::new(Mutex::new(StreamRegistry::new(Timeouts::default()))),
        config: Arc::new(config),
    };

    // Serve while recovery runs so health checks pass.
    let sweep_state = state.clone();
    tokio::spawn(async move {
        restore_streams(&sweep_state).await;
        let mut tick = tokio::time::interval(Duration::from_secs(5));
        loop {
            tick.tick().await;
            sweeper::apply(&mut sweep_state.registry.lock().unwrap(), &sweep_state.config.hls_root, Instant::now());
        }
    });
    axum::serve(listener, build_router(state)).await.expect("server error");
}
