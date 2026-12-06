#!/usr/bin/env bash
# Test v emulátoru (GitHub Actions): instalace, Samba zdroj na hostiteli (10.0.2.2), spuštění,
# Filmy → detail → Přehrát, otočení, restart. Pády a obsah obrazovky jdou do poznámek běhu.
set -u
PKG=cz.marek.kinosal
APK=app/build/outputs/apk/debug/app-debug.apk
mkdir -p shots
note() { echo "::notice title=$1::$(echo "$2" | tr '\n' ' ' | cut -c1-900)"; echo "### $1" >> "$GITHUB_STEP_SUMMARY"; echo "$2" >> "$GITHUB_STEP_SUMMARY"; }
fail() { echo "::error title=$1::$(echo "$2" | tr '\n' ' ' | cut -c1-900)"; echo "### ❌ $1" >> "$GITHUB_STEP_SUMMARY"; echo '```' >> "$GITHUB_STEP_SUMMARY"; echo "$2" >> "$GITHUB_STEP_SUMMARY"; echo '```' >> "$GITHUB_STEP_SUMMARY"; FAILED=1; }
FAILED=0
ui() {      # $1 = název kroku
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    adb pull /sdcard/ui.xml "shots/$1.xml" >/dev/null 2>&1
    adb exec-out screencap -p > "shots/$1.png" 2>/dev/null
    note "Obrazovka: $1" "$(python3 scripts/ci_ui.py texts "shots/$1.xml")"
}
tap() {     # $1 = text, $2 = krok
    local xy; xy=$(python3 scripts/ci_ui.py find "shots/$2.xml" "$1")
    if [ -z "$xy" ]; then fail "Nenalezeno: $1" "na obrazovce $2"; return 1; fi
    adb shell input tap $xy; return 0
}
crashcheck() {   # $1 = krok
    local f; f=$(adb logcat -d -b crash 2>/dev/null; adb logcat -d 2>/dev/null | grep -A 30 "FATAL EXCEPTION" | head -60)
    if echo "$f" | grep -q "$PKG\|FATAL"; then
        # jen podstatné řádky: výjimky, „Caused by“ a místa v našem kódu
        local key; key=$(echo "$f" | grep -E "Caused by|Exception|Error|at cz\.marek" | grep -v "^--" | awk '!seen[$0]++' | head -14)
        fail "PÁD po kroku $1" "$key"
        local i=0
        echo "$f" | grep -E "Caused by|at cz\.marek" | awk '!seen[$0]++' | head -12 | while IFS= read -r l; do
            i=$((i+1)); echo "::error title=Příčina $i ($1)::$(echo "$l" | sed 's/^.*AndroidRuntime: //' | cut -c1-300)"
        done
        adb logcat -c
    fi
    if ! adb shell pidof $PKG >/dev/null; then fail "Aplikace neběží po kroku $1" "proces nenalezen"; fi
}

# Ověří, že video opravdu hraje: klepnutí na video ukáže ovládání s časem (m:ss) a nesmí být „Chyba přehrávání“.
playcheck() {
    local W H; read W H < <(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1 | tr 'x' ' ')
    adb shell input tap $((W / 2)) $((W * 9 / 32 + 90))     # střed videa nahoře
    sleep 1; ui "$1"
    local t; t=$(python3 scripts/ci_ui.py texts "shots/$1.xml")
    if echo "$t" | grep -q "Chyba přehrávání"; then
        fail "Přehrávání selhalo ($1)" "$(echo "$t" | tr '|' '\n' | grep -A4 'Chyba přehrávání' | head -8)"
        note "Log přehrávače" "$(adb logcat -d | grep -i -E 'Kinosal|ExoPlayer|PlaybackException|Samba|SMB' | tail -25)"
    elif echo "$t" | grep -qE '(^| )0:0[3-9]|0:[1-5][0-9]'; then
        note "Přehrávání OK ($1)" "čas na videu: $(echo "$t" | grep -oE '[0-9]+:[0-9]{2}' | head -2 | tr '\n' ' ')"
    else
        fail "Přehrávání neběží ($1)" "na videu není čas ani chyba: $t"
        note "Log přehrávače" "$(adb logcat -d | grep -i -E 'Kinosal|ExoPlayer|PlaybackException|Samba|SMB' | tail -25)"
    fi
}

adb install -r "$APK" || { fail "Instalace" "adb install selhal"; exit 1; }

# 1) první spuštění bez nastavení
adb logcat -c
adb shell am start -W -n $PKG/.MainActivity
sleep 12; crashcheck "první spuštění"; ui "01-prvni-spusteni"

# 2) nastavit Samba zdroj na hostiteli a spustit znovu (sken)
adb shell am force-stop $PKG
cat > /tmp/kinosal.xml <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="sources">[{"id":"src1","name":"Test NAS","host":"10.0.2.2","share":"video","path":"","user":"marek","password":"heslo","domain":"","sname":""}]</string>
    <boolean name="auto_discover" value="false" />
    <int name="min_size_mb" value="0" />
</map>
XML
# SELinux na Androidu 14 nedovolí aplikaci číst /data/local/tmp → poslat obsah přes stdin
adb shell "run-as $PKG mkdir -p shared_prefs"
adb shell "run-as $PKG sh -c 'cat > shared_prefs/kinosal.xml'" < /tmp/kinosal.xml
note "Nastavení vloženo" "$(adb shell "run-as $PKG cat shared_prefs/kinosal.xml" | tr -d '\r' | head -5)"
adb logcat -c
adb shell am start -W -n $PKG/.MainActivity
sleep 30; crashcheck "sken knihovny"; ui "02-po-skenu"

# 3) Filmy → první film → Přehrát
tap "Filmy" "02-po-skenu" && sleep 4; ui "03-filmy"
tap "Pel" "03-filmy" || tap "Matrix" "03-filmy"; sleep 4; crashcheck "detail"; ui "04-detail"
tap "Přehrát" "04-detail" && sleep 12; crashcheck "přehrávání"
playcheck "05-prehravani"

# 4) celá obrazovka a zpět, otočení
tap "Celá obrazovka" "05-prehravani" && sleep 4; ui "06-cela-obrazovka"
adb shell input keyevent KEYCODE_BACK; sleep 3; crashcheck "zpět z celé obrazovky"; ui "07-zpet"
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1; sleep 5; crashcheck "otočení na šířku"; ui "08-na-sirku"
adb shell settings put system user_rotation 0; sleep 4; crashcheck "otočení zpět"

# 4b) MP4 s indexem na konci a diakritikou/čárkou/# v názvu
adb shell input keyevent KEYCODE_BACK; sleep 2; ui "08b-zpet"
tap "Filmy" "08b-zpet"; sleep 3; ui "08c-filmy"
tap "Hal" "08c-filmy" && sleep 4 && ui "08d-detail-mp4" && tap "Přehrát" "08d-detail-mp4" && sleep 14 && crashcheck "přehrávání MP4" && playcheck "08e-prehravani-mp4"

# 5) seriál
adb shell input keyevent KEYCODE_BACK; sleep 2; ui "09-zpet2"
tap "Seriály" "09-zpet2" && sleep 4; ui "10-serialy"
tap "Breaking" "10-serialy"; sleep 4; crashcheck "detail seriálu"; ui "11-serial"

# 5b) seriál bez S01E02 v názvu musí být mezi seriály; velký soubor 20 Mb/s s AC3 musí hrát
T10=$(python3 scripts/ci_ui.py texts "shots/10-serialy.xml")
if echo "$T10" | grep -q "Návštěvníci"; then note "Rozpoznání seriálu OK" "Návštěvníci jsou mezi seriály"; else fail "Rozpoznání seriálu" "Návštěvníci nejsou mezi seriály: $T10"; fi
adb shell input keyevent KEYCODE_BACK; sleep 2; ui "11b-serialy"
tap "Návštěvníci" "11b-serialy" && sleep 4 && ui "11c-navstevnici" && tap "Pohádka" "11c-navstevnici" && sleep 15 && crashcheck "velký soubor" && playcheck "11d-velky-soubor"

# 6) restart aplikace (načtení uložené knihovny)
adb shell am force-stop $PKG; adb logcat -c
adb shell am start -W -n $PKG/.MainActivity
sleep 12; crashcheck "restart"; ui "12-restart"

CR=$(adb shell run-as $PKG cat files/crash.txt 2>/dev/null)
[ -n "$CR" ] && fail "crash.txt" "$CR"
LIB=$(adb shell run-as $PKG ls -la files 2>/dev/null)
note "Soubory aplikace" "$LIB"
[ "$FAILED" = 0 ] && note "Výsledek" "Test v emulátoru prošel bez pádu." || exit 1
