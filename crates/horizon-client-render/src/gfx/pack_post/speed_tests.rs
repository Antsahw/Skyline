//! What a pack's full-screen programs cost, on a made-up scene: a measuring stick for changes to the loader or to a pack,
//! run by hand. `HORIZON_PACK_BENCH=a.zip:b.zip` times each pack and saves its picture beside it (`a.zip.png`);
//! `HORIZON_PACK_BENCH_SIZE=1920x1080`, `HORIZON_PACK_BENCH_FRAMES=30`.
use super::destination_tests::Fixture;
use super::*;
use crate::hud::HudBatch;
use wgpu::{TextureFormat as T, util::DeviceExt};

/// Blocky hills under a sky, as the world pass leaves them: colour, and depth 1 near to 0 far.
const SCENE: &str = "
struct Out { @location(0) color: vec4<f32>, @builtin(frag_depth) depth: f32 }
@vertex fn vs(@builtin(vertex_index) i: u32) -> @builtin(position) vec4<f32> {
    return vec4<f32>(vec2<f32>(f32((i << 1u) & 2u), f32(i & 2u)) * 2.0 - 1.0, 0.0, 1.0);
}
fn height(c: vec2<f32>) -> f32 {
    return floor(3.0 * sin(c.x * 0.21) + 4.0 * cos(c.y * 0.13) + 2.0 * sin(c.x * 0.7 + c.y * 0.9)) - 9.0;
}
@fragment fn fs(@builtin(position) p: vec4<f32>) -> Out {
    let size = vec2<f32>(SIZE);
    let ndc = vec2<f32>(p.x / size.x * 2.0 - 1.0, 1.0 - p.y / size.y * 2.0);
    let dir = vec3<f32>(ndc.x * size.x / size.y, ndc.y - 0.15, 1.0);
    var t = 0.3;
    var cell = floor(vec2<f32>(0.5) + dir.xz * t);
    var last = t;
    var hit = false;
    for (var i = 0; i < 260; i++) {
        let next = (cell + step(vec2<f32>(0.0), dir.xz) - 0.5) / dir.xz;
        let out = min(next.x, next.y);
        let h = height(cell);
        if (dir.y * last < h) { t = last; hit = true; break; }
        if (dir.y * out < h) { t = h / dir.y; hit = true; break; }
        last = out;
        if (next.x < next.y) { cell.x += sign(dir.x); } else { cell.y += sign(dir.z); }
    }
    var o: Out;
    if (!hit) { o.color = vec4<f32>(0.5, 0.7, 1.0, 1.0); o.depth = 0.0; return o; }
    let at = dir * t;
    let noise = fract(sin(dot(floor(at * 16.0 + 0.01), vec3<f32>(12.9, 78.2, 37.7))) * 43758.5);
    o.color = vec4<f32>(vec3<f32>(0.35, 0.55, 0.25) * (0.75 + 0.25 * noise), 1.0);
    // The game's projection: near 0.05, depth_far 1000.
    let near = 0.05; let far = 1000.0;
    o.depth = clamp(near * (far / t - 1.0) / (far - near), 0.0, 1.0);
    return o;
}
";

fn scene(gpu: &Fixture, size: [u32; 2]) -> [wgpu::TextureView; 2] {
    let views = [T::Rgba8Unorm, T::Depth32Float].map(|format| {
        gpu.device
            .create_texture(&wgpu::TextureDescriptor {
                label: None,
                size: wgpu::Extent3d {
                    width: size[0],
                    height: size[1],
                    depth_or_array_layers: 1,
                },
                mip_level_count: 1,
                sample_count: 1,
                dimension: wgpu::TextureDimension::D2,
                format,
                usage: wgpu::TextureUsages::RENDER_ATTACHMENT
                    | wgpu::TextureUsages::TEXTURE_BINDING
                    | wgpu::TextureUsages::COPY_SRC,
                view_formats: &[],
                texture_binding_view_dimension: None,
            })
            .create_view(&Default::default())
    });
    let source = SCENE.replace("SIZE", &format!("{}.0, {}.0", size[0], size[1]));
    let module = gpu.device.create_shader_module(wgpu::ShaderModuleDescriptor {
        label: None,
        source: wgpu::ShaderSource::Wgsl(source.into()),
    });
    let pipeline = gpu
        .device
        .create_render_pipeline(&wgpu::RenderPipelineDescriptor {
            label: None,
            layout: None,
            vertex: wgpu::VertexState {
                module: &module,
                entry_point: None,
                compilation_options: Default::default(),
                buffers: &[],
            },
            primitive: Default::default(),
            depth_stencil: Some(wgpu::DepthStencilState {
                format: T::Depth32Float,
                depth_write_enabled: Some(true),
                depth_compare: Some(wgpu::CompareFunction::Always),
                stencil: Default::default(),
                bias: Default::default(),
            }),
            multisample: Default::default(),
            fragment: Some(wgpu::FragmentState {
                module: &module,
                entry_point: None,
                compilation_options: Default::default(),
                targets: &[target(T::Rgba8Unorm)],
            }),
            multiview_mask: None,
            cache: None,
        });
    let mut encoder = gpu.device.create_command_encoder(&Default::default());
    {
        let whole = wgpu::Operations {
            load: wgpu::LoadOp::Clear(wgpu::Color::BLACK),
            store: wgpu::StoreOp::Store,
        };
        let mut pass = encoder.begin_render_pass(&wgpu::RenderPassDescriptor {
            color_attachments: &[attach(&views[0], whole)],
            depth_stencil_attachment: Some(wgpu::RenderPassDepthStencilAttachment {
                view: &views[1],
                depth_ops: Some(wgpu::Operations {
                    load: wgpu::LoadOp::Clear(0.0),
                    store: wgpu::StoreOp::Store,
                }),
                stencil_ops: None,
            }),
            ..Default::default()
        });
        pass.set_pipeline(&pipeline);
        pass.draw(0..3, 0..1);
    }
    gpu.queue.submit([encoder.finish()]);
    views
}

/// What `game_terrain` needs of the game's terrain, from plain attributes: position, sprite layer, light and block id.
fn terrain_inputs() -> horizon_shaders::GameInputs {
    let terrain = horizon_shaders::GbuffersInputs {
        declarations: "layout(location=0)in vec3 fixture_position;\n\
                       layout(location=1)in vec2 fixture_uv;\n\
                       layout(location=2)in uint hz_v_layer;\n\
                       layout(location=3)in float fixture_block;\n"
            .into(),
        body: "hz_Vertex=vec4(fixture_position,1.0);hz_Color=vec4(0.8,0.6,0.4,1.0);hz_MultiTexCoord0=vec4(fixture_uv,0.0,1.0);\
               hz_MultiTexCoord1=vec4(100.0,200.0,0.0,1.0);hz_MultiTexCoord2=vec4(240.0);hz_Normal=normalize(vec3(0.3,0.8,-0.5));\n"
            .into(),
        attributes: vec![
            ("mc_Entity", "vec4", "vec4(fixture_block,0.0,0.0,0.0)"),
            ("mc_midTexCoord", "vec4", "vec4(0.5,0.5,0.0,1.0)"),
            ("at_tangent", "vec4", "vec4(1.0,0.0,0.0,1.0)"),
        ],
        ..Default::default()
    };
    horizon_shaders::GameInputs {
        sky: Some(crate::gfx::pack_sky::inputs()),
        celestial: Some(crate::gfx::pack_sky::celestial_inputs()),
        entities: Some(crate::gfx::pack_entities::inputs()),
        clouds: Some(crate::gfx::pack_entities::cloud_inputs()),
        weather: Some(crate::gfx::pack_weather::inputs()),
        lines: Some(crate::gfx::pack_lines::inputs()),
        hand: Some(crate::gfx::pack_hand::inputs()),
        ..crate::gfx::pack_atlas::game_terrain(Some(terrain), &[], false)
    }
}

/// Walls of quads one behind another, nearest first, of every kind of block a pack may name: opaque ones, then cutout.
fn walls() -> [Vec<u32>; 2] {
    let ids = [
        -1.0, 10031.0, 10175.0, 10176.0, 10059.0, 10018.0, 10106.0, 10008.0, 10111.0, 10079.0, 10051.0, 10010.0,
        10089.0, 10091.0, 10090.0, 10177.0, 20000.0, 10300.0, -1.0, 0.0,
    ];
    let mut lists = [Vec::new(), Vec::new()];
    for wall in 0..12u32 {
        let z = 5.0 + wall as f32 * 1.5;
        for y in -6..5 {
            for x in -12i32..12 {
                if (x + 3 * y + wall as i32).rem_euclid(5) == 0 && wall < 11 {
                    continue;
                }
                let n = (x + 12) as u32 + 24 * (y + 6) as u32 + 7 * wall;
                let cutout = n % 4 == 0;
                let id: f32 = ids[(n as usize) % ids.len()];
                let layer = if cutout { 2 } else { u32::from(crate::mesher::OPAQUE_LAYER) | 1 };
                let corners = [[0.0, 0.0], [1.0, 0.0], [1.0, 1.0], [0.0, 1.0f32]];
                for c in [0, 1, 2, 0, 2, 3] {
                    let [u, v] = corners[c];
                    let at = [x as f32 + u, y as f32 + v, z, u, 1.0 - v];
                    let list = &mut lists[usize::from(cutout)];
                    list.extend(at.map(f32::to_bits));
                    list.extend([layer, id.to_bits()]);
                }
            }
        }
    }
    lists
}

#[test]
fn time_packs() {
    let Ok(packs) = std::env::var("HORIZON_PACK_BENCH") else {
        return;
    };
    let _gpu = crate::gfx::test_gpu::lock();
    let Some(gpu) = Fixture::new() else { return };
    let size = std::env::var("HORIZON_PACK_BENCH_SIZE").unwrap_or_else(|_| "1920x1080".into());
    let (w, h) = size.split_once('x').unwrap();
    let size = [w.parse().unwrap(), h.parse().unwrap()];
    let frames: u32 = std::env::var("HORIZON_PACK_BENCH_FRAMES").map_or(30, |f| f.parse().unwrap());
    let [world, depth] = scene(&gpu, size);
    for path in packs.split(':') {
        let pack = horizon_shaders::Pack::from_zip_bytes("P.zip", std::fs::read(path).unwrap()).unwrap();
        let mut macros = horizon_shaders::Macros::standard();
        let (properties, _) = horizon_shaders::read_properties(&pack, &mut macros);
        let post = horizon_shaders::load_post(&pack, "", &properties, &macros, &terrain_inputs());
        println!("{path}: {:?} {:?}", post.programs.iter().map(|p| &p.name).collect::<Vec<_>>(), post.notes);
        println!("  {:?}", [&post.terrain, &post.terrain_cutout, &post.water, &post.sky, &post.sky_textured, &post.entities, &post.clouds, &post.lines, &post.hand].map(|p| p.as_ref().map(|p| &p.name)));
        const ATTRS: [wgpu::VertexAttribute; 4] =
            wgpu::vertex_attr_array![0=>Float32x3,1=>Float32x2,2=>Uint32,3=>Float32];
        let layouts = [Some(wgpu::VertexBufferLayout {
            array_stride: 28,
            step_mode: wgpu::VertexStepMode::Vertex,
            attributes: &ATTRS,
        })];
        let white = gpu.device.create_texture_with_data(
            &gpu.queue,
            &wgpu::TextureDescriptor {
                label: None,
                size: Default::default(),
                mip_level_count: 1,
                sample_count: 1,
                dimension: wgpu::TextureDimension::D2,
                format: T::Rgba8Unorm,
                usage: wgpu::TextureUsages::TEXTURE_BINDING,
                view_formats: &[],
                texture_binding_view_dimension: None,
            },
            Default::default(),
            &[240, 230, 220, 255],
        );
        let white = white.create_view(&Default::default());
        let mut post = PackPost::new(
            &gpu.device,
            &gpu.queue,
            &gpu.adapter,
            post,
            T::Rgba8Unorm,
            World {
                atlas: Some((white.clone(), [1, 1])),
                material_maps: None,
                lightmap: white,
                terrain: Some(Geometry {
                    buffers: &layouts,
                    table: None,
                    depth_write: true,
                    atlas: None,
                    material_maps: false,
                    ids: None,
                    cull: false,
                }),
                block_ids: &[],
                sprite_rects: &[],
                celestial: None,
                gui_size: [16, 16],
                clouds: None,
                weather: false,
                hand: false,
            },
            &Default::default(),
        )
        .unwrap_or_else(|_| panic!("refused"));
        println!("  turning {:#b} {:?}", post.turning, post.notes);
        let screen = scene(&gpu, size)[0].clone();
        let hud = HudBatch::scratch(size);
        let mut frame = super::destination_tests::fixture_frame(&hud);
        frame.detail_distance = 256.0;
        let lists = walls().map(|w| {
            let buffer = gpu.device.create_buffer_init(&wgpu::util::BufferInitDescriptor {
                label: None,
                contents: bytemuck::cast_slice(&w),
                usage: wgpu::BufferUsages::VERTEX,
            });
            (buffer, w.len() as u32 / 7)
        });
        let mut times = Vec::new();
        for tick in 0..frames {
            let mut encoder = gpu.device.create_command_encoder(&Default::default());
            let start = std::time::Instant::now();
            assert!(post.run(
                &gpu.device,
                &gpu.queue,
                &mut encoder,
                &world,
                &depth,
                &screen,
                &frame,
                // Two packs' pictures show the same moment of the waving plants.
                &PackInputs {
                    still_ticks: Some(100 + u64::from(tick)),
                    ..Default::default()
                },
                size,
                size,
                &[],
                &mut |rp, list, _, _, _| {
                    for (part, (buffer, count)) in [TerrainList::SolidOpaque, TerrainList::SolidCutout].iter().zip(&lists) {
                        if list == TerrainList::Solid || list == *part {
                            rp.set_vertex_buffer(0, buffer.slice(..));
                            rp.draw(0..*count, 0..1);
                        }
                    }
                },
            ));
            gpu.queue.submit([encoder.finish()]);
            gpu.device.poll(wgpu::PollType::wait_indefinitely()).unwrap();
            times.push(start.elapsed().as_secs_f64() * 1e3);
        }
        times.sort_by(f64::total_cmp);
        println!("  frame: median {:.1} ms, best {:.1} ms", times[times.len() / 2], times[0]);
        save(&gpu, &screen, size, &format!("{path}.png"));
    }
}

fn save(gpu: &Fixture, view: &wgpu::TextureView, size: [u32; 2], path: &str) {
    let stride = (size[0] * 4).next_multiple_of(wgpu::COPY_BYTES_PER_ROW_ALIGNMENT);
    let read = gpu.device.create_buffer(&wgpu::BufferDescriptor {
        label: None,
        size: u64::from(stride * size[1]),
        usage: wgpu::BufferUsages::COPY_DST | wgpu::BufferUsages::MAP_READ,
        mapped_at_creation: false,
    });
    let mut encoder = gpu.device.create_command_encoder(&Default::default());
    encoder.copy_texture_to_buffer(
        view.texture().as_image_copy(),
        wgpu::TexelCopyBufferInfo {
            buffer: &read,
            layout: wgpu::TexelCopyBufferLayout {
                bytes_per_row: Some(stride),
                ..Default::default()
            },
        },
        view.texture().size(),
    );
    gpu.queue.submit([encoder.finish()]);
    read.slice(..).map_async(wgpu::MapMode::Read, |_| {});
    gpu.device.poll(wgpu::PollType::wait_indefinitely()).unwrap();
    let data = read.slice(..).get_mapped_range().unwrap();
    let pixels: Vec<u8> = data
        .chunks_exact(stride as usize)
        .flat_map(|row| row[..size[0] as usize * 4].iter().copied())
        .collect();
    let mut png = png::Encoder::new(std::fs::File::create(path).unwrap(), size[0], size[1]);
    png.set_color(png::ColorType::Rgba);
    png.set_depth(png::BitDepth::Eight);
    png.write_header().unwrap().write_image_data(&pixels).unwrap();
}
