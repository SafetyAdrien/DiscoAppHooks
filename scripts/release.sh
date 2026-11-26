#!/usr/bin/env bash
# Publishes a new version of DiscoAppHooks on GitHub Releases, where the app
# looks for updates (android/gradle.properties → discoapphooks.updateSource).
#
#   1. Add the new version at the top of core/data/changelog.json
#   2. Commit and push
#   3. scripts/release.sh            (or --dry-run to only build the APK + notes)
#
# The release must be signed with the same key as the installed app, or
# Android refuses the update: always publish from the same machine/keystore.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DRY=0
[ "${1:-}" = "--dry-run" ] && DRY=1

VERSION=$(python3 -c "import json;print(json.load(open('$ROOT/core/data/changelog.json'))['versions'][0]['version'])")
TITLE=$(python3 -c "import json;print(json.load(open('$ROOT/core/data/changelog.json'))['versions'][0].get('title',''))")
OUT="$ROOT/android/app/build/outputs/apk/release"
APK="$OUT/DiscoAppHooks-$VERSION.apk"
NOTES="$OUT/notes-$VERSION.md"

echo "== DiscoAppHooks $VERSION =="
if [ $DRY -eq 0 ]; then
  if gh release view "$VERSION" >/dev/null 2>&1; then
    echo "La release $VERSION existe déjà : ajoute une nouvelle version en tête de core/data/changelog.json." >&2
    exit 1
  fi
  if [ -n "$(git -C "$ROOT" status --porcelain)" ]; then
    echo "Des modifications ne sont pas commitées : commite et pousse d'abord." >&2
    exit 1
  fi
fi

# 1. Build the signed release APK (also rebuilds the Rust core)
(cd "$ROOT/android" && JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk}" ./gradlew assembleRelease --console=plain -q)
cp "$OUT/app-release.apk" "$APK"

# 2. Release notes from the changelog, in GitHub release style:
#    Quoi de neuf / Changements détaillés (Ajouts, Modifications, Fixes) /
#    Contributeurs — the same layout as the in-app "Nouveautés" sheet.
REPO=$(sed -n 's/^discoapphooks.updateSource=//p' "$ROOT/android/gradle.properties")
SHA=$(git -C "$ROOT" rev-parse HEAD 2>/dev/null || echo "")
python3 - "$ROOT/core/data/changelog.json" "$NOTES" "$REPO" "$SHA" <<'EOF2'
import json, re, sys
entry = json.load(open(sys.argv[1]))["versions"][0]
repo, sha = sys.argv[3], sys.argv[4]
authors = entry.get("authors") or [repo.split("/")[0] if "/" in repo else "DiscoAppHooks"]
by = authors[0]
user = lambda u: f"[@{u}](https://github.com/{u})"
def subject(t):
    cut = min([i for i in (t.find(c) for c in ":;.(") if i >= 0], default=-1)
    s = (t[:cut] if 12 <= cut <= 90 else t).strip().rstrip(", ")
    return s[0].lower() + s[1:] if len(s) > 1 and s[1].islower() else s
commit = f" ([{sha[:7]}](https://github.com/{repo}/commit/{sha}))" if sha and repo else ""
lines = ["## Quoi de neuf"]
lines += [f"- {c['text'].rstrip('.')}, par {user(by)}" for c in entry["changes"]]
lines += ["", "## Changements détaillés"]
for name, kinds in [("Ajouts", {"feature"}), ("Modifications", {"change", "visual", "technical"}), ("Fixes", {"fix"})]:
    items = [c for c in entry["changes"] if c["kind"] in kinds]
    if items:
        lines += [f"### {name}", *[f"- {subject(c['text'])} ({user(by)}){commit}" for c in items], ""]
lines += ["### Contributeurs"]
lines += [f'- <a href="https://github.com/{a}"><img src="https://github.com/{a}.png?size=40" width="20" height="20"></a> {a}' for a in authors]
open(sys.argv[2], "w").write("\n".join(lines) + "\n")
EOF2

echo "APK   : $APK ($(du -h "$APK" | cut -f1))"
echo "Notes : $NOTES"
[ $DRY -eq 1 ] && { echo "(dry run : rien n'a été publié)"; exit 0; }

# 3. Tag + GitHub release
git -C "$ROOT" tag -a "$VERSION" -m "DiscoAppHooks $VERSION"
git -C "$ROOT" push origin "$VERSION"
# Title like "Beta 0.1" for "beta-0.1"; betas/alphas/rc are pre-releases
# (the app reads the releases list, so pre-releases are offered too).
PRETTY=$(python3 -c "import re,sys;v=sys.argv[1];m=re.match(r'(?i)^(alpha|beta|rc)[-_.]?(.*)$',v);print(f'{m.group(1).capitalize()} {m.group(2)}' if m else v)" "$VERSION")
FLAG=--latest
echo "$VERSION" | grep -qiE 'alpha|beta|rc|pre' && FLAG=--prerelease
gh release create "$VERSION" "$APK" --title "DiscoAppHooks $PRETTY" --notes-file "$NOTES" $FLAG
echo "Publié : l'application proposera la mise à jour au prochain lancement."
