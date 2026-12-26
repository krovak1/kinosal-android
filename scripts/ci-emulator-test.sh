#!/usr/bin/env bash
# Test v emulátoru (GitHub Actions): instalace, Samba zdroj na hostiteli (10.0.2.2), spuštění,
# Filmy → detail → Přehrát, otočení, restart. Pády a obsah obrazovky jdou do poznámek běhu.
set -u
PKG=cz.marek.kinosal
APK=app/build/outputs/apk/debug/app-x86_64-debug.apk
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
tap() {     # $1 = text, $2 = krok, $3 = „last“ (poslední shoda)
    local xy; xy=$(python3 scripts/ci_ui.py find "shots/$2.xml" "$1" "${3:-}")
    if [ -z "$xy" ]; then fail "Nenalezeno: $1" "na obrazovce $2"; return 1; fi
    adb shell input tap $xy; return 0
}
crashcheck() {   # $1 = krok
    local f; f=$(adb logcat -d -b crash 2>/dev/null; adb logcat -d 2>/dev/null | grep -A 30 "FATAL EXCEPTION" | head -60)
    # jen pády naší aplikace (uiautomator občas sám spadne na NullPointerException – to není chyba aplikace)
    if echo "$f" | grep -q "Process: $PKG"; then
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

# ukázat ovládání přehrávače „čerstvě“ (ovládání se samo schová po 4 s, klepnutí na video ho přepíná):
# když je vidět, klepnout 2× (schovat + ukázat = nový odpočet), jinak 1×; pak hned výpis bez snímku obrazovky
ctldump() {
    adb shell uiautomator dump /sdcard/c.xml >/dev/null 2>&1; adb pull /sdcard/c.xml "shots/$1.xml" >/dev/null 2>&1
}
showctl() {   # $1 = název kroku (výpis do shots/$1.xml)
    local step="${1:-_c}"
    ctldump "$step"
    local XY; XY=$(python3 scripts/ci_ui.py video "shots/$step.xml")
    if [ -z "$XY" ]; then note "Obrazovka: $step" "video není na obrazovce: $(python3 scripts/ci_ui.py texts "shots/$step.xml" | cut -c1-200)"; return 0; fi
    local X Y; read X Y <<< "$XY"
    if python3 scripts/ci_ui.py texts "shots/$step.xml" | grep -q "Přehrát / pauza"; then
        adb shell input tap $X $Y; sleep 1      # pauza delší než dvojklepnutí (to přetáčí / pozastaví)
    fi
    adb shell input tap $X $Y; sleep 1
    ctldump "$step"
    note "Obrazovka: $step" "$(python3 scripts/ci_ui.py texts "shots/$step.xml")"
}

# Ověří, že video opravdu hraje: klepnutí na video ukáže ovládání s časem (m:ss) a nesmí být „Chyba přehrávání“.
playcheck() {
    showctl "$1"
    local t; t=$(python3 scripts/ci_ui.py texts "shots/$1.xml")
    if echo "$t" | grep -q "Chyba přehrávání"; then
        fail "Přehrávání selhalo ($1)" "$(echo "$t" | tr '|' '\n' | grep -A4 'Chyba přehrávání' | head -8)"
        note "Log přehrávače" "$(adb logcat -d | grep -i -E 'Kinosal|VLC|libvlc|smb2|Samba|SMB' | tail -25)"
    elif echo "$t" | grep -qE '(^| )0:0[3-9]|0:[1-5][0-9]|(^| )[1-9][0-9]*:[0-5][0-9]'; then
        note "Přehrávání OK ($1)" "čas na videu: $(echo "$t" | grep -oE '[0-9]+:[0-9]{2}' | head -2 | tr '\n' ' ')"
    else
        fail "Přehrávání neběží ($1)" "na videu není čas ani chyba: $t"
        note "Rozložení ($1)" "$(python3 scripts/ci_ui.py layout shots/$1.xml | cut -c1-700)"
        note "Log přehrávače" "$(adb logcat -d -s KinosalVLC:I Kinosal:I AndroidRuntime:E | tail -20 | tr '\n' ' ')"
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
    <string name="sync_asked">1</string>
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

# obraz není černý? (testovací video je barevné) – $1 krok, $2 top|full, $3 min. %
imgcheck() {
    # po přepnutí na celou obrazovku může obraz chvíli naskakovat (pomalejší runner) → až 3 pokusy
    local P i
    for i in 1 2 3; do
        ui "$1"
        P=$(python3 scripts/ci_img.py "shots/$1.png" "$2" 2>/dev/null || echo "?")
        [ "$P" != "?" ] && [ "$P" -ge "$3" ] && break
        sleep 3
    done
    if [ "$P" != "?" ] && [ "$P" -ge "$3" ]; then note "Obraz $1" "barevná plocha $P %"; else fail "Černý obraz: $1" "barevná plocha jen $P % (čekáno ≥ $3 %)"; fi
}
sleep 2; imgcheck "05v-obraz-okno" top 15

# 4) celá obrazovka a zpět (nejdřív klepnout na video, ať je vidět ovládání), otočení
showctl "06a-ovladani"; tap "Celá obrazovka" "06a-ovladani" && sleep 3; crashcheck "celá obrazovka"; ui "06-cela-obrazovka"
sleep 4; imgcheck "06v-obraz-cela" full 30
showctl "06p"; tap "−10 s" "06p"; sleep 4; imgcheck "06w-po-posunu" full 30
adb shell input keyevent KEYCODE_BACK; sleep 3; crashcheck "zpět z celé obrazovky"
showctl "07-zpet"
note "Rozložení 07" "$(adb shell wm size | tr -d '\r') rot=$(adb shell dumpsys window displays | grep -o 'mCurrentRotation=[^ ]*' | head -1 | tr -d '\r') :: $(python3 scripts/ci_ui.py layout shots/07-zpet.xml)"
python3 scripts/ci_ui.py texts "shots/07-zpet.xml" | grep -q "Celá obrazovka" && note "Zpět z celé obrazovky OK" "video je zase nahoře" || fail "Zpět z celé obrazovky" "po Zpět není video nahoře"
sleep 3; imgcheck "07v-obraz-po-zpet" top 15
# obraz v obraze (Domů) a návrat
adb shell input keyevent KEYCODE_HOME; sleep 5; ui "07p-pip"
note "PiP" "$(adb shell dumpsys activity activities | grep -o 'mPictureInPicture[^ ]*\|pinned[^ ]*' | head -3 | tr '\n' ' ')"
adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 5; imgcheck "07r-obraz-po-pip" top 15
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1; sleep 5; crashcheck "otočení na šířku"; ui "08-na-sirku"
adb shell settings put system user_rotation 0; adb shell wm user-rotation lock 0 >/dev/null 2>&1; sleep 4; crashcheck "otočení zpět"
note "Displej po otočení zpět" "$(adb shell wm size | tail -1) $(adb shell dumpsys window displays | grep -o 'cur=[0-9]*x[0-9]*' | head -1)"

# zavřít přehrávač (ovládání se samo schovává – zkusit víckrát, nakonec tlačítko Zpět)
closeplayer() {
    for i in 1 2 3; do
        ui "$1-p$i"
        # žádné video na obrazovce → není co zavírat (klepání naslepo by měnilo filtry a nastavení)
        [ -z "$(python3 scripts/ci_ui.py vbounds "shots/$1-p$i.xml")" ] && return 0
        # odpočet „Další díl za …“ by po zavření spustil další díl → nejdřív Zrušit
        local cx; cx=$(python3 scripts/ci_ui.py find "shots/$1-p$i.xml" "Zrušit")
        [ -n "$cx" ] && { adb shell input tap $cx; sleep 1; }
        showctl "$1-$i" >/dev/null 2>&1; ui "$1-$i"
        local xy; xy=$(python3 scripts/ci_ui.py find "shots/$1-$i.xml" "Zavřít přehrávání")
        if [ -n "$xy" ]; then adb shell input tap $xy; sleep 2; return 0; fi
        sleep 1
    done
    note "Zavření přehrávače" "tlačítko nenalezeno ($1) – zavírám tlačítkem Zpět"
    adb shell input keyevent KEYCODE_BACK; sleep 1; return 0
}
# počkat, až se na obrazovce objeví text (seznamy se počítají na pozadí)
waitfor() {   # $1 = text, $2 = krok
    for i in 1 2 3 4 5 6; do
        ui "$2"
        python3 scripts/ci_ui.py texts "shots/$2.xml" | grep -q "$1" && return 0
        sleep 2
    done
    return 1
}
closeplayer "08a-ovladani"
# po zkoušce otočení spustit aplikaci znovu na výšku (emulátor jinak zůstane naležato a seznamy se nevejdou)
adb shell am force-stop $PKG; adb shell wm user-rotation lock 0 >/dev/null 2>&1; adb shell settings put system user_rotation 0
adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 6
note "Displej po restartu" "$(adb shell dumpsys window displays | grep -o 'cur=[0-9]*x[0-9]*' | head -1)"

# návrat na hlavní obrazovku knihovny (tlačítko „Aktualizovat knihovnu“ je jen tam)
home() {
    for i in 1 2 3 4; do
        ui "$1-$i"
        local t; t=$(python3 scripts/ci_ui.py texts "shots/$1-$i.xml")
        echo "$t" | grep -q "Aktualizovat knihovnu" && { cp "shots/$1-$i.xml" "shots/$1.xml"; return 0; }
        if echo "$t" | grep -q "Chrome"; then adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 3; continue; fi
        adb shell input keyevent KEYCODE_BACK; sleep 2
    done
    fail "Návrat na knihovnu" "nepodařilo se vrátit na hlavní obrazovku"; return 1
}

# 4b) MP4 s indexem na konci a diakritikou/čárkou/# v názvu
home "08b-knihovna" && tap "Filmy" "08b-knihovna"; sleep 3; ui "08c-filmy"
tap "Hal" "08c-filmy" && sleep 4 && ui "08d-detail-mp4" && tap "Přehrát" "08d-detail-mp4" && sleep 14 && crashcheck "přehrávání MP4" && playcheck "08e-prehravani-mp4"
closeplayer "08f"

# 5) seriály: Breaking Bad + Návštěvníci (bez S01E02 v názvu) mezi seriály, velký soubor 20 Mb/s s AC3 musí hrát
home "09-knihovna" && tap "Seriály" "09-knihovna" && sleep 2; waitfor "Návštěvníci" "10-serialy"
T10=$(python3 scripts/ci_ui.py texts "shots/10-serialy.xml")
echo "$T10" | grep -q "Návštěvníci" && note "Rozpoznání seriálu OK" "Návštěvníci jsou mezi seriály" || fail "Rozpoznání seriálu" "Návštěvníci nejsou mezi seriály: $T10"
tap "Breaking" "10-serialy"; sleep 4; crashcheck "detail seriálu"; ui "11-serial"
home "11b-knihovna" && tap "Seriály" "11b-knihovna" && sleep 2 && waitfor "Návštěvníci" "11b-serialy"
tap "Návštěvníci" "11b-serialy" && sleep 2 && waitfor "Pohádka" "11c-navstevnici" && tap "Pohádka" "11c-navstevnici" && sleep 15 && crashcheck "velký soubor" && playcheck "11d-velky-soubor"
# 5b2) výpadek spojení: restart Samba serveru během přehrávání → po posunu dopředu se musí znovu připojit a hrát
sudo systemctl restart smbd 2>/dev/null || { sudo pkill smbd; sleep 1; sudo smbd -D; }
note "Výpadek" "Samba server restartován během přehrávání"
sleep 3; adb shell input keyevent KEYCODE_MEDIA_FAST_FORWARD >/dev/null 2>&1
showctl "11d2"; tap "−10 s" "11d2"; sleep 12; crashcheck "po výpadku spojení"; playcheck "11e-po-vypadku"

# 5c) záložka Složky: zdroj → Filmy → Matrix → přehrát video přímo ze složky
closeplayer "11f"
# díl končí (0:45) – odpočet „Další díl za …“ může naskočit i v malém přehrávači → zrušit, ať se nespustí další díl
for i in 1 2 3 4; do
    ui "11g-odpocet-$i"
    if python3 scripts/ci_ui.py texts "shots/11g-odpocet-$i.xml" | grep -q "Další díl za"; then
        tap "Zrušit" "11g-odpocet-$i"; sleep 2; break
    fi
    [ -z "$(python3 scripts/ci_ui.py vbounds "shots/11g-odpocet-$i.xml")" ] && break
    sleep 3
done
closeplayer "11h"
home "12-knihovna" && tap "Složky" "12-knihovna" && sleep 3 && ui "12a-slozky"
tap "Test NAS" "12a-slozky" && sleep 9 && ui "12b-koren" && tap "Filmy" "12b-koren" last && sleep 6 && ui "12c-filmy"
tap "Matrix" "12c-filmy" && sleep 4 && ui "12d-matrix" && tap "The.Matrix" "12d-matrix" && sleep 12 && crashcheck "přehrávání ze složky" && playcheck "12e-slozka-prehravani"

# 6) restart aplikace (načtení uložené knihovny)
adb shell am force-stop $PKG; adb logcat -c
adb shell am start -W -n $PKG/.MainActivity
sleep 12; crashcheck "restart"; ui "12-restart"

# 12x) zobrazení knihovny a motivy (snímky do logu jako base64 – kvůli kontrole vzhledu)
logimg() {
    if command -v convert >/dev/null; then convert "shots/$1.png" -resize 360x -quality 60 "shots/$1.jpg" 2>/dev/null
        echo "IMG:$1:$(base64 -w0 "shots/$1.jpg")"
    else echo "IMG:$1:$(base64 -w0 "shots/$1.png")"; fi
}
adb shell settings put system user_rotation 0; adb shell input keyevent KEYCODE_BACK; sleep 1
adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 6
ui "14a-start"; tap "Filmy" "14a-start" && sleep 3; ui "14b-filmy"; logimg "14b-filmy"
for m in "Seznam" "Kompaktní seznam" "Malé plakáty"; do
    tap "Zobrazení" "14b-filmy" && sleep 1; ui "14m"; tap "$m" "14m" && sleep 2
    ui "14-$m"; logimg "14-$m"
    [ "$m" = "Seznam" ] && { tap "Domů" "14-$m" && sleep 2; ui "14-domu-seznam"; logimg "14-domu-seznam"; tap "Filmy" "14-domu-seznam"; sleep 2; ui "14b-filmy"; }
done
tap "Zobrazení" "14-Malé plakáty" && sleep 1; ui "14m"; tap "Velké plakáty" "14m" last && sleep 1
ui "14c"; tap "Motiv" "14c" && sleep 2; ui "14-svetly"; logimg "14-svetly"
tap "Motiv" "14-svetly" && sleep 2; ui "14-musle"; logimg "14-musle"
tap "Seriály" "14-musle" && sleep 2; waitfor "Návštěvníci" "14-musle-s" && tap "Návštěvníci" "14-musle-s"; sleep 3; ui "14-musle-detail"; logimg "14-musle-detail"
tap "Motiv" "14-musle" 2>/dev/null; adb shell input keyevent KEYCODE_BACK; sleep 1

# 13) tablet / TV naležato (jiná velikost displeje na stejném emulátoru)
adb shell input keyevent KEYCODE_HOME; sleep 1
adb shell wm size 1280x800; adb shell wm density 160
adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1; sleep 3
adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 8
crashcheck "tablet start"; ui "13a-tablet"
python3 scripts/ci_ui.py texts "shots/13a-tablet.xml" | grep -q "Domů" && note "Tablet: knihovna" "$(python3 scripts/ci_ui.py layout shots/13a-tablet.xml | cut -c1-300)" || fail "Tablet" "knihovna se nezobrazila"
tap "Filmy" "13a-tablet" && sleep 3; ui "13b-tablet-filmy"
tap "Pel" "13b-tablet-filmy" && sleep 3; ui "13c-tablet-detail"
{ tap "Pokračovat" "13c-tablet-detail" || tap "Přehrát" "13c-tablet-detail"; } && sleep 10; crashcheck "tablet přehrávání"; ui "13d-tablet-hraje"
VB=$(python3 scripts/ci_ui.py vbounds shots/13d-tablet-hraje.xml)
SZ=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); SH=${SZ#*x}
if [ -n "$VB" ]; then
    set -- $VB; VH=$(( $4 - $2 ))
    note "Tablet: video" "plocha $VB, výška $VH z $SH px ($(( 100 * VH / SH )) %)"
    [ $(( 100 * VH / SH )) -le 65 ] || fail "Tablet: video" "video zabírá $(( 100 * VH / SH )) % výšky (čekáno ≤ 65 %)"
else
    fail "Tablet: video" "plocha videa nenalezena"
fi
python3 scripts/ci_ui.py texts "shots/13d-tablet-hraje.xml" | grep -q "Pelisky" && note "Tablet: detail pod videem" "ok" || fail "Tablet: detail" "pod videem není detail"
P=$(python3 scripts/ci_img.py "shots/13d-tablet-hraje.png" top 2>/dev/null || echo 0); note "Tablet: obraz" "barevná plocha nahoře $P %"
adb shell wm size reset; adb shell wm density reset; adb shell settings put system user_rotation 0

# 14) mimo domov: Samba není vidět → požadavek na server přes (simulovaný) pCloud → stream, výpadek signálu, oznámení
adb shell am force-stop $PKG
sudo systemctl stop smbd || sudo pkill smbd; sleep 1
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
PORT=$(cat /tmp/cloud_port)
cat > /tmp/kc.xml <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="accounts">[{"id":"p1","type":"pcloud","user":"test@example.com","base":"http://10.0.2.2:$PORT"}]</string>
    <string name="secret_p1">T</string>
</map>
XML
adb shell "run-as $PKG sh -c 'cat > shared_prefs/kinosal_cloud.xml'" < /tmp/kc.xml
adb shell "run-as $PKG cat shared_prefs/kinosal.xml" | tr -d '\r' > /tmp/k.xml
python3 - <<'PY'
import re
s = open("/tmp/k.xml", encoding="utf-8").read()
s = re.sub(r'\s*<string name="sync_loc">.*?</string>', "", s, flags=re.S)
loc = '{"id":"sync","name":"pCloud","host":"cloud:p1","share":"cloud"}'.replace('"', "&quot;")
s = s.replace("</map>", '    <string name="sync_loc">%s</string>\n</map>' % loc)
open("/tmp/k.xml", "w", encoding="utf-8").write(s)
PY
adb shell "run-as $PKG sh -c 'cat > shared_prefs/kinosal.xml'" < /tmp/k.xml
adb logcat -c
adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 10; crashcheck "start mimo domov"; ui "15-start"
tap "Filmy" "15-start" && sleep 3; ui "15a"
tap "Matrix" "15a" && sleep 3; ui "15b-detail"
python3 scripts/ci_ui.py texts shots/15b-detail.xml | grep -q "Pokračovat od" && tap "Pokračovat od" "15b-detail" || tap "Přehrát" "15b-detail"; sleep 6; ui "15c-okno"; crashcheck "okno mimo domov"
note "Mimo domov: okno" "$(python3 scripts/ci_ui.py texts shots/15c-okno.xml | cut -c1-300)"
tap "Nahrát do pCloudu" "15c-okno" || fail "Mimo domov" "okno nenabízí nahrání do cloudu"
OK=0
for i in $(seq 1 20); do
    sleep 3; ui "15d-prubeh"
    python3 scripts/ci_ui.py texts "shots/15d-prubeh.xml" | grep -q "Připraveno k přehrání" && { OK=1; break; }
done
if [ "$OK" = 1 ]; then tap "▶  Přehrát" "15d-prubeh"; else fail "Mimo domov" "video se nepřipravilo: $(tail -5 /tmp/cloud.log | cut -c1-400)"; fi
sleep 22; crashcheck "přehrávání z cloudu"; playcheck "15e-z-cloudu"; imgcheck "15f-obraz-z-cloudu" top 15
# výpadek signálu 35 s a jiná síť (staré adresy videa přestanou platit)
touch /tmp/cloud_down; sleep 35; rm -f /tmp/cloud_down; sleep 25
showctl "15g-po-vypadku"; T1=$(python3 scripts/ci_ui.py texts shots/15g-po-vypadku.xml | grep -oE '[0-9]+:[0-9]{2}' | head -1)
sleep 6; showctl "15h-po-vypadku"; T2=$(python3 scripts/ci_ui.py texts shots/15h-po-vypadku.xml | grep -oE '[0-9]+:[0-9]{2}' | head -1)
python3 scripts/ci_ui.py texts shots/15h-po-vypadku.xml | grep -q "Chyba přehrávání" && fail "Výpadek signálu" "přehrávač skončil chybou"
{ [ -n "$T2" ] && [ "$T1" != "$T2" ]; } && note "Výpadek signálu" "navázalo: $T1 → $T2" || fail "Výpadek signálu" "čas neběží ($T1 → $T2)"
note "Log: cloud" "$(adb logcat -d -s KinosalVLC:I | tail -12 | cut -c1-200 | tr '\n' ' ')"
# příprava předem, aplikace na pozadí → oznámení „Připraveno“
touch /tmp/cloud_move; sleep 6      # odteď je složka v pCloudu jinde, telefon o tom neví
adb shell am force-stop $PKG; sleep 1
adb shell "run-as $PKG cat shared_prefs/kinosal.xml" | tr -d '\r' | sed 's|</map>|    <string name="away_cloud">space</string>\n</map>|' > /tmp/k.xml
adb shell "run-as $PKG sh -c 'cat > shared_prefs/kinosal.xml'" < /tmp/k.xml
adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 6; ui "16"
tap "Filmy" "16" && sleep 3; ui "16a"; tap "Pel" "16a" && sleep 3; ui "16b"
touch /tmp/cloud_wait           # server začne nahrávat, až bude aplikace na pozadí
tap "Do cloudu" "16b" && sleep 3; ui "16c"
python3 scripts/ci_ui.py texts shots/16c.xml | grep -qE "Požadavek odeslán|Server|Připraveno" && note "Výchozí cloud" "nahrává se bez potvrzení" || fail "Výchozí cloud" "$(python3 scripts/ci_ui.py texts shots/16c.xml | cut -c1-200)"
adb shell input keyevent KEYCODE_HOME; sleep 3; rm -f /tmp/cloud_wait; sleep 25
N=$(adb shell dumpsys notification --noredact | tr -d '\r')
if echo "$N" | grep -q "Připraveno. Klepnutím"; then note "Oznámení" "Připraveno – ok"; else
    fail "Oznámení" "nepřišlo; $(echo "$N" | grep -A3 "$PKG" | grep -E 'text|channel' | head -5 | tr '\n' ' ')"
    note "Log WorkManager" "$(adb logcat -d | grep -E 'WM-|AwayWorker' | tail -12 | cut -c1-200)"
fi
crashcheck "oznámení"
grep -q "databáze: .*android-" /tmp/cloud.log && note "Databáze v cloudu" "$(grep 'databáze:' /tmp/cloud.log | tail -1)" || fail "Databáze v cloudu" "telefon do ní nezapsal"
if grep -q "složka: Filmy/Kino" /tmp/cloud.log && ! grep -q "vznikla znovu" /tmp/cloud.log; then note "Přesunutá složka" "telefon ji našel"; else fail "Přesunutá složka" "$(grep složka /tmp/cloud.log | sort | uniq -c | head -3)"; fi
note "Server" "$(grep -E '^(ready|error|chyba|signál)' /tmp/cloud.log | cut -c1-220 | tail -8)"

# 17) přihlášení k OneDrivu (simulovaný Microsoft): dlouhé přihlašování v prohlížeči, aplikace minutu a půl na pozadí
adb shell am force-stop $PKG; sleep 1
adb shell "run-as $PKG cat shared_prefs/kinosal_cloud.xml" | tr -d '\r' | sed "s|</map>|    <string name=\"od_test\">http://10.0.2.2:$(cat /tmp/ms_port)</string>\n</map>|" > /tmp/kc.xml
adb shell "run-as $PKG sh -c 'cat > shared_prefs/kinosal_cloud.xml'" < /tmp/kc.xml
adb logcat -c; adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 6; ui "17"
tap "Nastavení" "17" && sleep 2; ui "17a"
SZ=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); W=${SZ%x*}; H=${SZ#*x}
for i in $(seq 1 14); do
    [ -n "$(python3 scripts/ci_ui.py find shots/17a.xml "Změnit cloud nebo složku")" ] && break
    adb shell input swipe $((W/2)) $((H*7/10)) $((W/2)) $((H*4/10)) 500; sleep 1; ui "17a"
done
tap "Změnit cloud nebo složku" "17a"; sleep 2; ui "17p"
tap "☁  pCloud" "17p"; sleep 5; ui "17s"
tap "O složku výš" "17s" && sleep 3; ui "17s"; tap "O složku výš" "17s" && sleep 3; ui "17s"
tap "📁  Databáze" "17s" && sleep 3; ui "17t"
python3 scripts/ci_ui.py texts shots/17t.xml | grep -q "uloží do: Databáze/Kinosál" || fail "Výběr složky" "$(python3 scripts/ci_ui.py texts shots/17t.xml | cut -c1-300)"
tap "Vybrat tuto složku" "17t"; sleep 8; ui "17a"
grep -q "složka teď: Databáze/Kinosál" /tmp/cloud.log && python3 scripts/ci_ui.py texts shots/17a.xml | grep -q "– Databáze/Kinosál" && note "Výběr složky v telefonu" "přesunuto, server ji našel" || fail "Výběr složky" "$(grep složka /tmp/cloud.log | tail -4) | $(python3 scripts/ci_ui.py texts shots/17a.xml | cut -c1-600)"
# totéž na OneDrive: cloud → přihlášení → složka
tap "Změnit cloud nebo složku" "17a"; sleep 2; ui "17p"; tap "☁  OneDrive" "17p"; sleep 3
URL=$(adb logcat -d -s KinosalLogin:I | grep -o 'http://10.0.2.2[^ ]*' | tail -1 | tr -d '\r')
if [ -n "$URL" ]; then
    adb shell input keyevent KEYCODE_HOME; sleep 90
    read LP ST <<< "$(python3 -c "import sys,urllib.parse as u; q=u.parse_qs(u.urlsplit(sys.argv[1]).query); print(q['redirect_uri'][0].rsplit(':',1)[1], q['state'][0])" "$URL")"
    adb forward tcp:18080 tcp:$LP
    R=$(curl -s -m 60 -G "http://127.0.0.1:18080/" --data-urlencode 'code=M.C5_BAY!*$$' --data-urlencode "state=$ST")
    echo "$R" | grep -q "Hotovo, OneDrive" && note "OneDrive: návrat z prohlížeče" "ok" || fail "OneDrive: návrat z prohlížeče" "odpověď: $(echo "$R" | cut -c1-200)"
    sleep 8
    grep -q "výměna kódu True" /tmp/cloud.log && note "OneDrive: výměna kódu na pozadí" "ok" || fail "OneDrive: výměna kódu" "$(grep microsoft /tmp/cloud.log | tail -3) $(adb logcat -d -s Kinosal:I | tail -5)"
    adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 4; ui "17b"
    tap "📁  Databáze" "17b" && sleep 3; ui "17c"; tap "Vybrat tuto složku" "17c"; sleep 10; ui "17b"
    grep "^onedrive:" /tmp/cloud.log | tail -1 | grep -q "'Databáze/Kinosál/kinosal-sync/android-.*json'" && ! grep "^onedrive:" /tmp/cloud.log | tail -1 | grep -q "AudioForge/Kinosal" && note "OneDrive: vše ve vybrané složce" "ok" || fail "OneDrive: složka" "$(grep '^onedrive:' /tmp/cloud.log | tail -1 | cut -c1-500)"
    python3 scripts/ci_ui.py texts "shots/17b.xml" | grep -q "Zkušební Uživatel) – Databáze/Kinosál" && note "OneDrive přihlášen" "ok" || fail "OneDrive přihlášen" "$(python3 scripts/ci_ui.py texts shots/17b.xml | cut -c1-500)"
else fail "OneDrive" "přihlášení se nespustilo: $(python3 scripts/ci_ui.py texts shots/17a.xml | cut -c1-400)"; fi
crashcheck "přihlášení k OneDrivu"

CR=$(adb shell run-as $PKG cat files/crash.txt 2>/dev/null)
[ -n "$CR" ] && fail "crash.txt" "$CR"
LIB=$(adb shell run-as $PKG ls -la files 2>/dev/null)
note "Soubory aplikace" "$LIB"
note "Log Kinosálu" "$(adb logcat -d -s Kinosal:I | tail -30 | tr '\n' ' ')"
[ "$FAILED" = 0 ] && note "Výsledek" "Test v emulátoru prošel bez pádu." || exit 1
