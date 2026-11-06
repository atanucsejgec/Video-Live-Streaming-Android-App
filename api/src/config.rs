use std::path::PathBuf;

#[derive(Debug, Clone)]
pub struct Config {
    pub bind_addr: String,
    pub public_http_url: String,
    pub public_rtmp_url: String,
    pub hls_root: PathBuf,
    pub mediamtx_api_url: String,
}

fn trim_url(s: String) -> String {
    s.trim_end_matches('/').to_string()
}

impl Config {
    /// Builds a config from a lookup function so tests need no real environment.
    pub fn from_lookup(get: impl Fn(&str) -> Option<String>) -> Self {
        let or = |k: &str, d: &str| get(k).unwrap_or_else(|| d.to_string());
        Self {
            bind_addr: or("BIND_ADDR", "0.0.0.0:3000"),
            public_http_url: trim_url(or("PUBLIC_HTTP_URL", "http://localhost:8080")),
            public_rtmp_url: trim_url(or("PUBLIC_RTMP_URL", "rtmp://localhost:1935")),
            hls_root: PathBuf::from(or("HLS_ROOT", "./hls")),
            mediamtx_api_url: trim_url(or("MEDIAMTX_API_URL", "http://localhost:9997")),
        }
    }

    pub fn from_env() -> Self {
        Self::from_lookup(|k| std::env::var(k).ok())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn defaults_and_trailing_slash_trim() {
        let c = Config::from_lookup(|_| None);
        assert_eq!(c.bind_addr, "0.0.0.0:3000");
        assert_eq!(c.public_rtmp_url, "rtmp://localhost:1935");
        let c = Config::from_lookup(|k| (k == "PUBLIC_HTTP_URL").then(|| "http://h//".to_string()));
        assert_eq!(c.public_http_url, "http://h");
    }
}
