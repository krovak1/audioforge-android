# Android – vydávání z main

Otevři **Actions → Vydat Android → Run workflow**, ponech větev main a vyber cíl.
Bez čísla verze se zvýší poslední číslo verze posledního stabilního vydání s APK.
Pro další nasazení nejdřív přenes změny aplikace do main.

| Cíl | Výsledek |
| --- | --- |
| github | Veřejné APK a SHA256SUMS.txt po ověření certifikátu a spuštění na emulátoru Androidu 16 |
| internal, alpha, production | Nejprve příslušný kanál Play, potom veřejný GitHub. I internal publikuje APK veřejně. |
| otisk | Název balíčku a SHA-256 v souhrnu běhu |
| dukaz | Podepsaný doklad pro Google. Vlož jen registrační text od Googlu. Stáhni artefakt vysledek a APK nahraj v konzoli. |

## Jednorázově

V [Play Console](https://play.google.com/console/) ověř identitu a registraci názvu balíčku a všech používaných podpisů. Při prvním nastavení Play App Signing použij vlastní klíč odpovídající GitHubu, pokud chceš vzájemně aktualizovatelné instalace. Zkontroluj otisk certifikátu pro podepisování aplikace, samotný nahrávací certifikát nestačí. Neposílej soukromý klíč do chatu ani gitu.

Založ aplikaci a dokonči první ruční nahrání podepsaného AAB (artefakt vysledek po github), údaje obchodu, soukromí, hodnocení, testování a oprávnění k produkci podle Play Console. Povol Google Play Android Developer API, přidej účet služby k této aplikaci s oprávněním pro zvolený kanál a nastav jeho JSON jako Actions secret PLAY_SERVICE_ACCOUNT. Pro první pokus použij internal. Metadata obchodu se automaticky nepřepisují.

Pokud Play odmítne verzi, GitHub se v kombinovaném režimu nevydá. Po úspěchu Play a chybě GitHubu opakuj jen chybnou úlohu, zkontroluj obsazené značky a versionCode. Starší postupy pro jiné platformy nepoužívej pro nové Android verze. 
