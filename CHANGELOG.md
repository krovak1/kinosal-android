# Změny

## 2.6.3
- **Jedna volba pro všechna data** (Nastavení → Data Kinosálu → Změnit cloud nebo složku): vyberete cloud, přihlásíte se a vyberete
  složku, třeba `Databáze/Kinosál`. Je v ní databáze, metadata, nastavení i videa na cestu, v kořeni nic nevzniká
- Složku jde vybrat **i na OneDrivu** (chce to jedno nové přihlášení)
- Data Kinosálu a Mimo domov jsou v nastavení nahoře, hned za zdroji

## 2.6.2
- **Výběr složky v pCloudu** klikáním (po připojení, později Nastavení → Mimo domov → Změnit složku). Přesune se i s obsahem
  a ostatní zařízení si ji najdou sama; nově se nabízí `Databáze/Kinosál`, ne složka v kořeni

## 2.6.1
- Nastavení → Mimo domov: **Výchozí cloud** (vždy se zeptat / pCloud / OneDrive / kde je víc místa). S vybraným cloudem se
  video mimo domov začne nahrávat hned po stisku Přehrát, bez potvrzování
- **Přihlášení k OneDrivu**: aplikaci během přihlašování v prohlížeči Android už neuspí ani neodpojí od sítě;
  když se přihlášení nepovede, důvod zůstane vidět v okně

## 2.6.0
- **Přehrávání mimo domov přes pCloud nebo OneDrive**: doma na wifi hraje telefon přímo ze serveru jako dosud. Když server
  není vidět (data, cizí wifi), nabídne nahrání do cloudu – počítač doma s Kinosálem 2.7 v roli **Server** video nahraje
  a telefon ho odtud přehraje jako stream, nic se nestahuje
- Průběh nahrávání v aplikaci i v oznámení, nakonec upozornění **Připraveno** (klepnutím se spustí)
- **☁ Do cloudu** v detailu: připravit film nebo díl předem na cestu; u seriálů se další díl chystá sám
- Výpadek signálu nebo přechod mezi wifi a daty: přehrávání počká a naváže od stejného místa
- Nastavení → Mimo domov: přihlášení, přehled videí v cloudu a mazání; po 14 dnech je maže server sám
- **Databáze sledování i v pCloudu nebo na OneDrivu**, takže se rozkoukané slaďuje i mimo domov

## 2.5.0
- **Společná databáze knihovny na NASu** (PC ↔ Android ↔ další zařízení), ve složce zvolené pro databázi sledování:
  - **rozpoznané filmy a seriály** včetně ručních oprav – co se rozpoznalo na jednom zařízení, druhé převezme bez hledání
  - **metadata z TMDB** (popisy, herci, díly, kolekce) a **plakáty a fotky** – stahují se jen jednou, pro všechna zařízení
  - **společné nastavení**: zdroje (Samba), TMDB klíč, jazyk, karta Domů – změna na jednom zařízení se převezme na ostatních
  - záloha ostatního nastavení (motiv, přehrávání, titulky…) zvlášť pro PC a pro Android
- **Čistá instalace**: na úvodní obrazovce „⟲ Obnovit z databáze na NASu“ → vyberete složku → převezme se vše
  (nastavení, zdroje, knihovna, metadata, obrázky, rozkoukané) bez stahování z TMDB
- Když NAS neodpovídá, na 5 minut se nepoužívá a vše jde postaru přímo z TMDB

## 2.4.2
- APK podepsané **pevným klíčem** – další verze se nainstalují přes starou bez odinstalace a ztráty nastavení
  (na 2.4.2 je potřeba přejít ještě naposledy s odinstalací)

## 2.4.1
- Databáze sledování: **při prvním spuštění se zeptá, do které složky na NASu ji ukládat** – na všech zařízeních
  vyberte stejnou (soubory jsou v její podsložce `kinosal-sync`); změna kdykoli v Nastavení → „Změnit“

## 2.4.0
- **Databáze sledování na NASu** společná pro PC i Android (a další počítače): složka `.kinosal/sync`
  na sdílení NASu, každé zařízení má svůj soubor (žádné kolize při současném zápisu)
- Sdílí se **pokračovat od** a **zhlédnuté / nezhlédnuté**; vyhrává novější změna
- Párování podle TMDB (funguje i pro jinou verzi souboru nebo jinak nastavený zdroj) a podle cesty ve sdílení
- Synchronizace při spuštění, po přehrávání, při návratu do aplikace (Android) a každé 3 minuty (PC)
- Nastavení: výběr sdílení s databází, „Sladit teď“, přehled ostatních zařízení a času jejich poslední změny
- Nahrazuje starý soubor `.kinosal-sync.json` v kořeni zdroje

## 2.3.0
- **Nastavitelná karta Domů** (jako v PC verzi): „✎ Upravit Domů“ – zapnout/vypnout řady, pořadí šipkami,
  vlastní řady podle žánru, návrat na výchozí; dlouhý stisk názvu řady → posunout / skrýt
- Nové řady: **Kolekce** (Matrix 1–3, Big Man…), Nejčastější žánry, Naposledy sledované, Nejlépe hodnocené filmy
  a seriály, Nezhlédnuté filmy, Náhodný výběr, žánry dle výběru
- Klepnutím na kolekci se ve Filmech ukážou její filmy podle roku
- Údaj o kolekci se u starších filmů jednou doplní při příští aktualizaci knihovny

## 2.2.0
- **Chytřejší rozpoznávání filmů** (stejně na PC i v Androidu):
  - ignoruje technické přípony v názvu (DVDRip, XviD, aXXo, _converted, CZ dabing, CD1…)
  - rozdělí slepená čísla („ventura1“, „bigman3“) a pozná pořadí dílu (2, II, Part 2…)
  - snese překlep nebo chybějící písmeno („ace vtura“, „Tianic“) i slepená slova („bigman“ → Big Man)
  - porovnává i se **slovenskými, anglickými a dalšími názvy** a alternativními názvy z TMDB
  - díly řad podle **kolekcí TMDB**: „Bigman 3“ = třetí film řady, „Ace Ventura 1“ = Zvířecí detektiv
- **Oprava shody platí pro celou řadu**: opravíte „Bigman 1“ a Bigman 2–6 se přiřadí samy (podle kolekce,
  nebo jako díly seriálu); ručně opravené soubory se nemění
- **Když si není jistý, nabídne nejpravděpodobnější možnosti**: u nerozpoznaných „Možná: …“ a okno **Návrhy shod**
  (zaškrtnout / vybrat jinou možnost / použít vše jedním klikem); v „Opravit shodu“ jsou nahoře ★ nejpravděpodobnější
- „Bigman/Bigman 3.avi“ ve složce se nejdřív zkusí jako seriál, a když se nenajde, jako díl filmové řady
- Návrhy shod: tlačítko „✨ Návrhy shod pro nerozpoznané“ na Domů
- Soubory, které se dřív nepodařilo rozpoznat, se při příštím skenování zkusí znovu

## 2.1.0
- **Výběr více složek najednou** při přidávání zdroje ze sítě: zaškrtněte složky (i celá sdílení, z různých úrovní)
  a „Přidat označené“ – každá složka se přidá jako samostatný zdroj, knihovna se pak aktualizuje jednou

## 2.0.1
- Zobrazení (Velké / Malé plakáty, Seznam, Kompaktní seznam) platí i na **Domů** (řady se zobrazí jako seznam
  s „Zobrazit vše“) a na stránce herce – dřív se měnily jen záložky Filmy a Seriály

## 2.0.0
- **Nový vzhled podle TV Watch 4.0**: motivy **Tmavý, Světlý, Mušle** (perleťový přechod), stejné barvy jako
  TV Watch, Stahovač, Strážce a Čistič; přepínač motivu v horní liště (ikona palety) a v Nastavení
- Horní lišta jako TV Watch: hledání se rozbalí z ikony lupy, zaoblené řádky a karty
- **Zobrazení knihovny**: Velké plakáty, Malé plakáty, **Seznam** (malý plakát, rok, hodnocení, délka, žánry,
  průběh) a **Kompaktní seznam** (jen text) – ikona v horní liště, Řazení a filtry nebo Nastavení

## 1.7.0
- **Tablet a Android TV**: bez otevřeného detailu je knihovna přes celou šířku (víc plakátů vedle sebe);
  po výběru filmu knihovna vlevo a vpravo video s detailem. Video nahoře zabere nejvýš ~58 % výšky,
  takže pod ním zůstane místo na informace (dřív mohlo zabrat celou obrazovku)
- Telefon naležato: video nahoře nejvýš 60 % výšky, pod ním informace
- Větší plakáty na TV a tabletu, zvýraznění vybraného prvku dálkovým ovladačem (seznamy, díly, složky, herci)
- Dálkový ovladač: po skrytí ovládání se šipky vrátí na video (←/→ přetáčení, OK pauza)

## 1.6.2
- Oprava černého obrazu po posunu, přepnutí na celou obrazovku, PiP a návratu do aplikace:
  hardwarové dekódování bez přímého vykreslování (jako „Akcelerace dekódování“ v aplikaci VLC), video stopa
  se při změně plochy odpojí a znovu připojí, obraz kreslí TextureView
- Možnosti přehrávání → Obraz: Hardwarové / Softwarové dekódování (pro zařízení, kde obraz zlobí)

## 1.6.1
- Video vyplní celé okno nahoře (VLC dřív drželo malý obraz uprostřed); okno má tvar videa, širokoúhlý film = bez černých pruhů
- Možnosti přehrávání → Obraz: Celé video / Vyplnit plochu (ořízne okraje, hodí se na celé obrazovce)

## 1.6.0
- **Společný průběh s PC verzí**: rozkoukané a zhlédnuté se sdílí přes soubor `.kinosal-sync.json` na serveru
  (Nastavení → Společný průběh s PC verzí, tlačítko Sladit teď)
- **Stažení do telefonu** (film v detailu, díl v nabídce po podržení) – přehraje se bez sítě, přerušené stahování pokračuje
- **Gesta v přehrávači**: dvojklepnutí vlevo/vpravo −10/+10 s, uprostřed pauza; na celé obrazovce tažením jas (vlevo) a hlasitost (vpravo)
- **Možnosti přehrávání**: rychlost 0,5–2×, časovač vypnutí (15/30/60 min, po dílu), posun titulků a zvuku, Chromecast
- **Další díl s odpočtem** (Přehrát hned / Zrušit), délka v Nastavení
- **Cache**: plakáty až 500 MB na disku (knihovna hned i bez sítě), Složky se otevřou okamžitě z posledního výpisu
- Nastavitelná vyrovnávací paměť přehrávače (1–10 s)
- **Probuzení NAS** (Wake-on-LAN) – MAC adresa u zdroje

## 1.5.0
- **Nový přehrávač: jádro VLC** (místo ExoPlayeru) – přehraje téměř všechny formáty (DTS, TrueHD, AVI,
  starší kodeky), stylované titulky ASS/SSA, české titulky ve Windows-1250
- Video se otevírá přímo přes smb:// (vlastní Samba klient VLC); když to nejde (přihlášení, starší server,
  výpadek), přehraje se automaticky přes vnitřní server Kinosálu se znovupřipojením
- APK i pro konkrétní procesor: arm64-v8a (většina telefonů, menší) a armeabi-v7a (starší zařízení, TV boxy)






## 1.4.1
- Oprava „Broken pipe“ (ERROR_CODE_IO_UNSPECIFIED): když server zavře nečinné spojení nebo telefon změní
  síť / usne, aplikace zahodí celé spojení a připojí se znovu (dřív smbj vracel pořád totéž mrtvé spojení)
- Výpadek spojení uprostřed přehrávání: automatické znovupřipojení a pokračování od stejného místa
- Výpis složek (sken, záložka Složky) se po výpadku také znovu připojí

## 1.4.0
- Nová záložka **Složky**: procházení sdílených složek na Samba serverech (zdroje → složky → videa)
  s velikostí a průběhem sledování; klepnutím na video se přehraje přímo, i když ještě není v knihovně;
  Zpět vrací o složku výš

## 1.3.0
- Přehrávání velkých souborů přes Wi-Fi: čtení ze Samby dopředu v několika blocích souběžně (dřív se video
  „pořád načítalo“), velikost bloku podle serveru, vyrovnávací paměť až 2 minuty
- Při načítání se na videu ukáže diagnostika: staženo, rychlost, formát videa a zvuku, chyba Samby
- Rozpoznání seriálů: soubory ve složkách „Seriály / Series / TV / Pořady / Večerníčky…“ a ve složkách
  s 3+ očíslovanými videi jsou díly (dřív např. „Návštěvníci/03 - …“ jako film); název seriálu ze složky
  (s diakritikou); „Řada 3“ apod. bez ohledu na velikost písmen; existující knihovna se při skenu přeřadí
- Název dílu z názvu souboru („03 - Pohádka o dvanácti měsíčkách“), když ho TMDB nemá
- Filtr: nově „Rozpoznané“ a „Nerozpoznané“
- Menší vyhledávací pole

## 1.2.1
- Přehrávání: když server zamítne dotaz na velikost souboru, vezme se z knihovny (dřív „Source error“);
  při zamítnutém GENERIC_READ se zkusí jen čtení dat
- Externí titulky, které se nepodaří načíst, už neshodí video – pustí se bez nich
- Chyba přehrávání ukáže celou příčinu, tlačítka „Zkusit znovu“ a „Kopírovat“
- Test v emulátoru: SMB3, MP4 s indexem na konci, názvy s diakritikou/čárkou/#, ověření, že video opravdu hraje

## 1.2.0
- **Oprava pádu při každém spuštění, jakmile byl nastavený Samba zdroj** („Cannot modify a state object in
  a read-only snapshot“ – ViewModel vznikal uvnitř snímku jen pro čtení a hned spouštěl sken)
- Hlášení průběhu skenu omezené (tisíce složek už nezahltí hlavní vlákno)
- Přehrávač nahoře přes celou šířku (jako TV Watch), pod ním detail filmu / díly seriálu / knihovna;
  na tabletu a TV vpravo nahoře nad detailem; celá obrazovka tlačítkem
- Oprava pádu při spuštění s velkou knihovnou: knihovna se ukládá po řádcích (library.jsonl) místo
  jednoho obřího JSON (OutOfMemoryError), starý soubor se převede, poškozený odloží; víc paměti (largeHeap)
- Nouzový režim po pádu: ukáže text chyby (Kopírovat / Sdílet), nespouští sken ani hledání;
  „Vymazat knihovnu“
- Všechny úlohy na pozadí (sken, hledání v síti, Samba, přehrávání) zachytí i Error – aplikaci neshodí
- Automatický test v emulátoru na GitHubu (Samba server, sken, detail, přehrávání, otočení, restart)

## 1.1.0
- Oprava: zavření okna PiP už nenechá zvuk hrát na pozadí (pauza + uložení pozice)
- Oprava: přetáčení hned po spuštění videa skočilo na začátek (neznámá délka)
- Oprava: cesty se speciálními znaky (#, %, +, ?, čárky, apostrofy, diakritika) – vlastní kódování adres
- Rychlost: sken velkých knihoven (19 500+ souborů) už není kvadratický; seznamy se počítají na pozadí
- Spolehlivost: knihovna se ukládá atomicky se zálohou, poškozený soubor se obnoví ze zálohy
- Uvolnění přehrávače při zániku obrazovky, barva stavového řádku podle zvoleného motivu
- Novinky: aktualizace knihovny tažením dolů, sekce „O aplikaci“ s upozorněním TMDB

## 1.0.1
- Automatické hledání Samba serverů v síti: mDNS (_smb._tcp), NetBIOS (UDP 137) a sken podsítě (TCP 445)
- Přihlášení k serveru (jméno/heslo nebo host, zapamatování), výpis sdílení, prohlížeč složek
- „Vyhledat v síti“ v dialogu zdroje i v nastavení, na prázdné obrazovce Domů karty nalezených serverů
- Přepínač „Hledat servery automaticky při spuštění“
- Při spuštění tichá oprava změněné IP uloženého serveru (podle jména z mDNS/NetBIOS)

## 1.0.0
- První verze pro Android: knihovna ze Samby, metadata z TMDB, přehrávač Media3, mini přehrávač, PiP,
  stránka herce, řazení a filtry, ruční úpravy metadat, tmavý a světlý režim, Android TV
