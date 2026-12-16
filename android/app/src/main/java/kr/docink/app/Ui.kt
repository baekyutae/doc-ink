package kr.docink.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/** 화면 밖 작업(파일 읽기·쓰기)용 스레드 하나 */
object Io {
    val pool = Executors.newSingleThreadExecutor()
}

fun Context.dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
fun Context.dpi(v: Float) = dp(v).toInt()

fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = Color.TRANSPARENT) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radius
    if (stroke > 0) setStroke(stroke, strokeColor)
}

fun Activity.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

/** 확인 창 */
fun Activity.confirm(msg: String, ok: String, onOk: () -> Unit) {
    AlertDialog.Builder(this).setMessage(msg)
        .setPositiveButton(ok) { _, _ -> onOk() }
        .setNegativeButton("취소", null).show()
}

/** 글자 입력 창 */
fun Activity.askText(title: String, value: String = "", ok: String = "확인", password: Boolean = false, number: Boolean = false, onOk: (String) -> Unit) {
    val input = EditText(this).apply {
        setText(value); setSelectAllOnFocus(true); setSingleLine()
        textSize = 17f
        if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        if (number) inputType = InputType.TYPE_CLASS_NUMBER
    }
    val box = FrameLayout(this).apply { setPadding(dpi(20f), dpi(8f), dpi(20f), 0); addView(input) }
    val d = AlertDialog.Builder(this).setTitle(title).setView(box)
        .setPositiveButton(ok) { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onOk) }
        .setNegativeButton("취소", null).create()
    d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    d.show()
    input.requestFocus()
}

/** 선택지 목록 창 */
fun Activity.choose(title: String, items: List<Pair<String, String>>, onPick: (String) -> Unit) {
    AlertDialog.Builder(this).setTitle(title)
        .setItems(items.map { it.second }.toTypedArray()) { _, i -> onPick(items[i].first) }
        .setNegativeButton("닫기", null).show()
}

/** 진행 중 표시 */
class Busy(private val a: Activity) {
    private var d: AlertDialog? = null
    private var tv: TextView? = null
    fun show(msg: String) {
        if (d == null) {
            tv = TextView(a).apply { textSize = 17f; gravity = Gravity.CENTER_VERTICAL; setPadding(a.dpi(24f), a.dpi(24f), a.dpi(24f), a.dpi(24f)) }
            d = AlertDialog.Builder(a).setView(tv).setCancelable(false).show()
        }
        tv?.text = msg
    }
    fun hide() { d?.dismiss(); d = null }
}

fun View.visible(v: Boolean) { visibility = if (v) View.VISIBLE else View.GONE }
