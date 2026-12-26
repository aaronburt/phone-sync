use crate::map::{self, TileId, Tiles, View};
use crate::{config, update, MainWindow, MapTile, Shared};
use slint::{ComponentHandle, Image, ModelRc, VecModel};
use std::cell::RefCell;
use std::collections::HashMap;
use std::rc::Rc;

const MAX_LOADED: usize = 256;

type Drawn = (Option<View>, u32, u32, usize, i64);

struct Map {
    tiles: std::sync::Arc<Tiles>,
    view: Option<View>,
    shown: Option<(f64, f64, i64)>,
    loaded: HashMap<TileId, (Image, std::time::SystemTime)>,
    drawn: Drawn,
}

pub fn connect(ui: &MainWindow, state: Shared) {
    let online = std::env::var_os("PHONESYNC_SHOTS").is_none();
    let weak = std::sync::Mutex::new(ui.as_weak());
    let tiles = Tiles::start(config::file("tiles"), online, move || {
        let _ = weak.lock().unwrap().upgrade_in_event_loop(|ui| ui.invoke_map_changed());
    });
    let map = Rc::new(RefCell::new(Map { tiles, view: None, shown: None, loaded: HashMap::new(), drawn: Drawn::default() }));

    ui.on_map_changed({
        let (map, state, weak) = (map.clone(), state.clone(), ui.as_weak());
        move || {
            if let Some(ui) = weak.upgrade() {
                draw(&ui, &state, &mut map.borrow_mut());
            }
        }
    });
    ui.on_map_panned({
        let (map, state, weak) = (map.clone(), state.clone(), ui.as_weak());
        move |dx, dy| {
            if let Some(ui) = weak.upgrade() {
                let mut map = map.borrow_mut();
                if let Some(view) = &mut map.view {
                    view.pan(dx.into(), dy.into());
                }
                draw(&ui, &state, &mut map);
            }
        }
    });
    ui.on_map_zoomed({
        let (map, state, weak) = (map.clone(), state.clone(), ui.as_weak());
        move |steps, x, y| {
            if let Some(ui) = weak.upgrade() {
                let mut map = map.borrow_mut();
                if let Some(view) = &mut map.view {
                    view.zoom_by(steps, x.into(), y.into());
                }
                draw(&ui, &state, &mut map);
            }
        }
    });
    ui.on_map_recentre({
        let (map, state, weak) = (map.clone(), state.clone(), ui.as_weak());
        move || {
            if let Some(ui) = weak.upgrade() {
                let mut map = map.borrow_mut();
                map.shown = None;
                draw(&ui, &state, &mut map);
            }
        }
    });
    ui.on_open_location({
        let state = state.clone();
        move || {
            if let Some(l) = state.lock().unwrap().location {
                update::open(&map::link(l.lat, l.lon));
            }
        }
    });
    ui.on_open_link(|url| update::open(&url));
}

fn draw(ui: &MainWindow, state: &Shared, map: &mut Map) {
    let Some(location) = state.lock().unwrap().location else {
        map.view = None;
        map.shown = None;
        map.drawn = Drawn::default();
        map.loaded.clear();
        map.tiles.want(&[]);
        ui.set_map_tiles(ModelRc::default());
        return;
    };
    let fix = (location.lat, location.lon, location.time_ms);
    if map.shown != Some(fix) {
        let zoom = map.view.filter(|_| map.shown.is_some()).map_or_else(|| map::zoom_for_accuracy(location.lat, location.accuracy_m), |v| v.zoom);
        map.view = Some(View::at(location.lat, location.lon, zoom));
        map.shown = Some(fix);
    }
    let Some(view) = map.view else { return };
    if ui.get_tab() != 4 {
        map.tiles.want(&[]);
        return;
    }

    let (width, height) = (ui.get_map_width(), ui.get_map_height());
    let placed = view.tiles(width.into(), height.into());
    let ids: Vec<TileId> = placed.iter().map(|p| p.id).collect();
    map.tiles.want(&ids);
    if map.loaded.len() > MAX_LOADED {
        map.loaded.retain(|id, _| ids.contains(id));
    }
    let mut pictures = Vec::new();
    for tile in &placed {
        let path = map.tiles.path(tile.id);
        let Ok(changed) = std::fs::metadata(&path).and_then(|m| m.modified()) else { continue };
        if map.loaded.get(&tile.id).is_none_or(|(_, then)| *then != changed) {
            let Ok(picture) = Image::load_from_path(&path) else { continue };
            map.loaded.insert(tile.id, (picture, changed));
        }
        pictures.push(MapTile { picture: map.loaded[&tile.id].0.clone(), dx: tile.dx as f32, dy: tile.dy as f32 });
    }

    let (x, y) = view.offset(location.lat, location.lon);
    ui.set_pin_x(x as f32);
    ui.set_pin_y(y as f32);
    ui.set_pin_radius((location.accuracy_m / map::metres_per_pixel(location.lat, view.zoom)).min(4000.0) as f32);
    ui.set_map_status(if map.tiles.failing() && pictures.len() < placed.len() { "Can't load the map. Check this PC's internet connection." } else { "" }.into());

    let drawn = (Some(view), width.to_bits(), height.to_bits(), pictures.len(), location.time_ms);
    if drawn != map.drawn {
        map.drawn = drawn;
        ui.set_map_tiles(ModelRc::new(VecModel::from(pictures)));
    }
}
