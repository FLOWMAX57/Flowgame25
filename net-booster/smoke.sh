#!/bin/bash
# يشغل التطبيق على المحاكي ويجرب الميزات
set -u
PKG=com.flowgame.netbooster
API=$(adb shell getprop ro.build.version.sdk | tr -d '\r')

fail() {
    echo "FAILED: $1"
    echo "SCREEN: $(adb shell uiautomator dump /sdcard/ui.xml 2>&1)"
    adb exec-out cat /sdcard/ui.xml | grep -o ' text="[^"]*"' | grep -v 'text=""' | sed 's/^/SCREEN:/'
    adb logcat -d -s AndroidRuntime:E | tail -40
    adb exec-out screencap -p > "failure-$API.png"
    exit 1
}
alive() {
    adb shell ps -A 2>/dev/null | grep -q "$PKG" || adb shell ps | grep -q "$PKG" || fail "$1: التطبيق وقع"
    adb logcat -d -s AndroidRuntime:E | grep -q "FATAL EXCEPTION" && fail "$1: crash"
    echo "OK $1"
}
dump() {
    adb shell rm -f /sdcard/ui.xml
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    adb exec-out cat /sdcard/ui.xml
}
# مكان العنصر: النص بالضبط، ولو ما لقينا: النص يحتوي
find_xy() {
    dump | python3 -c '
import re, sys, html
want = sys.argv[1]
nodes = []
for node in re.findall(r"<node [^>]*>", sys.stdin.read()):
    t = re.search(r" text=\"([^\"]*)\"", node)
    b = re.search(r"bounds=\"([^\"]*)\"", node)
    if t and b:
        nodes.append((html.unescape(t.group(1)), list(map(int, re.findall(r"\d+", b.group(1))))))
for match in (lambda t: t.lower() == want.lower(), lambda t: want in t):
    for text, (a, b, c, d) in nodes:
        if match(text) and d > b:
            print((a + c) // 2, (b + d) // 2)
            sys.exit()
' "$1"
}
swipe_up() { adb shell input swipe 500 1300 500 600 300; sleep 1; }
tap() {
    for try in 1 2 3 4 5 6; do
        xy=$(find_xy "$1")
        if [ -n "$xy" ]; then adb shell input tap $xy; sleep 2; return 0; fi
        swipe_up
    done
    fail "ما لقينا '$1' في الشاشة"
}
sees() {
    for try in 1 2 3 4 5 6; do
        dump | grep -q "$1" && { echo "OK شفنا: $1"; return 0; }
        swipe_up
    done
    fail "ما ظهر '$1'"
}
vpn() { adb shell ip addr | grep -q "10.111.222.1" || fail "$1: الـVPN ما اشتغل"; echo "OK $1 vpn"; }
no_vpn() { adb shell ip addr | grep -q "10.111.222.1" && fail "$1: الـVPN لسه شغال"; echo "OK $1 no vpn"; }
open_app() { adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 4; }

python3 net-booster/tests/slow_server.py &
SERVER=$!
trap 'kill $SERVER' EXIT
SHA=$(python3 net-booster/tests/slow_server.py --sha)

adb install -r network-booster.apk || fail "التثبيت"
adb shell appops set $PKG ACTIVATE_VPN allow
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null
adb logcat -c
open_app
alive "فتح التطبيق"
adb exec-out screencap -p > "home-$API.png"

tap "تشغيل"; sleep 8; alive "تشغيل"; vpn "عادي"
tap "الشبكة"; tap "ابدأ الاختبار"; sleep 12; alive "محلل الشبكة"; sees "الفقدان\|ما وصل أي رد"
tap "الإعدادات"; tap "Google"; sleep 4; alive "DNS يدوي"; vpn "DNS يدوي"
tap "تلقائي (الأسرع)"; sleep 2
tap "الرئيسية"; tap "إيقاف"; sleep 4; alive "إيقاف"; no_vpn "إيقاف"

# وضع الألعاب بدون ألعاب مثبتة: لازم يطلب اختيار، ما يوقف النت
tap "الألعاب"; tap "تشغيل Gaming PRO"; alive "بدون ألعاب"; no_vpn "بدون ألعاب"
tap "Settings"; tap "حفظ"
tap "تشغيل Gaming PRO"; sleep 12; alive "Gaming PRO"; vpn "ألعاب"
sees "انقطاعات"
adb exec-out screencap -p > "games-$API.png"
tap "إيقاف والرجوع للوضع الطبيعي"; sleep 3; no_vpn "رجوع من الألعاب"
sees "دقيقة"

# سوشيال
open_app; tap "الرئيسية"; tap "Social PRO — التواصل"; tap "اختيار التطبيقات"; tap "Settings"; tap "حفظ"
tap "تشغيل Social PRO"; sleep 6; alive "Social PRO"; vpn "سوشيال"
tap "إيقاف والرجوع للوضع الطبيعي"; sleep 3; no_vpn "رجوع من السوشيال"

# تنزيل: إيقاف، قفل التطبيق، استكمال، انقطاع شبكة، تحقق
adb shell am start -W -n $PKG/.MainActivity -a android.intent.action.SEND -t text/plain \
    --es android.intent.extra.TEXT "http://10.0.2.2:8765/big.bin" >/dev/null
sleep 3
tap "أضف التنزيل"; sleep 6; alive "بدأ التنزيل"; sees "جاري التنزيل"
adb exec-out screencap -p > "download-$API.png"
tap "إيقاف مؤقت"; sleep 3; sees "متوقف"
adb shell am force-stop $PKG; sleep 2
open_app; tap "التنزيلات"; sees "متوقف"
tap "استكمال"; sleep 3; sees "جاري التنزيل"
adb shell svc wifi disable; adb shell svc data disable; sleep 8; alive "انقطاع الشبكة"
adb shell svc wifi enable; adb shell svc data enable
for i in $(seq 1 60); do dump | grep -q "اكتمل" && break; sleep 5; done
alive "بعد رجوع الشبكة"; sees "اكتمل"
FILE=$(adb shell "ls /sdcard/Download/big.bin /sdcard/Android/data/$PKG/files/Download/big.bin 2>/dev/null" | tr -d '\r' | grep -v 'No such' | head -1)
[ -n "$FILE" ] || fail "الملف ما موجود"
adb exec-out cat "$FILE" > downloaded.bin
[ "$(sha256sum downloaded.bin | cut -d' ' -f1)" = "$SHA" ] || fail "الملف تالف"
echo "OK الملف مطابق"
tap "حذف من القائمة"; sleep 2; alive "حذف"

# التحديث من جوه التطبيق: نثبت نسخة قديمة ونحدثها منها
adb uninstall $PKG >/dev/null
adb install update-old.apk || fail "تثبيت النسخة القديمة"
if [ "$API" -ge 26 ]; then adb shell appops set $PKG REQUEST_INSTALL_PACKAGES allow
else adb shell settings put secure install_non_market_apps 1; fi
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null
open_app; sleep 4
tap "في تحديث جديد"; tap "تنزيل وتثبيت التحديث"; sleep 10
adb exec-out screencap -p > "installer-$API.png"
if [ "$API" -ge 26 ]; then tap "Update"; else tap "Install"; fi
for i in $(seq 1 20); do
    adb shell dumpsys package $PKG | grep -q "versionCode=2 " && break
    sleep 3
done
adb shell dumpsys package $PKG | grep -q "versionCode=2 " || fail "التحديث ما اتثبت"
echo "OK التحديث من جوه التطبيق"
open_app; alive "فتح بعد التحديث"
echo "ALL OK on API $API"
