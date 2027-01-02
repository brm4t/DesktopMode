#!/usr/bin/env bash
# Prepara il sorgente di un emulatore a plugin accanto al repository, dove lo cerca settings.gradle.kts:
#   tools/ci/sorgenti-emulatori.sh wiiu   ->  ../WeYou-cemu        (Cemu + patch di WeYou)
#   tools/ci/sorgenti-emulatori.sh ps2    ->  ../FunCenter2-armsx2 (ARMSX2 + dipendenze di shaderc)
# Lo usa la CI (.github/workflows/build-apk.yml). Sul PC di sviluppo le cartelle ci sono già (con la
# storia vera dei rami weyou/funcenter2): lì le patch si rigenerano con git format-patch.
# Scarica solo il commit indicato (profondità 1), così anche ARMSX2 (enorme) si prende in pochi minuti.
set -euo pipefail

MOD="$1"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
case "$MOD" in
  wiiu) DEST="$ROOT/../WeYou-cemu" ;;
  ps2) DEST="$ROOT/../FunCenter2-armsx2" ;;
  *) echo "Modulo sconosciuto: $MOD" >&2; exit 1 ;;
esac
# shellcheck disable=SC1090
source "$ROOT/$MOD/patches/sorgente.env"

# Commit preciso, senza storia (GitHub consente di chiedere un commit per hash).
fetch_commit() { # cartella indirizzo commit
  rm -rf "$1"
  git init -q "$1"
  git -C "$1" remote add origin "$2"
  git -C "$1" fetch -q --depth 1 origin "$3"
  git -C "$1" checkout -q FETCH_HEAD
}

echo "$MOD: $REPO @ $COMMIT"
fetch_commit "$DEST" "$REPO" "$COMMIT"
# Submodule (Cemu: vcpkg, Vulkan-Headers, imgui, adrenotools…) ai commit fissati dal sorgente.
git -C "$DEST" submodule update -q --init --recursive --depth 1 || git -C "$DEST" submodule update -q --init --recursive

# Patch nostre, in ordine (git am vuole un autore: quello dei commit originali resta nelle patch).
shopt -s nullglob
PATCHES=("$ROOT/$MOD/patches/"*.patch)
if [ ${#PATCHES[@]} -gt 0 ]; then
  git -C "$DEST" -c user.name=ci -c user.email=ci@localhost am -q --keep-cr "${PATCHES[@]}"
  echo "$MOD: applicate ${#PATCHES[@]} patch"
fi

if [ "$MOD" = ps2 ]; then
  TP="$DEST/platforms/android/app/src/main/cpp/3rdparty/shaderc/third_party"
  grep -v '^#' "$ROOT/ps2/patches/shaderc-deps.txt" | while read -r DIR URL SHA; do
    [ -n "${DIR:-}" ] || continue
    echo "shaderc: $DIR @ $SHA"
    fetch_commit "$TP/$DIR" "$URL" "$SHA"
  done
fi
echo "$MOD: sorgente pronto in $DEST"
