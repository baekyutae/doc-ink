//! doc-ink Android ↔ rhwp 브리지.
//!
//! Kotlin 쪽 `kr.docink.app.hwp.HwpNative` 가 이 함수들을 부른다.
//! 문서 하나 = `Box<Doc>` 하나이며, 그 포인터(jlong)를 핸들로 주고받는다.
//! 같은 문서 핸들은 한 스레드(앱의 렌더 스레드)에서만 쓴다.

use std::path::PathBuf;
use std::sync::OnceLock;

use rhwp::paint::RenderProfile;
use rhwp::renderer::font_environment::FontEnvironment;
use rhwp::DocumentCore;

static FONTS: OnceLock<Vec<PathBuf>> = OnceLock::new();

pub struct Doc {
    core: DocumentCore,
}

#[derive(Debug)]
pub struct PageSize {
    pub width: f64,
    pub height: f64,
}

/// 앱이 함께 넣은 글꼴(나눔고딕·나눔명조 등) 파일 경로. 한 번만 설정된다.
pub fn set_fonts(paths: Vec<PathBuf>) {
    let _ = FONTS.set(paths);
}

fn fonts() -> &'static [PathBuf] {
    FONTS.get().map(|v| v.as_slice()).unwrap_or(&[])
}

impl Doc {
    pub fn open(bytes: &[u8], password: Option<&str>) -> Result<Doc, String> {
        let core = match password {
            Some(pw) if !pw.is_empty() => DocumentCore::from_bytes_with_password(bytes, pw.as_bytes()),
            _ => DocumentCore::from_bytes(bytes),
        }
        .map_err(|e| e.to_string())?;
        let mut doc = Doc { core };
        if !fonts().is_empty() {
            // 기기에 없는 한컴·윈도 글꼴을 함께 넣은 나눔 글꼴로 바꿔 그린다(쪽 배치는 원본 그대로)
            let _ = doc.use_bundled_fonts();
        }
        Ok(doc)
    }

    fn use_bundled_fonts(&mut self) -> Result<(), String> {
        let plan: serde_json::Value =
            serde_json::from_str(&self.core.get_document_font_selection_plan()).map_err(|e| e.to_string())?;
        let mut subs = serde_json::Map::new();
        for r in plan["requests"].as_array().into_iter().flatten() {
            let Some(src) = r["source"].as_str() else { continue };
            if src.is_empty() || src.trim() != src || src.len() > 256 || subs.len() >= 200 {
                continue;
            }
            if src.chars().any(|c| c.is_control() || matches!(c, ',' | '\'' | '"' | '\\' | ';' | '{' | '}')) {
                continue;
            }
            subs.insert(src.to_string(), serde_json::Value::from(bundled_family(src)));
        }
        if subs.is_empty() {
            return Ok(());
        }
        let json = serde_json::json!({ "id": "docink-nanum", "substitutions": subs }).to_string();
        let env = FontEnvironment::from_json(&json).map_err(|e| e.to_string())?;
        self.core.set_font_environment(Some(env)).map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn page_count(&self) -> u32 {
        self.core.page_count()
    }

    pub fn page_size(&self, page: u32) -> Result<PageSize, String> {
        let json = self.core.get_page_info_native(page).map_err(|e| e.to_string())?;
        let v: serde_json::Value = serde_json::from_str(&json).map_err(|e| e.to_string())?;
        let w = v["width"].as_f64().ok_or("page width missing")?;
        let h = v["height"].as_f64().ok_or("page height missing")?;
        Ok(PageSize { width: w, height: h })
    }

    /// 페이지를 `width` 픽셀 폭으로 흰 바탕에 그린다. 결과: (너비, 높이, 불투명 RGBA, 행 바이트 수)
    /// 쪽의 일부(문서 단위 x, y, w, h)만 `out_width` 화소 폭으로 그린다. 진행 모드 확대용.
    /// 쪽 전체를 크게 그리지 않고 512화소 조각 단위로 필요한 부분만 그려 메모리를 아낀다.
    /// 반환 바이트는 premultiplied RGBA (투명 바탕)
    /// 쪽의 글자 위치. 한 줄에 런 하나: `x y w h<TAB>글자별x(쉼표)<TAB>글자`
    /// (문서 단위, 글자별 x 는 런 왼쪽 기준). JSON 보다 가볍게 넘기려고 줄 형식으로 만든다.
    pub fn page_text(&self, page: u32) -> Result<String, String> {
        let js = self.core.get_page_text_layout_native(page).map_err(|e| e.to_string())?;
        let v: serde_json::Value = serde_json::from_str(&js).map_err(|e| e.to_string())?;
        let mut out = String::new();
        for r in v["runs"].as_array().map(|a| a.as_slice()).unwrap_or(&[]) {
            let t = r["text"].as_str().unwrap_or("");
            if t.trim().is_empty() { continue; }
            let f = |k: &str| r[k].as_f64().unwrap_or(0.0);
            let cx: Vec<String> = r["charX"].as_array().map(|a| a.iter().map(|x| format!("{:.1}", x.as_f64().unwrap_or(0.0))).collect()).unwrap_or_default();
            let t = t.replace(['\t', '\n', '\r'], " ");
            out.push_str(&format!("{:.1} {:.1} {:.1} {:.1}\t{}\t{}\n", f("x"), f("y"), f("w"), f("h"), cx.join(","), t));
        }
        Ok(out)
    }

    pub fn render_region(&self, page: u32, x: f64, y: f64, w: f64, h: f64, out_width: u32) -> Result<(i32, i32, Vec<u8>, usize), String> {
        use rhwp::renderer::layer_renderer::RasterRenderOptions;
        use rhwp::renderer::raster_pixels::RasterRegion;
        use rhwp::renderer::skia::SkiaLayerRenderer;
        if !(w > 0.0 && h > 0.0) || out_width == 0 {
            return Err("invalid region".into());
        }
        let tree = self
            .core
            .build_page_layer_tree_with_profile(page, RenderProfile::Print)
            .map_err(|e| e.to_string())?;
        let mut opt = RasterRenderOptions::default();
        opt.scale = out_width as f64 / w;
        let px = SkiaLayerRenderer::new()
            .with_font_paths(fonts())
            .render_tiled_region_pixels_with_options(&tree, RasterRegion { x, y, width: w, height: h }, opt)
            .map_err(|e| e.to_string())?
            .pixels;
        Ok((px.width, px.height, px.bytes, px.stride))
    }

    pub fn render(&self, page: u32, width: u32) -> Result<(i32, i32, Vec<u8>, usize), String> {
        let px = self
            .core
            .render_page_pixels_native_at_width(page, width, RenderProfile::Print, fonts())
            .map_err(|e| e.to_string())?;
        // 투명 바탕을 흰 종이로 합성(premultiplied: c + (255 - a)). 화면에서 알파 합성을 없앤다.
        let mut bytes = px.bytes;
        let row = px.width as usize * 4;
        for y in 0..px.height as usize {
            for p in bytes[y * px.stride..y * px.stride + row].chunks_exact_mut(4) {
                let inv = 255 - p[3];
                p[0] = p[0].saturating_add(inv);
                p[1] = p[1].saturating_add(inv);
                p[2] = p[2].saturating_add(inv);
                p[3] = 255;
            }
        }
        Ok((px.width, px.height, bytes, px.stride))
    }
}

/// 원본 글꼴 이름으로 명조(바탕) 계열인지 고딕 계열인지 고른다
fn bundled_family(name: &str) -> &'static str {
    let l = name.to_lowercase();
    let serif = ["명조", "바탕", "궁서", "신명조", "batang", "myeongjo", "myungjo", "gungsuh", "times", "georgia", "palatino", "hymjre"]
        .iter()
        .any(|k| l.contains(k))
        || (l.contains("serif") && !l.contains("sans"));
    if serif { "NanumMyeongjo" } else { "NanumGothic" }
}

// ---------------- JNI ----------------
#[allow(non_snake_case)]
mod jni_api {
    use super::*;
    use jni::objects::{JByteArray, JClass, JObjectArray, JString};
    use jni::sys::{jfloatArray, jint, jintArray, jlong};
    use jni::JNIEnv;
    use std::panic::{catch_unwind, AssertUnwindSafe};

    fn throw(env: &mut JNIEnv, msg: &str) {
        let _ = env.throw_new("java/io/IOException", msg);
    }

    fn guard<T, F: FnOnce() -> Result<T, String>>(env: &mut JNIEnv, default: T, f: F) -> T {
        match catch_unwind(AssertUnwindSafe(f)) {
            Ok(Ok(v)) => v,
            Ok(Err(e)) => {
                throw(env, &e);
                default
            }
            Err(_) => {
                throw(env, "한글 문서를 처리하다 내부 오류가 났습니다");
                default
            }
        }
    }

    unsafe fn doc<'a>(h: jlong) -> &'a Doc {
        &*(h as *const Doc)
    }

    #[no_mangle]
    pub extern "system" fn Java_kr_docink_app_hwp_HwpNative_setFonts(mut env: JNIEnv, _c: JClass, paths: JObjectArray) {
        let n = env.get_array_length(&paths).unwrap_or(0);
        let mut out = Vec::new();
        for i in 0..n {
            if let Ok(o) = env.get_object_array_element(&paths, i) {
                let s: String = env.get_string(&JString::from(o)).map(|s| s.into()).unwrap_or_default();
                if !s.is_empty() {
                    out.push(PathBuf::from(s));
                }
            }
        }
        set_fonts(out);
    }

    #[no_mangle]
    pub extern "system" fn Java_kr_docink_app_hwp_HwpNative_open(
        mut env: JNIEnv,
        _c: JClass,
        bytes: JByteArray,
        password: JString,
    ) -> jlong {
        let data = match env.convert_byte_array(&bytes) {
            Ok(d) => d,
            Err(e) => {
                throw(&mut env, &e.to_string());
                return 0;
            }
        };
        let pw: Option<String> = if password.is_null() {
            None
        } else {
            env.get_string(&password).ok().map(|s| s.into())
        };
        guard(&mut env, 0, || Doc::open(&data, pw.as_deref()).map(|d| Box::into_raw(Box::new(d)) as jlong))
    }

    #[no_mangle]
    pub extern "system" fn Java_kr_docink_app_hwp_HwpNative_close(_env: JNIEnv, _c: JClass, h: jlong) {
        if h != 0 {
            unsafe { drop(Box::from_raw(h as *mut Doc)) };
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_kr_docink_app_hwp_HwpNative_pageCount(mut env: JNIEnv, _c: JClass, h: jlong) -> jint {
        guard(&mut env, 0, || Ok(unsafe { doc(h) }.page_count() as jint))
    }

    /// 쪽 글자 위치(줄 형식, Doc::page_text 참고). 실패하면 IOException
    #[no_mangle]
    pub extern "system" fn Java_kr_docink_app_hwp_HwpNative_pageText(
        mut env: JNIEnv,
        _c: JClass,
        h: jlong,
        page: jint,
    ) -> jni::sys::jstring {
        let r = guard(&mut env, None, || unsafe { doc(h) }.page_text(page as u32).map(Some));
        match r.and_then(|t| env.new_string(t).ok()) {
            Some(s) => s.into_raw(),
            None => std::ptr::null_mut(),
        }
    }

    /// [너비, 높이] (페이지 단위, 96dpi 픽셀)
    #[no_mangle]
    pub extern "system" fn Java_kr_docink_app_hwp_HwpNative_pageSize(
        mut env: JNIEnv,
        _c: JClass,
        h: jlong,
        page: jint,
    ) -> jfloatArray {
        let r = guard(&mut env, None, || {
            unsafe { doc(h) }.page_size(page as u32).map(|s| Some([s.width as f32, s.height as f32]))
        });
        match r {
            Some(v) => match env.new_float_array(2) {
                Ok(arr) => {
                    let _ = env.set_float_array_region(&arr, 0, &v);
                    arr.into_raw()
                }
                Err(_) => std::ptr::null_mut(),
            },
            None => std::ptr::null_mut(),
        }
    }

    /// 쪽의 일부만 그린다. rect = [x, y, w, h] (문서 단위)
    #[no_mangle]
    pub extern "system" fn Java_kr_docink_app_hwp_HwpNative_renderRegion<'l>(
        mut env: JNIEnv<'l>,
        _c: JClass,
        h: jlong,
        page: jint,
        rect: jfloatArray,
        width: jint,
        dims: jintArray,
    ) -> JByteArray<'l> {
        let rect = unsafe { jni::objects::JFloatArray::from_raw(rect) };
        let mut r = [0f32; 4];
        if env.get_float_array_region(&rect, 0, &mut r).is_err() {
            return JByteArray::default();
        }
        let res = guard(&mut env, None, || {
            let (w, hgt, bytes, stride) = unsafe { doc(h) }.render_region(
                page as u32, r[0] as f64, r[1] as f64, r[2] as f64, r[3] as f64, width.max(1) as u32)?;
            // 흰 바탕에 얹고(불투명) 행 사이 여백을 없앤다
            let row = w as usize * 4;
            let mut out = Vec::with_capacity(row * hgt as usize);
            for y in 0..hgt as usize {
                out.extend_from_slice(&bytes[y * stride..y * stride + row]);
            }
            for p in out.chunks_exact_mut(4) {
                let inv = 255 - p[3];
                p[0] = p[0].saturating_add(inv);
                p[1] = p[1].saturating_add(inv);
                p[2] = p[2].saturating_add(inv);
                p[3] = 255;
            }
            Ok(Some((w, hgt, out)))
        });
        let Some((w, hgt, packed)) = res else {
            return JByteArray::default();
        };
        let dims = unsafe { jni::objects::JIntArray::from_raw(dims) };
        let _ = env.set_int_array_region(&dims, 0, &[w, hgt]);
        env.byte_array_from_slice(&packed).unwrap_or_default()
    }

    /// 페이지를 그려 ARGB_8888 비트맵에 바로 복사할 수 있는 RGBA 바이트(행 패딩 제거)로 돌려준다.
    /// 반환: [너비, 높이] 를 dims 에 쓰고, 픽셀 바이트 배열을 돌려준다.
    #[no_mangle]
    pub extern "system" fn Java_kr_docink_app_hwp_HwpNative_render<'l>(
        mut env: JNIEnv<'l>,
        _c: JClass,
        h: jlong,
        page: jint,
        width: jint,
        dims: jintArray,
    ) -> JByteArray<'l> {
        let r = guard(&mut env, None, || {
            let (w, hgt, bytes, stride) = unsafe { doc(h) }.render(page as u32, width.max(1) as u32)?;
            let row = w as usize * 4;
            let packed = if stride == row {
                bytes
            } else {
                let mut out = Vec::with_capacity(row * hgt as usize);
                for y in 0..hgt as usize {
                    out.extend_from_slice(&bytes[y * stride..y * stride + row]);
                }
                out
            };
            Ok(Some((w, hgt, packed)))
        });
        let Some((w, hgt, packed)) = r else {
            return JByteArray::default();
        };
        let dims = unsafe { jni::objects::JIntArray::from_raw(dims) };
        let _ = env.set_int_array_region(&dims, 0, &[w, hgt]);
        env.byte_array_from_slice(&packed).unwrap_or_default()
    }
}
