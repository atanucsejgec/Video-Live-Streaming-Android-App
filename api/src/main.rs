use api::{build_router, registry::{StreamRegistry, Timeouts}, AppState, Config};
use std::sync::{Arc, Mutex};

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
    axum::serve(listener, build_router(state)).await.expect("server error");
}
