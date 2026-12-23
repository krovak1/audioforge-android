#!/usr/bin/env bash
# Nahraje AudioForge pro Android na GitHub (krovak1/audioforge-android).
#   ./"nahraj na git.sh"                – nahraje změny
#   ./"nahraj na git.sh" "popis změn"   – s vlastní zprávou commitu
#   ./"nahraj na git.sh" --vydani       – nahraje + vytvoří vydání v<verze>; GitHub Actions sestaví APK a přiloží ho
#   ./"nahraj na git.sh" --znovu        – sestaví vydání aktuální verze znovu (smaže a znovu pošle tag)
#   ./"nahraj na git.sh" --stav         – ukáže stav posledních sestavení a vydání
set -e
cd "$(dirname "$0")"
REPO="krovak1/audioforge-android"
VER=$(grep -m1 'versionName' app/build.gradle.kts | sed -E 's/.*"(.+)".*/\1/')
TAG="v$VER"
MODE="push"
MSG=""
for a in "$@"; do
    case "$a" in
        --vydani|--release) MODE="release" ;;
        --znovu|--rerun) MODE="again" ;;
        --stav|--status) MODE="status" ;;
        *) MSG="$a" ;;
    esac
done
[ -n "$MSG" ] || MSG="AudioForge Android $VER – aktualizace $(date '+%Y-%m-%d %H:%M')"

have_gh() { command -v gh >/dev/null && gh auth status >/dev/null 2>&1; }

if [ "$MODE" = "status" ]; then
    have_gh || { echo "Pro --stav je potřeba gh (gh auth login)."; exit 1; }
    echo "== Poslední sestavení =="; gh run list -R "$REPO" -L 5 || true
    echo; echo "== Vydání =="; gh release list -R "$REPO" -L 5 || true
    exit 0
fi

if ! have_gh; then
    echo "→ Přihlášení ke GitHubu (jednorázově)…"
    if command -v gh >/dev/null; then gh auth login -w -p https; else
        echo "⚠ Chybí GitHub CLI 'gh' (Fedora: sudo dnf install gh, Ubuntu: sudo apt install gh)."
        echo "  Bez gh musí repozitář $REPO už existovat a git se zeptá na heslo/token."
    fi
fi

[ -d .git ] || { git init -q; git branch -M main; }
git add -A
git commit -qm "$MSG" && echo "✓ Commit: $MSG" || echo "(žádné nové změny)"

if ! git remote get-url origin >/dev/null 2>&1; then
    if have_gh && ! gh repo view "$REPO" >/dev/null 2>&1; then
        echo "→ Zakládám repozitář $REPO"
        gh repo create "$REPO" --public --description "AudioForge pro Android – přehrávač hudby, cloudů a rádií"
    fi
    git remote add origin "https://github.com/$REPO.git"
fi
have_gh && gh auth setup-git >/dev/null 2>&1 || true

if ! git push -u origin main 2>/tmp/audioforge-push.log; then
    if grep -qiE "rejected|fetch first|non-fast-forward" /tmp/audioforge-push.log; then
        echo "→ Na GitHubu jsou novější změny – stahuji (pull --rebase)…"
        git pull --rebase origin main
        git push -u origin main
    else
        cat /tmp/audioforge-push.log; exit 1
    fi
fi

if [ "$MODE" = "again" ]; then
    echo "→ Znovu vydávám $TAG"
    have_gh && gh release delete "$TAG" -R "$REPO" -y >/dev/null 2>&1 || true
    git push origin ":refs/tags/$TAG" >/dev/null 2>&1 || true
    git tag -d "$TAG" >/dev/null 2>&1 || true
    MODE="release"
fi
if [ "$MODE" = "release" ]; then
    if git rev-parse "$TAG" >/dev/null 2>&1; then
        echo "⚠ Tag $TAG už existuje. Zvyšte versionName (a versionCode) v app/build.gradle.kts, nebo použijte --znovu."
        exit 1
    fi
    git tag -a "$TAG" -m "AudioForge Android $VER"
    git push origin "$TAG"
    echo "✓ Vydání $TAG spuštěno – APK bude za ~5–10 min na https://github.com/$REPO/releases/tag/$TAG"
    echo "  Průběh: ./\"nahraj na git.sh\" --stav  nebo  https://github.com/$REPO/actions"
else
    echo "✓ Nahráno: https://github.com/$REPO"
fi
