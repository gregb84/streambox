#!/bin/bash
# Builds StreamBox for Macs with an M1 or later. Run it on such a Mac, with JDK 17:
#   PANEL_URL=https://example.com/panel bash build-mac.sh
# It makes desktop/build/mac/StreamBox.dmg. With "test" after build-mac.sh it only runs the tests.
set -euo pipefail
cd "$(dirname "$0")"
[[ "$(uname -m)" == arm64 ]] || { echo "This needs a Mac with an M1 or later."; exit 1; }
[[ "${1:-}" == test || "${PANEL_URL:-}" =~ ^https?://[^/[:space:]]+ ]] || { echo "Set PANEL_URL to the panel's address, starting with https://"; exit 1; }
out="$PWD/desktop/build/mac"; vlc="$PWD/desktop/bundle/macos-arm64/vlc"
rm -rf "$out"; mkdir -p "$out"

echo "== VLC"
version=3.0.24; sum=64a89d93cdd30b0e97131743e246373db82d6826ea882d265d46d74b136da2b7
if [[ ! -f "$vlc/lib/libvlc.dylib" ]]; then
    curl -fsSL --retry 3 -o "$out/vlc.dmg" "https://get.videolan.org/vlc/$version/macosx/vlc-$version-arm64.dmg"
    echo "$sum  $out/vlc.dmg" | shasum -a 256 -c -
    hdiutil attach -quiet -nobrowse -readonly -mountpoint "$out/disk" "$out/vlc.dmg"
    from="$out/disk/VLC.app/Contents/MacOS"
    mkdir -p "$vlc/lib"
    # One file of each and no links, because a second copy of VLC's core in the same program would crash it.
    cp -L "$from/lib/libvlc.dylib" "$vlc/lib/libvlc.dylib"
    core="$(otool -D "$from/lib/libvlccore.dylib" | tail -1)"
    cp -L "$from/lib/libvlccore.dylib" "$vlc/lib/$(basename "$core")"
    cp -RL "$from/plugins" "$vlc/plugins"
    hdiutil detach -quiet "$out/disk"; rm "$out/vlc.dmg"
    cp LICENSE "$vlc/COPYING.txt" 2>/dev/null || true
fi
ls "$vlc/lib"; otool -L "$vlc/lib/libvlc.dylib"

if [[ "${1:-}" == test ]]; then sh ./gradlew -p desktop test --console=plain; exit; fi

echo "== Icon"
icons="$out/icon.iconset"; mkdir -p "$icons"
for n in 16 32 128 256 512; do
    sips -z $n $n desktop/src/main/resources/icon.png --out "$icons/icon_${n}x${n}.png" >/dev/null
    sips -z $((n * 2)) $((n * 2)) desktop/src/main/resources/icon.png --out "$icons/icon_${n}x${n}@2x.png" >/dev/null
done
iconutil -c icns "$icons" -o desktop/build/icon.icns

echo "== Program"
sh ./gradlew -p desktop createDistributable --console=plain
app="desktop/build/compose/binaries/main/app/StreamBox.app"

echo "== Signing, without an Apple account"
codesign --force --deep --sign - "$app"
codesign --verify --deep --strict "$app"

echo "== Does it open?"
data="$(mktemp -d)"
STREAMBOX_DATA="$data" STREAMBOX_PANEL=http://localhost:1 "$app/Contents/MacOS/StreamBox" >"$out/run.txt" 2>&1 &
pid=$!
sleep 15
kill -0 $pid || { echo "StreamBox closed by itself:"; cat "$out/run.txt"; exit 1; }
screencapture -x "$out/screen.png" || true
[[ ! -f "$data/crash.txt" ]] || { cat "$data/crash.txt"; exit 1; }
kill $pid; rm -rf "$data"

echo "== Disk image"
mkdir "$out/image"
ditto "$app" "$out/image/StreamBox.app"
ln -s /Applications "$out/image/Applications"
cat >"$out/image/Read me first.txt" <<'END'
1. Drag StreamBox onto the Applications folder beside it.
2. Open StreamBox from Applications. The Mac says it can't check it. Click Done.
3. Open System Settings, Privacy & Security, scroll down to the message about StreamBox and click Open Anyway.
   This is only needed the first time.
END
hdiutil create -quiet -volname StreamBox -srcfolder "$out/image" -format UDZO "$out/StreamBox.dmg"
ls -lh "$out/StreamBox.dmg"
