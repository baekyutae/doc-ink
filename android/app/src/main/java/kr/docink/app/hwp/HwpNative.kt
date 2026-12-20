package kr.docink.app.hwp

/** Rust(rhwp) 브리지. 같은 문서 핸들은 한 스레드에서만 쓴다. */
object HwpNative {
    init {
        System.loadLibrary("rhwp_bridge")
    }

    @JvmStatic external fun setFonts(paths: Array<String>)

    /** 실패하면 IOException. password 는 없으면 null */
    @JvmStatic external fun open(bytes: ByteArray, password: String?): Long

    @JvmStatic external fun close(handle: Long)

    @JvmStatic external fun pageCount(handle: Long): Int

    /** [너비, 높이] (96dpi 기준 픽셀) */
    @JvmStatic external fun pageSize(handle: Long, page: Int): FloatArray?

    /** RGBA(premultiplied) 픽셀. dims 에 [너비, 높이] 를 쓴다 */
    @JvmStatic external fun render(handle: Long, page: Int, width: Int, dims: IntArray): ByteArray?

    /** 영역 [x,y,w,h](문서 단위)를 폭 width 로 그린 불투명 RGBA. dims 에 [너비, 높이] */
    @JvmStatic external fun renderRegion(handle: Long, page: Int, rect: FloatArray, width: Int, dims: IntArray): ByteArray?

    /** 쪽 글자 위치(한 줄에 런 하나: `x y w h<TAB>글자 경계들<TAB>글자`) */
    @JvmStatic external fun pageText(handle: Long, page: Int): String?
}
