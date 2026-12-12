#!/bin/bash
# يشغل التطبيق على المحاكي ويتأكد إنه ما بيقع
set -u
PKG=com.flowgame.netbooster

fail() {
    echo "FAILED: $1"
    adb logcat -d -s AndroidRuntime:E | tail -40
    adb exec-out screencap -p > failure.png
    exit 1
}
alive() {
    adb shell pidof $PKG >/dev/null || fail "$1: التطبيق وقع"
    adb logcat -d -s AndroidRuntime:E | grep -q "FATAL EXCEPTION" && fail "$1: crash"
    echo "OK $1"
}
# يلمس أول عنصر نصه يحتوي $1، مع التمرير لو ما ظاهر
tap() {
    for try in 1 2 3 4; do
        adb shell uiautomator dump /sdcard/ui.xml >/dev/null
        xy=$(adb exec-out cat /sdcard/ui.xml | python3 -c '
import re, sys
for node in re.findall(r"<node [^>]*>", sys.stdin.read()):
    text = re.search(r" text=\"([^\"]*)\"", node).group(1)
    if sys.argv[1] in text:
        a, b, c, d = map(int, re.findall(r"\d+", re.search(r"bounds=\"([^\"]*)\"", node).group(1)))
        print((a + c) // 2, (b + d) // 2)
        break' "$1")
        if [ -n "$xy" ]; then adb shell input tap $xy; return 0; fi
        adb shell input swipe 500 1500 500 700 300
        sleep 2
    done
    fail "ما لقينا '$1' في الشاشة"
}
top() { adb shell input swipe 500 600 500 1900 100; adb shell input swipe 500 600 500 1900 100; sleep 2; }
vpn() { adb shell ip addr | grep -q "10.111.222.1" || fail "$1: الـVPN ما اشتغل"; echo "OK $1 vpn"; }

adb install -r net-booster/app/build/outputs/apk/debug/app-debug.apk || fail "التثبيت"
adb shell appops set $PKG ACTIVATE_VPN allow
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
adb logcat -c
adb shell am start -W -n $PKG/.MainActivity
sleep 8
alive "فتح التطبيق"
adb exec-out screencap -p > open.png

tap "تشغيل"; sleep 10; alive "تشغيل"; vpn "عادي"
top; tap "وضع الألعاب"; sleep 8; alive "وضع الألعاب"; vpn "ألعاب"
top; tap "وضع السوشيال والتنزيل"; sleep 8; alive "وضع السوشيال"; vpn "سوشيال"
adb exec-out screencap -p > running.png
top; tap "عادي:"; sleep 6; alive "رجوع للعادي"
tap "نزّل بسرعة"; sleep 3; alive "تنزيل برابط فاضي"
top; tap "إيقاف"; sleep 5; alive "إيقاف"

adb shell am start -W -n $PKG/.MainActivity -a android.intent.action.SEND -t text/plain \
    --es android.intent.extra.TEXT "https://dl.google.com/android/repository/platform-tools-latest-linux.zip"
sleep 3; tap "نزّل بسرعة"; sleep 25; alive "تنزيل ملف"
adb exec-out screencap -p > download.png
adb shell ls -l /sdcard/Download
adb shell ls /sdcard/Download | grep -q platform-tools || fail "الملف ما نزل"
echo "ALL OK"
