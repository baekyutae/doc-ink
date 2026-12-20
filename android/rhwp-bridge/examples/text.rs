//! 쪽 글자 위치 확인: <문서> <쪽>
fn main() {
    let a: Vec<String> = std::env::args().collect();
    let doc = rhwp_bridge::Doc::open(&std::fs::read(&a[1]).unwrap(), None).unwrap();
    let t = std::time::Instant::now();
    let mut total = 0;
    for p in 0..doc.page_count() { total += doc.page_text(p).unwrap().len(); }
    println!("all pages {:?}, {} bytes", t.elapsed(), total);
    print!("{}", doc.page_text(a[2].parse().unwrap()).unwrap());
}
