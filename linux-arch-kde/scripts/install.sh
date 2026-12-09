#!/usr/bin/env bash
#
# Installs Agenda as a KDE Plasma 6 widget for the current user.
#
#   ./scripts/install.sh                     build + install (app, helpers, plasmoid, KWin script,
#                                            notification server)
#   ./scripts/install.sh uninstall           remove everything that was installed
#   ./scripts/install.sh --no-notify-server  keep the Plasma notification server (and the shim)
#   ./scripts/install.sh --no-notify-send    keep the system notify-send even without the server
#
# The uninstall always removes the shim and the server, regardless of the flags.
#
# Layout after installing:
#   ~/.local/opt/agenda                    app image (bundled JRE)
#   ~/.local/bin/agenda-toggle             show/hide helper used by the plasmoid
#   ~/.local/bin/agenda-toast              raise a toast from any program
#   ~/.local/bin/atena-notifyd             session notification server (toast instead of Plasma)
#   ~/.local/bin/atena-notify              dnd / history / status of the server
#   ~/.local/bin/notify-send               shim, only when the server is not installed
#   ~/.config/systemd/user/atena-notify.service
#   ~/.local/share/applications/agenda.desktop
#   ~/.local/share/icons/hicolor/256x256/apps/agenda.png
#   ~/.local/share/plasma/plasmoids/org.agenda.widget
#   ~/.local/share/kwin/scripts/agenda-widget
#
set -euo pipefail

APP_ID="agenda"
PLASMOID_ID="org.agenda.widget"
KWIN_SCRIPT_ID="agenda-widget"

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DATA_HOME="${XDG_DATA_HOME:-$HOME/.local/share}"
OPT_DIR="$HOME/.local/opt/$APP_ID"
DESKTOP_DIR="$DATA_HOME/applications"
ICON_DIR="$DATA_HOME/icons/hicolor/256x256/apps"
PLASMOID_DIR="$DATA_HOME/plasma/plasmoids/$PLASMOID_ID"
KWIN_SCRIPT_DIR="$DATA_HOME/kwin/scripts/$KWIN_SCRIPT_ID"
BIN_DIR="$HOME/.local/bin"
CONFIG_DIR="${XDG_CONFIG_HOME:-$HOME/.config}/agenda"
AUTOSTART_DIR="${XDG_CONFIG_HOME:-$HOME/.config}/autostart"
AUTOSTART_FILE="$AUTOSTART_DIR/$APP_ID.desktop"
NOTIFY_UNIT_DIR="${XDG_CONFIG_HOME:-$HOME/.config}/systemd/user"
NOTIFY_UNIT="$NOTIFY_UNIT_DIR/atena-notify.service"

mode="install"
notify_shim=1
notify_server=1
for arg in "$@"; do
    case "$arg" in
        uninstall) mode="uninstall" ;;
        --no-notify-send) notify_shim=0 ;;
        --no-notify-server)
            notify_server=0
            notify_shim=1
            ;;
        -h | --help)
            sed -n '3,23p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
            exit 0
            ;;
        *)
            echo "error: opção desconhecida: $arg" >&2
            echo "       uso: ./scripts/install.sh [uninstall] [--no-notify-server] [--no-notify-send]" >&2
            exit 2
            ;;
    esac
done

# Everything here belongs to the user: under sudo, HOME becomes /root and the
# plasmoid is installed where the running Plasma shell never looks.
if [[ -n "${SUDO_USER:-}" || "$(id -u)" -eq 0 && "$HOME" == "/root" ]]; then
    echo "error: não rode este script com sudo." >&2
    echo "       ele instala em \$HOME/.local (app, lançador e widget do Plasma)." >&2
    echo "       rode: cd agenda/linux-arch-kde && ./scripts/install.sh" >&2
    exit 1
fi

# notify-send is how scripts of the whole session notify. With Agenda running,
# the call becomes the same toast the app uses; in every other case the real
# binary handles it (see scripts/notify-send-shim). This is the only part of
# the install that touches a name shared with the system, so it can be skipped
# with --no-notify-send.
install_notify_shim() {
    if [[ "$notify_shim" -eq 0 ]]; then
        echo "==> Keeping the system notify-send (--no-notify-send)"
        remove_notify_shim
        return
    fi
    if [[ ! -x /usr/bin/notify-send && ! -x /bin/notify-send ]]; then
        echo "==> notify-send not found; skipping the shim"
        remove_notify_shim
        return
    fi
    echo "==> Installing the notify-send shim to $BIN_DIR/notify-send"
    mkdir -p "$BIN_DIR"
    install -m 755 "$PROJECT_DIR/scripts/notify-send-shim" "$BIN_DIR/notify-send"

    # The shim only exists for whoever resolves notify-send through this
    # directory: a terminal has it in PATH, plasmoids and menu-launched apps
    # do not. That is configured once by the monorepo installer.
    local session_path="" pid=""
    pid="$(pgrep -x plasmashell 2>/dev/null | head -n 1)"
    if [[ -n "$pid" && -r "/proc/$pid/environ" ]]; then
        session_path="$(tr '\0' '\n' < "/proc/$pid/environ" \
            | sed -n 's/^PATH=//p' | head -n 1)"
    elif command -v systemctl >/dev/null 2>&1; then
        session_path="$(systemctl --user show-environment 2>/dev/null \
            | sed -n 's/^PATH=//p' | head -n 1)"
    fi
    if [[ -n "$pid" && ":$session_path:" != *":$BIN_DIR:"* ]]; then
        echo "    aviso: $BIN_DIR não está no PATH da sessão gráfica" >&2
        echo "           plasmoids e apps abertos pelo menu ainda vão para a notificação do sistema." >&2
        echo "           rode scripts/install-kde-arch.sh e reinicie o plasmashell." >&2
    fi
}

remove_notify_shim() {
    # Only ours: another program could own that name, and its file has no marker.
    if [[ -f "$BIN_DIR/notify-send" ]] \
        && grep -q "AGENDA_NOTIFY_SEND_SHIM_MARKER" "$BIN_DIR/notify-send" 2>/dev/null; then
        rm -f "$BIN_DIR/notify-send"
    fi
}

# ---- notification server -------------------------------------------------
#
# `atena-notifyd` answers on org.freedesktop.Notifications, the name
# plasmashell also wants, and draws every notification as the same toast.
# Apps that talk to the bus directly (Electron/Cursor, Chromium/Logseq, the
# @Search launcher) never call notify-send, so the shim cannot reach them;
# this is the only way to put them on the toast too.
#
# The name is queued, never stolen: plasmashell keeps answering until it is
# restarted, and as soon as it releases the name the queue hands it to us. The
# other way around, if this server dies, the bus gives the name back to
# plasmashell (which stays queued), so notifications keep working.

notify_owner_pid() {
    command -v busctl >/dev/null 2>&1 || return 1
    busctl --user call org.freedesktop.DBus /org/freedesktop/DBus \
        org.freedesktop.DBus GetConnectionUnixProcessID \
        s org.freedesktop.Notifications 2>/dev/null | awk '{print $2}'
}

# The kernel calls the process `python3` (the shebang interpreter), so the
# name has to come from systemd, not from pgrep.
notify_server_pid() {
    systemctl --user show -p MainPID --value atena-notify.service 2>/dev/null \
        | awk '$1 + 0 > 0 { print $1 }'
}

install_notify_server() {
    if [[ "$notify_server" -eq 0 ]]; then
        echo "==> Keeping the Plasma notification server (--no-notify-server)"
        remove_notify_server
        return 1
    fi
    if ! command -v python3 >/dev/null 2>&1 \
        || ! python3 -c 'import dbus, gi' >/dev/null 2>&1; then
        echo "==> python-dbus/python-gobject ausente; mantendo o servidor do Plasma" >&2
        return 1
    fi
    if ! command -v systemctl >/dev/null 2>&1 \
        || ! systemctl --user show-environment >/dev/null 2>&1; then
        echo "==> systemd --user ausente; mantendo o servidor do Plasma" >&2
        return 1
    fi

    echo "==> Installing the notification server (toast for every app)"
    mkdir -p "$BIN_DIR" "$NOTIFY_UNIT_DIR"
    install -m 755 "$PROJECT_DIR/notifyd/atena-notifyd" "$BIN_DIR/atena-notifyd"
    install -m 755 "$PROJECT_DIR/notifyd/atena-notify" "$BIN_DIR/atena-notify"

    # With the server installed the shim is not only unnecessary, it is
    # harmful: a call through it becomes a script toast, skipping the history
    # and Do Not Disturb of the server.
    remove_notify_shim

    cat >"$NOTIFY_UNIT" <<EOF
[Unit]
Description=Atena notification server (toast instead of the Plasma popups)
Documentation=file://$PROJECT_DIR/README.md
Before=plasma-plasmashell.service
After=dbus.socket
PartOf=graphical-session.target

[Service]
Type=simple
ExecStart=$BIN_DIR/atena-notifyd
Restart=always
RestartSec=2
Slice=session.slice

[Install]
WantedBy=plasma-core.target
EOF

    systemctl --user daemon-reload
    systemctl --user enable atena-notify.service >/dev/null 2>&1 || true
    systemctl --user restart atena-notify.service || {
        echo "    aviso: não consegui iniciar o atena-notify.service" >&2
        return 1
    }

    sleep 1
    local owner ours
    owner="$(notify_owner_pid || true)"
    ours="$(notify_server_pid || true)"
    if [[ -z "$ours" ]]; then
        echo "    aviso: o servidor não subiu; o Plasma continua atendendo" >&2
        return 1
    fi
    if [[ "$owner" != "$ours" ]]; then
        echo "    entregando o nome org.freedesktop.Notifications (reinicia o plasmashell)"
        if ! systemctl --user restart plasma-plasmashell 2>/dev/null; then
            echo "    aviso: reinicie a sessão para o toast assumir as notificações" >&2
            return 1
        fi
        sleep 2
        owner="$(notify_owner_pid || true)"
    fi
    if [[ "$owner" == "$ours" ]]; then
        echo "    servidor ativo (pid $ours): todo app que usa D-Bus cai no toast"
    else
        echo "    aviso: o nome ainda está com o pid ${owner:-?}; reinicie a sessão" >&2
    fi
}

remove_notify_server() {
    if [[ -f "$NOTIFY_UNIT" ]]; then
        systemctl --user disable --now atena-notify.service >/dev/null 2>&1 || true
        rm -f "$NOTIFY_UNIT"
        systemctl --user daemon-reload >/dev/null 2>&1 || true
    fi
    rm -f "$BIN_DIR/atena-notifyd" "$BIN_DIR/atena-notify"

    # plasmashell stays queued for the name and takes it over as soon as we
    # stop; it only needs a nudge when it was not running/queued.
    local owner plasmashell_pid
    owner="$(notify_owner_pid || true)"
    plasmashell_pid="$(pgrep -x plasmashell 2>/dev/null | head -n 1 || true)"
    if [[ -n "$plasmashell_pid" && "$owner" != "$plasmashell_pid" ]]; then
        systemctl --user restart plasma-plasmashell >/dev/null 2>&1 || true
    fi
}

uninstall() {
    echo "==> Removing Agenda"
    if command -v kpackagetool6 >/dev/null 2>&1; then
        kpackagetool6 --type Plasma/Applet --remove "$PLASMOID_ID" >/dev/null 2>&1 || true
    fi
    rm -rf "$OPT_DIR" "$PLASMOID_DIR" "$KWIN_SCRIPT_DIR"
    rm -f "$BIN_DIR/agenda-toggle" "$BIN_DIR/agenda-toast" "$DESKTOP_DIR/agenda.desktop" "$ICON_DIR/agenda.png"
    remove_notify_shim
    remove_notify_server
    rm -f "$AUTOSTART_FILE"

    if command -v kwriteconfig6 >/dev/null 2>&1; then
        kwriteconfig6 --file kwinrc --group Plugins --key "${KWIN_SCRIPT_ID}Enabled" false
        if command -v qdbus6 >/dev/null 2>&1; then
            qdbus6 org.kde.KWin /KWin reconfigure >/dev/null 2>&1 || true
        fi
    fi

    if command -v update-desktop-database >/dev/null 2>&1; then
        update-desktop-database "$DESKTOP_DIR" >/dev/null 2>&1 || true
    fi

    # User data is kept on purpose: the local database and the sync settings
    # survive a reinstall. Remove them by hand to start over.
    echo "Kept your data: $DATA_HOME/$APP_ID and $CONFIG_DIR"
    echo "Done."
}

install_icon() {
    mkdir -p "$ICON_DIR"
    cp -f "$PROJECT_DIR/app/src/main/resources/icons/agenda.png" "$ICON_DIR/$APP_ID.png"
    if command -v gtk-update-icon-cache >/dev/null 2>&1; then
        gtk-update-icon-cache -f -t "$DATA_HOME/icons/hicolor" >/dev/null 2>&1 || true
    fi
}

install_app() {
    echo "==> Building app image (createDistributable)"
    (cd "$PROJECT_DIR" && ./gradlew :app:createDistributable --console=plain)

    local built="$PROJECT_DIR/app/build/compose/binaries/main/app/$APP_ID"
    if [[ ! -x "$built/bin/$APP_ID" ]]; then
        echo "error: launcher not found at $built/bin/$APP_ID" >&2
        exit 1
    fi

    echo "==> Installing app to $OPT_DIR"
    rm -rf "$OPT_DIR"
    mkdir -p "$OPT_DIR"
    cp -r "$built/." "$OPT_DIR/"
}

install_launcher() {
    echo "==> Installing helpers to $BIN_DIR"
    mkdir -p "$BIN_DIR"
    install -m 755 "$PROJECT_DIR/scripts/agenda-toggle" "$BIN_DIR/agenda-toggle"
    install -m 755 "$PROJECT_DIR/scripts/agenda-toast" "$BIN_DIR/agenda-toast"

    echo "==> Registering desktop entry"
    mkdir -p "$DESKTOP_DIR"
    cat > "$DESKTOP_DIR/$APP_ID.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=Agenda
GenericName=Calendar
Comment=Calendar widget for your desktop
Exec=$BIN_DIR/agenda-toggle
Icon=$APP_ID
Terminal=false
Categories=Office;Calendar;
Keywords=agenda;calendar;calendario;eventos;
StartupNotify=false
StartupWMClass=agenda
# Global shortcut registered by KGlobalAccel (System Settings -> Shortcuts).
X-KDE-Shortcuts=Meta+C
EOF

    if command -v update-desktop-database >/dev/null 2>&1; then
        update-desktop-database "$DESKTOP_DIR" >/dev/null 2>&1 || true
    fi
}

# Starts the app hidden when the session begins. The window is never shown, but
# the process is warm and the notification thread is alive, so the morning
# digest and the reminders do not depend on the widget being on a panel.
install_autostart() {
    echo "==> Registering login autostart"
    mkdir -p "$AUTOSTART_DIR"
    cat > "$AUTOSTART_FILE" <<EOF
[Desktop Entry]
Type=Application
Name=Agenda
Comment=Calendário em segundo plano: notificações dos eventos do dia
Exec=$BIN_DIR/agenda-toggle prewarm
Icon=$APP_ID
Terminal=false
NoDisplay=true
Hidden=false
X-GNOME-Autostart-enabled=true
X-KDE-autostart-phase=2
EOF
}

lint_plasmoid() {    local lint="/usr/lib/qt6/bin/qmllint"
    if [[ ! -x "$lint" ]]; then
        lint="$(command -v qmllint || true)"
    fi
    # Only Qt 6 qmllint understands this QML; skip when it is not available.
    local version=""
    if [[ -n "$lint" ]]; then
        version="$("$lint" --version 2>/dev/null || true)"
    fi
    if [[ -z "$lint" ]] || [[ "$version" != qmllint\ 6* ]]; then
        return 0
    fi

    local imports=()
    [[ -d /usr/lib/qt6/qml ]] && imports=(-I /usr/lib/qt6/qml)
    if ! "$lint" "${imports[@]}" "$PROJECT_DIR/kde/agenda-widget/contents/ui/main.qml"; then
        echo "error: QML inválido em kde/agenda-widget/contents/ui/main.qml" >&2
        exit 1
    fi
}

install_plasmoid() {
    echo "==> Installing Plasma widget to $PLASMOID_DIR"

    # Catch QML type errors (e.g. Plasma 5 types removed in Plasma 6) before
    # installing, otherwise the panel only shows an "error loading" popup.
    lint_plasmoid

    # kpackagetool6 registers the package with Plasma; a plain `cp` leaves the
    # widget invisible in "Add Widgets" until the shell is restarted.
    if command -v kpackagetool6 >/dev/null 2>&1; then
        if [[ -d "$PLASMOID_DIR" ]]; then
            kpackagetool6 --type Plasma/Applet --upgrade "$PROJECT_DIR/kde/agenda-widget"
        else
            kpackagetool6 --type Plasma/Applet --install "$PROJECT_DIR/kde/agenda-widget"
        fi
    else
        echo "    (kpackagetool6 not found; copying manually)"
        rm -rf "$PLASMOID_DIR"
        mkdir -p "$PLASMOID_DIR"
        cp -r "$PROJECT_DIR/kde/agenda-widget/." "$PLASMOID_DIR/"
    fi
}

# A running KWin keeps the previous JS in memory when the file is only
# replaced: toggling the plugin off/on is what forces a fresh load. Without
# that, an upgrade would only take effect at the next login.
enable_kwin_script() {
    if ! command -v kwriteconfig6 >/dev/null 2>&1; then
        echo "    (kwriteconfig6 not found; enable \"$KWIN_SCRIPT_ID\" in System Settings -> KWin Scripts)"
        return 0
    fi
    if command -v qdbus6 >/dev/null 2>&1; then
        kwriteconfig6 --file kwinrc --group Plugins --key "${KWIN_SCRIPT_ID}Enabled" false
        qdbus6 org.kde.KWin /KWin reconfigure >/dev/null 2>&1 || true
    fi
    kwriteconfig6 --file kwinrc --group Plugins --key "${KWIN_SCRIPT_ID}Enabled" true
    if command -v qdbus6 >/dev/null 2>&1; then
        qdbus6 org.kde.KWin /KWin reconfigure >/dev/null 2>&1 || true
    fi
}

# The KWin script is what makes the window behave like a widget instead of an
# app: without it, Ctrl+Tab/Alt+Tab list it and the panel's window list shows
# it too.
install_kwin_script() {
    echo "==> Installing KWin script (widget-like window: no taskbar, no CTRL+TAB)"
    rm -rf "$KWIN_SCRIPT_DIR"
    mkdir -p "$KWIN_SCRIPT_DIR"
    cp -r "$PROJECT_DIR/kde/kwin-script/." "$KWIN_SCRIPT_DIR/"
    enable_kwin_script
}

# The image was just replaced under any running instance, so stop it and start
# the new one hidden: the process is warm and the first click only shows the
# window (~50 ms), instead of paying the JVM/Compose cold start (~2 s).
restart_app() {
    pkill -f "$OPT_DIR/bin/$APP_ID" >/dev/null 2>&1 || true
    # TERM alone can hang in a stalled Compose shutdown hook; do not wait forever.
    for _ in 1 2 3 4 5 6; do
        pgrep -f "$OPT_DIR/bin/$APP_ID" >/dev/null 2>&1 || break
        sleep 0.5
    done
    pkill -9 -f "$OPT_DIR/bin/$APP_ID" >/dev/null 2>&1 || true
    if [[ -x "$BIN_DIR/agenda-toggle" ]]; then
        echo "==> Starting Agenda in the background (warm, no window)"
        "$BIN_DIR/agenda-toggle" prewarm || true
    fi
}

if [[ "$mode" == "uninstall" ]]; then
    uninstall
    exit 0
fi

install_app
install_icon
install_launcher
# The server, when it can be installed, makes the shim unnecessary; the shim
# stays as the fallback for a machine without python-dbus or systemd --user.
if ! install_notify_server; then
    install_notify_shim
fi
install_plasmoid
install_autostart
install_kwin_script

# Leftovers from previous layouts: the IPC directory used to be the runtime
# dir itself, and the published path may point to the old one. This runs
# before the app starts, so the directory it publishes right after is kept.
rm -f "$CONFIG_DIR/ipc-dir"
if [[ -n "${XDG_RUNTIME_DIR:-}" ]]; then
    rm -f "$XDG_RUNTIME_DIR/agenda.lock" "$XDG_RUNTIME_DIR/agenda.status.json" \
        "$XDG_RUNTIME_DIR/agenda.toggle" 2>/dev/null || true
    rm -f "$XDG_RUNTIME_DIR/agenda/"*.toggle "$XDG_RUNTIME_DIR/agenda/"*.sync \
        "$XDG_RUNTIME_DIR/agenda/"*.anchor 2>/dev/null || true
fi

restart_app

cat <<EOF

==> Installed.

Add the widget to a panel:
  right click the panel -> "Add Widgets..." -> search for "Agenda"

If the widget does not show up in that list, reload the shell:
  systemctl --user restart plasma-plasmashell

Day to day:
  panel card    shows the time/date and opens the Agenda window
  Super+C       same, from anywhere in the session
  launcher      same, via $BIN_DIR/agenda-toggle
  toast         any program: $BIN_DIR/agenda-toast "Título" "Corpo" [--urgent]
  notificações  servidor: $BIN_DIR/atena-notify status | dnd on|off|toggle | history
  janela        fora de Ctrl+Tab, da barra de tarefas e do paginador
  sync          Settings -> Sincronização inside the app
  notify        Settings -> Notificações inside the app (resumo e lembretes)
  autostart     $AUTOSTART_FILE (starts hidden at login)

EOF
