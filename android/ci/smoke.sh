#!/usr/bin/env bash
# 에뮬레이터 확인: 설치 → 공개 예제 한글 문서 열기 → 필기 → 화면 저장 → 오류 기록 확인
set -x
mkdir -p smoke
adb install -r -g out/doc-ink-x86_64.apk
adb shell am start -W -n kr.docink.app/.LibraryActivity
sleep 4
adb exec-out screencap -p > smoke/1-library.png
adb push samples/sample.hwp /sdcard/Download/sample.hwp
adb shell am start -W -a android.intent.action.VIEW -d file:///sdcard/Download/sample.hwp -t application/x-hwp -n kr.docink.app/.LibraryActivity
sleep 15
adb exec-out screencap -p > smoke/2-reader.png
adb shell uiautomator dump /sdcard/ui.xml && adb pull /sdcard/ui.xml smoke/ui-reader.txt
grep -o 'text="[^"]*"' smoke/ui-reader.txt
adb shell input swipe 300 500 900 650 500
sleep 2
adb exec-out screencap -p > smoke/3-ink.png
# 화면에서 글자를 찾아 누른다
tap_text() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb pull /sdcard/ui.xml smoke/ui-now.xml >/dev/null
  b=$(python3 - "$1" <<'PY'
import re,sys,html
x=open('smoke/ui-now.xml',encoding='utf-8').read()
for m in re.finditer(r'text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x):
    if html.unescape(m.group(1)).startswith(sys.argv[1]):
        a,b,c,d=map(int,m.groups()[1:]);print((a+c)//2,(b+d)//2);break
PY
)
  [ -n "$b" ] && adb shell input tap $b
}
# 메모 붙이기
tap_text "📝 메모"; sleep 1
adb shell input tap 1500 700; sleep 2
adb shell input text "BGM%sfade%sout%shere"; sleep 1
tap_text "확인"; sleep 2
# 큐 두 개 만들고 하나 완료
tap_text "🎬 큐 진행"; sleep 2
for y in 500 900; do
  tap_text "+ 큐 추가"; sleep 1
  adb shell input tap 900 $y; sleep 2
  adb shell input text "11:0$((y/500))"; adb shell input keyevent KEYCODE_TAB
  adb shell input text "cue$y"; sleep 1
  tap_text "확인"; sleep 2
done
tap_text "✓ 완료하고 다음 큐로"; sleep 2
tap_text "✓ 확인"; sleep 1
adb exec-out screencap -p > smoke/3b-extras.png
tap_text "PDF 내보내기"; sleep 2
adb exec-out screencap -p > smoke/4-export-menu.png
tap_text "전체 쪽 → 보내기"; sleep 8
adb exec-out screencap -p > smoke/5-share.png
adb shell input keyevent KEYCODE_BACK; sleep 1
adb shell input keyevent KEYCODE_BACK
sleep 3
adb exec-out screencap -p > smoke/6-library.png
adb shell uiautomator dump /sdcard/ui.xml && adb pull /sdcard/ui.xml smoke/ui-library.txt
grep -o 'text="[^"]*"' smoke/ui-library.txt
adb logcat -d > smoke/logcat.txt
grep -iE "docink|rhwp|libc\+\+|AndroidRuntime" smoke/logcat.txt | tail -40
if grep -E "FATAL EXCEPTION|UnsatisfiedLinkError" smoke/logcat.txt; then exit 1; fi
exit 0
