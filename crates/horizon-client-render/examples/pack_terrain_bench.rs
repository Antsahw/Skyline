//! Blocky hills drawn by a real shader pack with the real renderer, with and without occlusion culling of the pack's
//! terrain: the two must show the same picture. Run by hand, with throwaway home folders as AGENTS.md says:
//! `HORIZON_GPU_CULL=all cargo run --example pack_terrain_bench -- PACK.zip OUT_FOLDER [CHUNKS] [FRAMES]`
use client::{
    gfx::{Frame, Renderer, ScreenshotRequest, pack_uniforms::FrameTiming},
    graphics::GraphicsApi,
    hud::HudBatch,
    mesher::{OPAQUE_LAYER, SectionMesh, TerrainVertex},
};
use horizon_client_render as client;
use std::{path::Path, sync::Arc, time::Instant};
use winit::{
    application::ApplicationHandler,
    event::WindowEvent,
    event_loop::{ActiveEventLoop, EventLoop},
    window::{Window, WindowId},
};

const SIZE: [u32; 2] = [960, 540];

fn height(x: i32, z: i32) -> i32 {
    // Walls that hide much of what is behind them, with gaps.
    if x.rem_euclid(44) == 0 && z.rem_euclid(60) > 5 || z.rem_euclid(52) == 0 && x.rem_euclid(70) > 5 {
        return 112;
    }
    let (x, z) = (x as f32, z as f32);
    let hills = 14.0 * (x * 0.045).sin() + 12.0 * (z * 0.06 + 1.0).cos() + 3.0 * (x * 0.31 + z * 0.23).sin();
    72 + hills as i32
}

/// The blocks between the ground and a few below it, only the faces that air touches.
fn mesh(key: (i32, i32, i32)) -> SectionMesh {
    let mut mesh = SectionMesh::default();
    let (ox, oy, oz) = (key.0 * 16, key.1 * 16, key.2 * 16);
    let mut quad = |corners: [[f32; 3]; 4], shade: u32, layer: u16| {
        for (pos, uv) in corners.into_iter().zip([[0.0, 0.0], [0.0, 1.0], [1.0, 1.0], [1.0, 0.0]]) {
            let color = 0xff00_0000 | shade << 16 | (shade + 20) << 8 | shade / 2;
            mesh.solid.push(TerrainVertex::new(pos, uv, layer, color, 0x00f0));
        }
    };
    for x in 0..16 {
        for z in 0..16 {
            let at = |dx: i32, dz: i32| height(ox + x + dx, oz + z + dz);
            let top = at(0, 0);
            // A few cutout blocks among them.
            let layer = if (ox + x + 3 * (oz + z)).rem_euclid(7) == 0 { 0 } else { OPAQUE_LAYER };
            let (x0, z0) = (x as f32, z as f32);
            let (x1, z1) = (x0 + 1.0, z0 + 1.0);
            if (oy..oy + 16).contains(&top) {
                let y = (top - oy) as f32 + 1.0;
                quad([[x0, y, z0], [x0, y, z1], [x1, y, z1], [x1, y, z0]], 200, layer);
            }
            for y in oy.max(top - 40)..(oy + 16).min(top + 1) {
                let (y0, y1) = ((y - oy) as f32, (y - oy) as f32 + 1.0);
                if y > at(1, 0) {
                    quad([[x1, y1, z1], [x1, y0, z1], [x1, y0, z0], [x1, y1, z0]], 150, layer);
                }
                if y > at(-1, 0) {
                    quad([[x0, y1, z0], [x0, y0, z0], [x0, y0, z1], [x0, y1, z1]], 150, layer);
                }
                if y > at(0, 1) {
                    quad([[x0, y1, z1], [x0, y0, z1], [x1, y0, z1], [x1, y1, z1]], 110, layer);
                }
                if y > at(0, -1) {
                    quad([[x1, y1, z0], [x1, y0, z0], [x0, y0, z0], [x0, y1, z0]], 110, layer);
                }
            }
        }
    }
    let mut low = glam::Vec3::INFINITY;
    let mut high = glam::Vec3::NEG_INFINITY;
    for v in &mesh.solid {
        low = low.min(v.pos.into());
        high = high.max(v.pos.into());
    }
    mesh.bounds = (!mesh.solid.is_empty()).then_some([low, high]);
    mesh.sort_solid();
    mesh
}

fn bench(window: Arc<Window>) -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<String> = std::env::args().collect();
    let (pack, out) = (Path::new(&args[1]), Path::new(&args[2]));
    let chunks: i32 = args.get(3).map_or(10, |c| c.parse().unwrap());
    let frames: u32 = args.get(4).map_or(24, |c| c.parse().unwrap());
    std::fs::create_dir_all(out)?;
    let white = [255; 16 * 16 * 4];
    let light = [230, 230, 230, 255];
    let zero = [0; 4];
    let mut renderer = pollster::block_on(Renderer::new(
        window,
        true,
        &white,
        16,
        16,
        1,
        &[],
        &[],
        (&white, 16, 16),
        (&light, 1, 1),
        (&zero, 1, 1),
        (&zero, 1),
        Arc::new(client::gfx::panorama::Faces::colour([0, 0, 0, 255])),
        None,
        None,
        GraphicsApi::Vulkan,
        false,
        (true, true),
        &client::graphics::Graphics::default(),
        Default::default(),
        Default::default(),
    ))?;
    renderer.resize(SIZE[0], SIZE[1]);
    renderer.fullbright = true;
    // `none`: Horizon's own terrain, to compare what is hidden.
    if pack != Path::new("none") {
        let loaded = horizon_shaders::Pack::open(pack)?;
        let mut macros = horizon_shaders::Macros::standard();
        renderer.define_pack_macros(&mut macros);
        let (properties, _) = horizon_shaders::read_properties(&loaded, &mut macros);
        let post = renderer
            .translate_pack(&loaded, "", &properties, &macros)
            .map_err(|_| "refused")?;
        let notes = renderer
            .set_shader_pack(0, Some(post), &[-1, -1])
            .map_err(|e| format!("refused: {}", e.reason))?;
        println!("pack: {notes:?}");
    }
    let (mut sections, mut quads) = (0, 0);
    for x in -chunks..=chunks {
        for z in -chunks..=chunks {
            for y in 0..8 {
                let mesh = mesh((x, y, z));
                if !mesh.solid.is_empty() {
                    quads += mesh.solid.len() / 4;
                    sections += 1;
                    // The level's sections count from y -64.
                    renderer.upload((x, y + 4, z), &mesh);
                }
            }
        }
    }
    println!("{sections} sections, {quads} quads");
    let hud = HudBatch::scratch(SIZE);
    for cull in [false, true] {
        renderer.set_section_cull(cull)?;
        renderer.reset_shader_pack_history();
        let mut times = Vec::new();
        for n in 1..=frames {
            let mut frame = fixture_frame(&hud);
            frame.title = false;
            frame.skybox = true;
            frame.sky = client::environment::Sky {
                sky_color: [0.45, 0.65, 1.0],
                fog_color: [0.7, 0.8, 1.0],
                sky_light_factor: 1.0,
                sky_light_color: [1.0; 3],
                sky_light_level: 15.0,
                fog_start: 300.0,
                fog_end: 900.0,
                sun_angle: 0.6,
                ..Default::default()
            };
            let t = f64::from(n);
            // Walking and turning, so sections come in sight all the time; then standing still.
            let t = t.min(f64::from(frames) - 6.0);
            let (x, z) = (24.5 + t * 0.9, 34.5 + t * 0.7);
            let ground = f64::from(height(x.floor() as i32, z.floor() as i32));
            frame.camera = glam::DVec3::new(x, ground + 2.7, z);
            frame.eye = frame.camera;
            frame.yaw = (t * 11.0) as f32;
            frame.eye_rotation = [frame.yaw, frame.pitch];
            frame.distance = (chunks * 16) as f32;
            frame.detail_distance = frame.distance;
            frame.pack.frame_timing = Some(FrameTiming::nth(n, 16.0));
            // Every frame while moving would hide nothing: each picture is compared.
            renderer.screenshot = Some(ScreenshotRequest {
                path: out.join(format!("{}-{n:02}.png", if cull { "culled" } else { "whole" })),
                size: None,
                scaled: false,
                background: false,
            });
            let start = Instant::now();
            renderer.render(&frame)?;
            times.push(start.elapsed().as_secs_f64() * 1e3);
            renderer.screenshot_result.take().expect("a picture")?.save()?;
        }
        times.sort_by(f64::total_cmp);
        println!(
            "cull {cull}: median {:.1} ms, hidden {:?}",
            times[times.len() / 2],
            renderer.culled_sections()
        );
    }
    Ok(())
}

struct App;
impl ApplicationHandler for App {
    fn resumed(&mut self, event_loop: &ActiveEventLoop) {
        let window = Arc::new(
            event_loop
                .create_window(Window::default_attributes().with_visible(false))
                .unwrap(),
        );
        if let Err(error) = bench(window) {
            eprintln!("failed: {error}");
            std::process::exit(1);
        }
        event_loop.exit();
    }
    fn window_event(&mut self, _: &ActiveEventLoop, _: WindowId, _: WindowEvent) {}
}

fn main() {
    EventLoop::builder().build().unwrap().run_app(&mut App).unwrap();
}

fn fixture_frame(hud: &HudBatch) -> Frame<'_> {
    Frame {
        weather: &[],
        weather_time: client::weather::Time::new(0, 0.0),
        camera: glam::DVec3::new(0.5, 100.0, 0.5),
        yaw: 0.0,
        pitch: 10.0,
        fov_degrees: 85.0,
        eye: glam::DVec3::new(0.5, 100.0, 0.5),
        eye_rotation: [0.0, 10.0],
        first_person: true,
        bob: glam::Mat4::IDENTITY,
        spin: glam::Mat4::IDENTITY,
        sky: client::environment::Sky::default(),
        celestial_visibility: Default::default(),
        shadow_scene_revision: (0, 0),
        shadow_cache: false,
        distance: 12.0,
        detail_distance: 12.0,
        world_warp: None,
        depth_far: 1000.0,
        underwater: false,
        water_plane: None,
        cave_culling: false,
        title: true,
        gui_only: false,
        sky_blocked: false,
        skybox: false,
        end_sky: false,
        end_sky_sprite: None,
        boss_world_fog: false,
        environment_fog: None,
        water_fog: [0.0; 3],
        fog: None,
        dark_disc: false,
        outline: Vec::new(),
        outline_after_terrain: false,
        outline_high_contrast: false,
        look: Default::default(),
        debug_lines: &[],
        debug_lines_on_top: &[],
        debug_crosshair: &[],
        hud,
        glint_alpha: 0.75,
        glint_ticks: 0.0,
        nether_lighting: false,
        entities: &[],
        static_block_entities: &[],
        visible_static_block_entity_sections: &[],
        static_block_entity_stats: Default::default(),
        entity_motion: &[],
        entity_motion_posed: &[],
        entity_spans: &[],
        skin: None,
        glowing: &[],
        dynamic_lights: &[],
        colored_lights: &[],
        emissive_layers: &[],
        clouds: None,
        lightning: Default::default(),
        additive: &[],
        see_through: &[],
        world_primitives: Default::default(),
        shadow_only: &[],
        celestial: &[],
        stars: None,
        hand: &[],
        hand_items: &[],
        hand_fov_degrees: 70.0,
        screen: &[],
        pack: Default::default(),
        border: None,
        game_time: 0.0,
        shader_game_time: 0.0,
        end_portal_sprites: [[0.0; 4]; 2],
        crumbling_sprite: [0.0; 4],
        ticks: 0,
        darkness: (0.0, 0.0),
        night_vision: 0.0,
        block_flicker: 0.0,
        boss_darken: 0.0,
        chunk_fade: 0.0,
        post_effects: client::post_chain::Request::none(),
        menu_blur: None,
    }
}
