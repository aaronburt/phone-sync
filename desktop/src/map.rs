use std::collections::{HashMap, HashSet, VecDeque};
use std::f64::consts::PI;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, Instant, SystemTime};

pub const TILE: f64 = 256.0;
pub const MIN_ZOOM: u8 = 2;
pub const MAX_ZOOM: u8 = 19;
const SERVER: &str = "https://tile.openstreetmap.org";
const FRESH: Duration = Duration::from_secs(7 * 24 * 60 * 60);
const KEEP: Duration = Duration::from_secs(30 * 24 * 60 * 60);
const RETRY: Duration = Duration::from_secs(60);
const WORKERS: usize = 2;
const EARTH_M: f64 = 40_075_016.686;
const MAX_LAT: f64 = 85.051_128;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct TileId {
    pub z: u8,
    pub x: u32,
    pub y: u32,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Placed {
    pub id: TileId,
    pub dx: f64,
    pub dy: f64,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct View {
    pub x: f64,
    pub y: f64,
    pub zoom: u8,
}

fn world(zoom: u8) -> f64 {
    TILE * f64::from(1u32 << zoom)
}

pub fn project(lat: f64, lon: f64, zoom: u8) -> (f64, f64) {
    let lat = lat.clamp(-MAX_LAT, MAX_LAT).to_radians();
    let x = (lon + 180.0) / 360.0;
    let y = (1.0 - (lat.tan() + 1.0 / lat.cos()).ln() / PI) / 2.0;
    (x * world(zoom), y * world(zoom))
}

pub fn metres_per_pixel(lat: f64, zoom: u8) -> f64 {
    EARTH_M * lat.clamp(-MAX_LAT, MAX_LAT).to_radians().cos() / world(zoom)
}

impl View {
    pub fn at(lat: f64, lon: f64, zoom: u8) -> View {
        let zoom = zoom.clamp(MIN_ZOOM, MAX_ZOOM);
        let (x, y) = project(lat, lon, zoom);
        View { x, y, zoom }
    }

    pub fn pan(&mut self, dx: f64, dy: f64) {
        let size = world(self.zoom);
        self.x = (self.x - dx).rem_euclid(size);
        self.y = (self.y - dy).clamp(0.0, size);
    }

    pub fn zoom_by(&mut self, steps: i32, from_x: f64, from_y: f64) {
        let zoom = (i32::from(self.zoom) + steps).clamp(i32::from(MIN_ZOOM), i32::from(MAX_ZOOM)) as u8;
        let scale = world(zoom) / world(self.zoom);
        let size = world(zoom);
        self.x = ((self.x + from_x) * scale - from_x).rem_euclid(size);
        self.y = ((self.y + from_y) * scale - from_y).clamp(0.0, size);
        self.zoom = zoom;
    }

    pub fn offset(&self, lat: f64, lon: f64) -> (f64, f64) {
        let size = world(self.zoom);
        let (x, y) = project(lat, lon, self.zoom);
        let dx = (x - self.x + size / 2.0).rem_euclid(size) - size / 2.0;
        (dx, y - self.y)
    }

    pub fn tiles(&self, width: f64, height: f64) -> Vec<Placed> {
        if width <= 0.0 || height <= 0.0 {
            return Vec::new();
        }
        let count = 1i64 << self.zoom;
        let first = |centre: f64, length: f64| ((centre - length / 2.0) / TILE).floor() as i64;
        let last = |centre: f64, length: f64| ((centre + length / 2.0) / TILE).ceil() as i64 - 1;
        let mut tiles = Vec::new();
        for row in first(self.y, height).max(0)..=last(self.y, height).min(count - 1) {
            for column in first(self.x, width)..=last(self.x, width) {
                tiles.push(Placed {
                    id: TileId { z: self.zoom, x: column.rem_euclid(count) as u32, y: row as u32 },
                    dx: column as f64 * TILE - self.x,
                    dy: row as f64 * TILE - self.y,
                });
            }
        }
        tiles
    }
}

pub fn zoom_for_accuracy(lat: f64, accuracy_m: f64) -> u8 {
    (MIN_ZOOM..=16).rev().find(|&z| accuracy_m / metres_per_pixel(lat, z) <= 150.0).unwrap_or(MIN_ZOOM)
}

pub fn link(lat: f64, lon: f64) -> String {
    format!("https://www.openstreetmap.org/?mlat={lat:.6}&mlon={lon:.6}#map=17/{lat:.6}/{lon:.6}")
}

#[derive(Default)]
struct Work {
    wanted: VecDeque<TileId>,
    busy: HashSet<TileId>,
    failed: HashMap<TileId, Instant>,
    checked: HashSet<TileId>,
}

pub struct Tiles {
    folder: PathBuf,
    online: bool,
    work: Mutex<Work>,
    wake: Condvar,
}

impl Tiles {
    pub fn start(folder: PathBuf, online: bool, arrived: impl Fn() + Send + Sync + 'static) -> Arc<Tiles> {
        forget_old(&folder);
        let tiles = Arc::new(Tiles { folder, online, work: Mutex::default(), wake: Condvar::new() });
        let arrived = Arc::new(arrived);
        for _ in 0..WORKERS {
            let (tiles, arrived) = (tiles.clone(), arrived.clone());
            std::thread::spawn(move || loop {
                tiles.fetch_next();
                arrived();
            });
        }
        tiles
    }

    pub fn path(&self, id: TileId) -> PathBuf {
        self.folder.join(format!("{}-{}-{}.png", id.z, id.x, id.y))
    }

    pub fn want(&self, visible: &[TileId]) {
        let mut work = self.work.lock().unwrap();
        work.failed.retain(|_, when| when.elapsed() < RETRY);
        work.wanted.clear();
        if !self.online {
            return;
        }
        for &id in visible {
            if !work.busy.contains(&id) && !work.failed.contains_key(&id) && !work.checked.contains(&id) && !work.wanted.contains(&id) {
                work.wanted.push_back(id);
            }
        }
        self.wake.notify_all();
    }

    pub fn failing(&self) -> bool {
        !self.work.lock().unwrap().failed.is_empty()
    }

    fn fetch_next(&self) {
        let id = {
            let mut work = self.work.lock().unwrap();
            loop {
                if let Some(id) = work.wanted.pop_front() {
                    work.busy.insert(id);
                    break id;
                }
                work = self.wake.wait(work).unwrap();
            }
        };
        let path = self.path(id);
        let result = if age(&path).is_some_and(|a| a < FRESH) { Ok(()) } else { download(id, &path) };
        let mut work = self.work.lock().unwrap();
        work.busy.remove(&id);
        match result {
            Ok(()) => {
                work.checked.insert(id);
            }
            Err(()) => {
                work.failed.insert(id, Instant::now());
            }
        }
    }
}

fn age(path: &Path) -> Option<Duration> {
    let changed = std::fs::metadata(path).ok()?.modified().ok()?;
    Some(SystemTime::now().duration_since(changed).unwrap_or_default())
}

fn download(id: TileId, path: &Path) -> Result<(), ()> {
    let folder = path.parent().ok_or(())?;
    std::fs::create_dir_all(folder).map_err(|_| ())?;
    let part = path.with_extension("part");
    let _ = std::fs::remove_file(&part);
    let mut curl = Command::new("curl");
    curl.args(["--silent", "--fail", "--max-time", "15"])
        .args(["--user-agent", concat!("PhoneSync/", env!("CARGO_PKG_VERSION"))])
        .arg("--output")
        .arg(&part);
    if path.exists() {
        curl.arg("--time-cond").arg(path);
    }
    curl.arg(format!("{SERVER}/{}/{}/{}.png", id.z, id.x, id.y));
    #[cfg(windows)]
    std::os::windows::process::CommandExt::creation_flags(&mut curl, 0x0800_0000);
    if !curl.status().map_err(|_| ())?.success() {
        let _ = std::fs::remove_file(&part);
        return Err(());
    }
    if std::fs::metadata(&part).is_ok_and(|m| m.len() > 0) {
        std::fs::rename(&part, path).map_err(|_| ())
    } else {
        let _ = std::fs::remove_file(&part);
        std::fs::File::options().write(true).open(path).and_then(|f| f.set_modified(SystemTime::now())).map_err(|_| ())
    }
}

fn forget_old(folder: &Path) {
    let Ok(entries) = std::fs::read_dir(folder) else { return };
    for entry in entries.flatten() {
        if age(&entry.path()).is_some_and(|a| a > KEEP) {
            let _ = std::fs::remove_file(entry.path());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn projects_onto_the_openstreetmap_grid() {
        assert_eq!(project(0.0, 0.0, 0), (128.0, 128.0));
        let (x, y) = project(51.4779, -0.0015, 16);
        assert_eq!(((x / TILE) as u32, (y / TILE) as u32), (32767, 21801));
    }

    #[test]
    fn tiles_cover_the_view_and_wrap_around_the_date_line() {
        let view = View::at(0.0, 179.9999, 3);
        let tiles = view.tiles(600.0, 400.0);
        assert!(tiles.iter().any(|t| t.id.x == 7) && tiles.iter().any(|t| t.id.x == 0));
        assert!(tiles.iter().all(|t| t.id.x < 8 && t.id.y < 8));
        assert!(tiles.iter().any(|t| t.dx <= -300.0) && tiles.iter().any(|t| t.dx + TILE >= 300.0));
        assert!(view.tiles(0.0, 400.0).is_empty());
    }

    #[test]
    fn zooming_keeps_the_point_under_the_mouse() {
        let mut view = View::at(51.4779, -0.0015, 10);
        let before = (view.x + 100.0, view.y - 50.0);
        view.zoom_by(1, 100.0, -50.0);
        assert_eq!(view.zoom, 11);
        assert!((view.x + 100.0 - before.0 * 2.0).abs() < 1e-6 && (view.y - 50.0 - before.1 * 2.0).abs() < 1e-6);
        view.zoom_by(100, 0.0, 0.0);
        assert_eq!(view.zoom, MAX_ZOOM);
    }

    #[test]
    fn a_rough_fix_starts_zoomed_out() {
        assert_eq!(zoom_for_accuracy(51.0, 10.0), 16);
        assert!(zoom_for_accuracy(51.0, 5_000.0) < 13);
    }
}
