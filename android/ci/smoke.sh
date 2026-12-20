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
# 화면 키보드를 꺼서(연락처 권한 창 등) 입력 창 단추를 가리지 않게 한다. 글자 입력은 키 이벤트로 그대로 된다
# 전체 화면 첫 안내 창(시스템)이 뒤 단계를 가리지 않게 미리 확인 처리
adb shell settings put secure immersive_mode_confirmations confirmed
adb shell ime disable com.android.inputmethod.latin/.LatinIME || true
# 도구판: 고른 펜을 한 번 더 누르면 색·굵기 창
tap_text "펜"; sleep 2
adb exec-out screencap -p > smoke/3-pen-options.png
adb shell input keyevent KEYCODE_BACK; sleep 1
# 메모 붙이기
tap_text "메모"; sleep 1
adb shell input tap 1500 700; sleep 2
adb shell input text "BGM%sfade%sout%shere"; sleep 1
tap_text "확인"; sleep 2
# 큐 두 개 만들기: 하나는 손가락으로 네모를 끌어서, 하나는 ‘쪽 전체’로
tap_text "큐"; sleep 2
tap_text "+ 큐 추가"; sleep 1
adb exec-out screencap -p > smoke/3a-cue-banner.png
adb shell input swipe 700 400 1400 700 800; sleep 2
adb exec-out screencap -p > smoke/3a-cue-dialog.png
adb shell input text "11:00"; adb shell input keyevent KEYCODE_TAB
adb shell input text "opening"; sleep 1
tap_text "확인"; sleep 2
tap_text "+ 큐 추가"; sleep 1
tap_text "쪽 전체"; sleep 2
adb shell input text "11:05"; sleep 1
tap_text "확인"; sleep 2
tap_text "✓ 완료하고 다음 큐로"; sleep 2
tap_text "✓ 확인"; sleep 1
adb exec-out screencap -p > smoke/3b-extras.png
# 진행 모드: 가로 → 다음 큐 → 세로 → 끝내기
tap_text "진행 모드"; sleep 5
adb exec-out screencap -p > smoke/3c-slide.png
tap_text "✓ 완료·다음"; sleep 4
adb exec-out screencap -p > smoke/3d-slide-next.png
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1; sleep 5
adb exec-out screencap -p > smoke/3e-slide-rotated.png
adb shell settings put system user_rotation 0; sleep 4
tap_text "✕ 끝내기"; sleep 3
adb exec-out screencap -p > smoke/3f-after-slide.png
adb shell settings put system user_rotation 1; sleep 5
adb exec-out screencap -p > smoke/3f-portrait.png
adb shell settings put system user_rotation 0; sleep 4
# 글자 찾기: 숫자로 찾고(에뮬레이터 입력은 영숫자만) 다음 곳으로, 목록 열기
tap_text "찾기"; sleep 2
adb shell input text "8,100"; sleep 3
adb exec-out screencap -p > smoke/3g-search.png
tap_text "▼"; sleep 2
tap_text "결과 목록"; sleep 2
adb exec-out screencap -p > smoke/3h-search-list.png
adb shell input keyevent KEYCODE_BACK; sleep 1
tap_text "✕"; sleep 1
tap_text "내보내기"; sleep 2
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
