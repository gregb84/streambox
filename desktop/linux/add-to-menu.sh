#!/bin/sh
# Adds @NAME@ to the applications menu of the person who runs it. Run it again if you move this folder.
here=$(dirname "$(readlink -f "$0")")
menu="${XDG_DATA_HOME:-$HOME/.local/share}/applications"
mkdir -p "$menu"
cat > "$menu/@ID@.desktop" <<END
[Desktop Entry]
Type=Application
Name=@NAME@
Exec="$here/streambox"
Icon=$here/icon.png
Categories=AudioVideo;Player;
StartupWMClass=com-streambox-player-MainKt
Terminal=false
END
echo "@NAME@ is now in your applications menu."