@NAME@ for Linux (64-bit PC, such as Ubuntu)

1. Install VLC, which plays the video. In a terminal:
       sudo apt install vlc
   The VLC from Ubuntu's App Center is a snap, which other programs can't use, so install it with the line above.
2. Open this folder in a terminal and run:
       ./streambox
3. To add it to the applications menu, run:
       ./add-to-menu.sh

It always fills the whole screen. Press Esc on the main screen, or move the mouse to the top, to close or minimise it.

To update, close it and replace this folder. To remove it, delete this folder and
~/.local/share/applications/@ID@.desktop

Logins and favourites are kept in "~/.local/share/@DATA@". Passwords there are encrypted, but the key is beside them in a
file only your own user can read, so don't share that folder.

StreamBox uses VLC and vlcj, which are under the GPL and LGPL. Java's licences are in jre/legal.