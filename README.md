# Kinosál pro Android

Přehrávač filmů a seriálů ze **Samba serveru** ve stylu **Infuse** – Android verze desktopového
[Kinosálu](https://github.com/krovak1/kinosal). Design vychází z [TV Watch](https://github.com/krovak1/tvwatch-android).

**Kotlin + Jetpack Compose + Media3 (ExoPlayer) + smbj + TMDB** · Android 8+ (telefon, tablet, Android TV)

## Funkce
- **Samba zdroje** (SMB2/3): přidat / upravit / odebrat / otestovat, lze vložit `smb://server/sdileni/slozka`
- **Automatické hledání serverů v síti** – bez psaní IP: najde Samba servery přes mDNS (`_smb._tcp`),
  NetBIOS (UDP 137) a sken podsítě (TCP 445, max 254 adres, ~8 s). Pak přihlášení (jméno/heslo nebo host,
  lze zapamatovat) → výpis sdílení (jcifs-ng, bez `IPC$`/`ADMIN$`/`C$`) → výběr složky → zdroj je hotový.
  Na prázdné obrazovce Domů se hledá samo a nalezené servery se ukážou jako karty „Přidat“. Když router
  serveru přidělí novou IP, Kinosál ji při spuštění podle jména serveru tiše opraví.
- **Knihovna**: sám rozpozná filmy a seriály z názvů souborů (S01E02, 1x02, složky „Season 01“, rok, tagy kvality)
- **TMDB**: plakáty, pozadí, popisy, herci, režie, žánry, hodnocení, názvy a náhledy dílů (cs-CZ, záloha en-US).
  Funguje klíč v3 (API Key) i v4 (Read Access Token)
- **Domů**: Pokračovat ve sledování, Další díly, Nově přidané filmy/seriály, Nerozpoznané
- **Filmy / Seriály**: mřížka plakátů, **řazení** (A–Z / Z–A česky, rok obě směry, hodnocení, délka, naposledy
  přidané, naposledy sledované), **filtry** (Nezhlédnuté, Rozkoukané, Zhlédnuté, žánr), hledání
- **Detail filmu**: pozadí, plakát, Přehrát / Pokračovat / Od začátku, Zhlédnuto, verze souboru, herci
- **Detail seriálu**: řady (záložky), díly s náhledem a průběhem; dlouhý stisk dílu → zhlédnuto, upravit díl,
  **Celý seriál → upravit metadata / opravit shodu**, přesunout díl do jiného seriálu
- **Stránka herce / režiséra**: fotka, životopis, všechny tituly z knihovny, další tvorba z TMDB
- **Opravit shodu** a **ruční úpravy metadat** s „Najít v databázi“ – úpravy přežijí nové stažení,
  u seriálu platí pro všechny díly; sken nikdy nepřepíše ruční opravu
- **Přehrávač**: celá obrazovka na šířku, posuvník, −10 s / +30 s, další díl, výběr zvuku a titulků
  (i externí `.srt/.ass/.vtt` ze stejné složky), ukládání pozice, zhlédnuto od 92 %, automaticky další díl
- **Mini přehrávač**: Zpět zmenší video do pravého dolního rohu, hraje dál, ✕ zavře, ⤢ zvětší
- **Obraz v obraze (PiP)**: tlačítko v přehrávači i v mini přehrávači, automaticky při odchodu z aplikace
  během přehrávání (Android 12+ plynule, 8–11 při stisku Domů), poměr stran podle videa, v okně PiP tlačítka
  −10 s / přehrát–pauza / +30 s; zavření okna PiP = pauza a uložení pozice, rozbalení = velký přehrávač
- **Tmavý i světlý režim** (Podle systému / Tmavý / Světlý), **Android TV** (ovladač, banner v launcheru)

## Sestavení
**Linux (Fedora / Ubuntu):**
```bash
scripts/build-apk.sh            # → dist/Kinosal-1.0.0-debug.apk
scripts/build-apk.sh release    # → dist/Kinosal-1.0.0.apk
```
Skript si sám stáhne JDK 21 (do `~/.local/jdk-21`) a Android SDK (~1 GB do `~/Android/Sdk`), potřebuje jen
`curl` a `unzip`. První sestavení trvá několik minut. **Windows:** `scripts\build-apk.bat`.
Případně otevřete složku v Android Studiu.

Instalace: zkopírujte APK do telefonu (povolte instalaci z neznámých zdrojů) nebo `adb install -r dist/…apk`.

> Dekodér zvuku AC3/DTS je z `org.jellyfin.media3:media3-ffmpeg-decoder`. Kdyby ho Gradle nemohl stáhnout,
> stačí v `app/build.gradle.kts` ten řádek smazat (aplikace pak přehraje jen zvuk, který umí telefon sám).

## Vydání na GitHubu
1. Zvýšit `versionName` a `versionCode` v `app/build.gradle.kts`
2. `./"nahraj na git.sh" --vydani` – nahraje kód a vytvoří tag; GitHub Actions sestaví APK a přiloží ho k vydání
3. `./"nahraj na git.sh" --stav` – průběh sestavení, `--znovu` – sestavit vydání téže verze znovu

Release APK je zatím podepsané debug klíčem (pro obchod/F-Droid je potřeba vlastní klíč).

## První spuštění
1. Na obrazovce Domů se samy objeví **servery v síti** → *Přidat* → přihlášení → sdílení → složka.
   (Nebo ⚙ → *Vyhledat v síti*, případně *Přidat ručně*: server, sdílení, složka, uživatel, heslo.)
2. ⚙ → **TMDB** – vložte klíč (zdarma: themoviedb.org → Nastavení → API) → *Uložit*
3. Knihovna se načte sama (nebo ⟳)

**Oprávnění:** internet, stav sítě a Wi-Fi a multicast (mDNS). Na **Androidu 16+** může systém při hledání
serverů požádat o povolení přístupu k **místní síti** (zařízení v okolí) – povolte ho, jinak hledání nic nenajde
(ruční zadání IP funguje vždy). Telefon musí být ve stejné síti jako server.

Pozn.: kód vznikl bez možnosti sestavení v prostředí autora – při chybě kompilace pošlete výpis.

## Licence
GPL-2.0-or-later. Data o filmech poskytuje TMDB – tento produkt používá TMDB API, ale není jím podporován.
