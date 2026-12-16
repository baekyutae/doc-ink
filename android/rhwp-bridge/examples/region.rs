//! 쪽 일부 렌더 확인: <문서> <쪽> <x> <y> <w> <h> <출력폭> <out.ppm> [글꼴...]
use std::time::Instant;
fn main() {
    let a: Vec<String> = std::env::args().collect();
    rhwp_bridge::set_fonts(a[9..].iter().map(std::path::PathBuf::from).collect());
    let doc = rhwp_bridge::Doc::open(&std::fs::read(&a[1]).unwrap(), None).unwrap();
    let f = |i: usize| a[i].parse::<f64>().unwrap();
    let t = Instant::now();
    let (w, h, px, stride) = doc.render_region(a[2].parse().unwrap(), f(3), f(4), f(5), f(6), a[7].parse().unwrap()).unwrap();
    println!("region {:?} -> {}x{}", t.elapsed(), w, h);
    let mut out = format!("P6\n{} {}\n255\n", w, h).into_bytes();
    for y in 0..h as usize { for x in 0..w as usize {
        let p = &px[y * stride + x * 4..y * stride + x * 4 + 4];
        let inv = 255 - p[3] as u32;
        for c in 0..3 { out.push((p[c] as u32 + inv).min(255) as u8); }
    }}
    std::fs::write(&a[8], out).unwrap();
}
