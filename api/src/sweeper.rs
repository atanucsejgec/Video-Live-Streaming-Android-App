use crate::registry::StreamRegistry;
use std::path::Path;
use std::time::Instant;

/// Ends expired streams and deletes the HLS directory of each one that just ended.
pub fn apply(registry: &mut StreamRegistry, hls_root: &Path, now: Instant) {
    for id in registry.sweep(now) {
        match std::fs::remove_dir_all(hls_root.join(&id)) {
            Ok(()) => {}
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
            Err(e) => eprintln!("cannot delete HLS dir for {id}: {e}"),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::registry::{NewStream, Orientation, Timeouts};

    fn new_stream() -> NewStream {
        NewStream { name: "n".into(), title: "t".into(), orientation: Orientation::Portrait }
    }

    #[test]
    fn apply_deletes_hls_dir_of_ended_stream_only() {
        let dir = tempfile::tempdir().unwrap();
        let mut r = StreamRegistry::new(Timeouts::default());
        let t = Instant::now();
        let a = r.create(new_stream(), t).unwrap();
        let b = r.create(new_stream(), t).unwrap();
        for id in [&a.id, &b.id] {
            std::fs::create_dir_all(dir.path().join(id).join("480p")).unwrap();
            std::fs::write(dir.path().join(id).join("master.m3u8"), "x").unwrap();
        }
        r.end(&a.id, &a.manage_token, t).unwrap();
        apply(&mut r, dir.path(), t);
        assert!(!dir.path().join(&a.id).exists());
        assert!(dir.path().join(&b.id).join("master.m3u8").exists());
    }

    #[test]
    fn apply_ignores_missing_dir() {
        let dir = tempfile::tempdir().unwrap();
        let mut r = StreamRegistry::new(Timeouts::default());
        let t = Instant::now();
        let a = r.create(new_stream(), t).unwrap();
        r.end(&a.id, &a.manage_token, t).unwrap();
        apply(&mut r, dir.path(), t);
    }
}
