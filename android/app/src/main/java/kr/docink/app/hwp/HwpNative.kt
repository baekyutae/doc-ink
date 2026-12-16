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
}
