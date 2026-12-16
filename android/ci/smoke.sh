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
adb shell input keyevent KEYCODE_BACK
sleep 3
adb exec-out screencap -p > smoke/4-library.png
adb shell uiautomator dump /sdcard/ui.xml && adb pull /sdcard/ui.xml smoke/ui-library.txt
grep -o 'text="[^"]*"' smoke/ui-library.txt
adb logcat -d > smoke/logcat.txt
grep -iE "docink|rhwp|libc\+\+|AndroidRuntime" smoke/logcat.txt | tail -40
if grep -E "FATAL EXCEPTION|UnsatisfiedLinkError" smoke/logcat.txt; then exit 1; fi
exit 0
