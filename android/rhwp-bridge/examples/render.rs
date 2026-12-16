//! 컴퓨터에서 브리지를 시험한다: cargo run --release --example render -- <문서> <쪽> <폭px> <출력.png> [글꼴...]
use std::time::Instant;
fn main() {
    let a: Vec<String> = std::env::args().collect();
    let fonts = a[5..].iter().map(std::path::PathBuf::from).collect();
    rhwp_bridge::set_fonts(fonts);
    let bytes = std::fs::read(&a[1]).unwrap();
    let t = Instant::now();
    let doc = rhwp_bridge::Doc::open(&bytes, None).unwrap();
    println!("open {:?} pages {}", t.elapsed(), doc.page_count());
    let page: u32 = a[2].parse().unwrap();
    let width: u32 = a[3].parse().unwrap();
    println!("size {:?}", doc.page_size(page).unwrap());
    for i in 0..3 {
        let t = Instant::now();
        let (w, h, px, stride) = doc.render(page, width).unwrap();
        println!("render#{i} {:?} -> {}x{} stride {}", t.elapsed(), w, h, stride);
        if i == 0 {
            // premultiplied RGBA 를 흰 배경에 합성해 PNG(무압축 대신 간단한 PPM)로 저장
            let mut rgb = Vec::with_capacity((w * h * 3) as usize);
            for y in 0..h as usize {
                for x in 0..w as usize {
                    let p = &px[y * stride + x * 4..y * stride + x * 4 + 4];
                    let inv = 255 - p[3] as u32;
                    for c in 0..3 {
                        rgb.push((p[c] as u32 + inv).min(255) as u8);
                    }
                }
            }
            let mut out = format!("P6\n{} {}\n255\n", w, h).into_bytes();
            out.extend_from_slice(&rgb);
            std::fs::write(&a[4], out).unwrap();
        }
    }
}
