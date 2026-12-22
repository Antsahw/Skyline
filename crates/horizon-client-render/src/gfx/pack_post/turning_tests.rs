//! What a frame starts from without a screen's copy: a kept buffer whose sides change places, and a world with nothing
//! drawn in it.
use super::destination_tests::Fixture;
use super::*;
use std::io::{Cursor, Write};

const VERTEX: &str = "#version 120\nvarying vec2 uv;\nvoid main() { uv=gl_MultiTexCoord0.xy; gl_Position=ftransform(); }\n";

fn post(files: &[(&str, &str)]) -> Post {
    let mut zip = zip::ZipWriter::new(Cursor::new(Vec::new()));
    for (name, source) in files {
        for (name, source) in [
            (format!("shaders/{name}.vsh"), VERTEX),
            (format!("shaders/{name}.fsh"), source),
        ] {
            zip.start_file(name, zip::write::SimpleFileOptions::default())
                .unwrap();
            zip.write_all(source.as_bytes()).unwrap();
        }
    }
    let pack =
        horizon_shaders::Pack::from_zip_bytes("turning", zip.finish().unwrap().into_inner())
            .unwrap();
    let mut macros = horizon_shaders::Macros::standard();
    let (properties, _) = horizon_shaders::read_properties(&pack, &mut macros);
    let post = horizon_shaders::load_post(&pack, "", &properties, &macros, &Default::default());
    assert_eq!(post.programs.len(), files.len(), "{:?}", post.notes);
    post
}

const SHOW: &str = "#version 120\nuniform sampler2D colortex3;\nvarying vec2 uv;\nvoid main() { gl_FragColor=texture2D(colortex3,uv); }\n";

/// Each frame adds 32/255 to what the last one left, the left half only with `part`.
fn adds(part: bool) -> String {
    format!(
        "#version 120\n/* DRAWBUFFERS:3 */\nconst bool colortex3Clear=false;\nuniform sampler2D colortex3;\nvarying vec2 uv;\nvoid main() {{ {} gl_FragData[0]=vec4(texture2D(colortex3,uv).rgb+vec3(32.0/255.0),1.0); }}\n",
        if part { "if(uv.x>0.5) discard;" } else { "" }
    )
}

#[test]
fn a_history_goes_on_from_the_side_the_last_frame_left_it_on() {
    let _gpu = crate::gfx::test_gpu::lock();
    let Some(gpu) = Fixture::new() else { return };
    for (part, turning) in [(false, 1 << 3), (true, 0)] {
        let mut post = gpu.build(post(&[("composite", &adds(part)), ("final", SHOW)]));
        assert_eq!(post.turning, turning);
        for frame in 1..6u8 {
            let pixels = gpu.render(&mut post, [16, 16]);
            assert_eq!(pixels[0], [32 * frame, 32 * frame, 32 * frame, 255]);
        }
        // Another size starts it over, whichever side it was on.
        assert_eq!(gpu.render(&mut post, [8, 8])[0][0], 32);
    }
}

#[test]
fn a_world_with_nothing_drawn_is_its_colour_and_no_depth() {
    let _gpu = crate::gfx::test_gpu::lock();
    let Some(gpu) = Fixture::new() else { return };
    let show = "#version 120\nuniform sampler2D colortex0;\nuniform sampler2D depthtex0;\nvarying vec2 uv;\nvoid main() { gl_FragColor=vec4(texture2D(colortex0,uv).rg,texture2D(depthtex0,uv).r,1.0); }\n";
    let mut post = gpu.build(post(&[("final", show)]));
    post.set_blank_world(Some(wgpu::Color {
        r: 1.0,
        g: 0.0,
        b: 0.0,
        a: 1.0,
    }));
    assert!(gpu.render(&mut post, [16, 16]).iter().all(|p| *p == [255, 0, 255, 255]));
    // For that frame alone: the next one reads the world it is given (black; depth 0, reversed, is far).
    assert!(gpu.render(&mut post, [16, 16]).iter().all(|p| *p == [0, 0, 255, 255]));
}
