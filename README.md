# AudioForge pro Android

Přehrávač hudby, cloudů a internetových rádií pro Android 8 a novější. Mobilní verze [AudioForge](https://github.com/krovak1/audioforge) pro Linux a Windows.

- **Jedna knihovna** z telefonu, pCloudu, OneDrivu a jakéhokoli WebDAVu (Nextcloud, NAS). Hudba se v cloudu jen čte, aplikace si tam ukládá jen svoje společné údaje do složky Databáze/audioforge (jde vypnout).
- **Domů:** Proud, šest Daily Mixů, náhodný výběr alb, naposledy hrané a další řady, pět velikostí dlaždic. Vybírá hlavně z cloudu, zdroj jde změnit v nastavení.
- **Best of:** měsíční a roční přehled poslechu s playlistem, přes vlastní cloud společný s verzí pro počítač.
- **Společné s počítačem:** stejné Daily Mixy, playlisty a oblíbené skladby jako v AudioForge pro počítač a pokračování v hudbě tam, kde jste na druhém zařízení skončili. Stačí být na obou přihlášený ke stejnému cloudu.
- **Společné nastavení:** vzhled Domů, filtr ID3 a oblíbená rádia jsou všude stejné, ostatní nastavení se zálohuje a po čisté instalaci se samo vrátí. Hesla se neukládají.
- **Offline:** album, playlist i celou složku jde stáhnout do telefonu.
- **Widgety** 4×1 a 4×2 s přehrávačem, Proudem, Daily Mixem a dalšími obaly na jedno klepnutí. V autě hudba po připojení Bluetooth sama naváže (Nastavení → Auto).
- **Rádia** celého světa, texty z LRCLIB, prolínání skladeb, ekvalizér, šest vizualizací (sloupce, zrcadlo, osciloskop, kruh, vodopád, tunel), časovač vypnutí, šest motivů.
- Oznámení, zamykací obrazovka, sluchátka a Bluetooth. Scrobblovat umí například Pano Scrobbler.

## Instalace

Stáhněte APK z [Releases](https://github.com/krovak1/audioforge-android/releases) a povolte instalaci z neznámých zdrojů.

## Cloudy

Karta Cloud → připojte účet, otevřete složku s hudbou a klepněte na **Přidat do knihovny**. K pCloudu a OneDrivu se přihlásíte v prohlížeči, i s dvoufázovým ověřením, a heslo aplikace nevidí. Přihlášení a hesla k WebDAVu jsou uložená zašifrovaně jen v telefonu.

## Sestavení

`scripts/build-apk.sh` (Linux) nebo `scripts\build-apk.bat` (Windows). Na GitHubu se APK sestaví a vyzkouší v emulátoru při každém nahrání.

**Podpisový klíč:** Android dovolí aktualizaci jen se stejným podpisem. Bez vlastního klíče má každé sestavení jiný a starou verzi je nutné odinstalovat. Vlastní klíč:

```
keytool -genkeypair -v -keystore audioforge.jks -alias audioforge -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 audioforge.jks
```

Výstup uložte v nastavení repozitáře (Secrets → Actions) jako `KEYSTORE_BASE64`, heslo jako `KEYSTORE_PASSWORD` a `KEY_ALIAS` = `audioforge`. Soubor `.jks` si zálohujte, do repozitáře nepatří.

Licence GPL-3.0. Marek Chromý.
