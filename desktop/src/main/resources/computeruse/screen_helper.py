# Reads and operates the windows of other programs for Alal's "computer use", through the
# desktop's accessibility service (AT-SPI), the one screen readers use. It knows nothing
# about Alal: it reads one JSON request per line on standard input and writes one JSON
# answer per line. It takes no screenshot, opens no file and no connection, and writes
# nothing anywhere else. The text of password fields is never read.
import json
import sys

import gi

gi.require_version("Atspi", "2.0")
from gi.repository import Atspi, GLib  # noqa: E402

try:
    gi.require_version("Gdk", "3.0")
    gi.require_version("Wnck", "3.0")
    gi.require_version("GdkX11", "3.0")
    from gi.repository import Gdk, GdkX11, Wnck  # noqa: E402

    Gdk.init([])
    WINDOWS = Gdk.Display.get_default() is not None and isinstance(Gdk.Display.get_default(), GdkX11.X11Display)
except Exception:  # no X11, or the libraries are missing
    WINDOWS = False

MAX_VISITED = 4000
MAX_NODES = 160
MAX_DEPTH = 40
LABEL = 120

R = Atspi.Role


def roles(names):
    """The roles this version of the accessibility library knows, of [names]."""
    return {getattr(R, n) for n in names.split() if hasattr(R, n)}


TEXT_ROLES = roles(
    "LABEL HEADING PARAGRAPH STATIC TEXT LIST_ITEM TABLE_CELL MENU_ITEM LINK STATUS_BAR ALERT NOTIFICATION TREE_ITEM PAGE_TAB ENTRY DOCUMENT_TEXT TERMINAL TITLE_BAR INFO_BAR"
)
SCROLL_ROLES = roles(
    "SCROLL_PANE DOCUMENT_WEB DOCUMENT_FRAME LIST TREE TREE_TABLE TABLE VIEWPORT"
)
CHECK_ROLES = roles(
    "CHECK_BOX RADIO_BUTTON TOGGLE_BUTTON CHECK_MENU_ITEM RADIO_MENU_ITEM SWITCH"
)
CLICK_NAMES = ("click", "press", "activate", "jump", "toggle", "open", "select")

nodes = {}  # number given to Alal -> accessible object, for the last window read


def wnck_screen():
    screen = Wnck.Screen.get_default()
    # This helper has no event loop of its own: let the news of opened and closed windows in first.
    context = GLib.MainContext.default()
    for _ in range(200):
        if not context.iteration(False):
            break
    screen.force_update()
    return screen


clock_window = None


def server_time():
    """The display's own clock, which the window manager wants with a request to come forward."""
    global clock_window
    try:
        if clock_window is None:
            # A window of one's own is needed to ask; it is never shown.
            attr = Gdk.WindowAttr()
            attr.window_type = Gdk.WindowType.TOPLEVEL
            attr.wclass = Gdk.WindowWindowClass.INPUT_ONLY
            attr.event_mask = Gdk.EventMask.PROPERTY_CHANGE_MASK
            attr.width = 1
            attr.height = 1
            clock_window = Gdk.Window.new(None, attr, 0)
        return GdkX11.x11_get_server_time(clock_window)
    except Exception:
        return 0


def front():
    """The window in front: process id, window class names and title."""
    if WINDOWS:
        win = wnck_screen().get_active_window()
        if win is not None and win.get_window_type() in (Wnck.WindowType.NORMAL, Wnck.WindowType.DIALOG, Wnck.WindowType.UTILITY):
            return {"pid": win.get_pid(), "wm": [win.get_class_group_name() or "", win.get_class_instance_name() or ""], "title": win.get_name() or ""}
    found = active_frame(None)
    if found is None:
        return None
    app, frame = found
    return {"pid": app.get_process_id(), "wm": [app.get_name() or ""], "title": frame.get_name() or ""}


def app_windows(pid):
    desktop = Atspi.get_desktop(0)
    for i in range(desktop.get_child_count()):
        try:
            app = desktop.get_child_at_index(i)
            if app is None or (pid is not None and app.get_process_id() != pid):
                continue
            for j in range(app.get_child_count()):
                win = app.get_child_at_index(j)
                if win is not None:
                    yield app, win
        except Exception:
            continue


def active_frame(pid, title=None):
    """The window of [pid] that is in front (any program's when pid is None)."""
    first = None
    titled = None
    for app, win in app_windows(pid):
        try:
            states = win.get_state_set()
            if states.contains(Atspi.StateType.ACTIVE):
                return app, win
            if pid is not None and states.contains(Atspi.StateType.SHOWING):
                first = first or (app, win)
                if title and win.get_name() == title:
                    titled = titled or (app, win)
        except Exception:
            continue
    return titled or first


def text_of(obj):
    try:
        text = obj.get_text_iface()
        if text is not None:
            return Atspi.Text.get_text(text, 0, min(Atspi.Text.get_character_count(text), LABEL))
    except Exception:
        pass
    return ""


def bounds(obj):
    try:
        box = obj.get_extents(Atspi.CoordType.SCREEN)
        return [box.x, box.y, box.width, box.height]
    except Exception:
        return None


def describe(obj):
    """One line for Alal, or None when the thing is of no use to it."""
    role = obj.get_role()
    states = obj.get_state_set()
    if not states.contains(Atspi.StateType.SHOWING):
        return None
    password = role == R.PASSWORD_TEXT
    editable = states.contains(Atspi.StateType.EDITABLE) or password
    actions = 0
    try:
        actions = obj.get_n_actions() if obj.get_action_iface() is not None else 0
    except Exception:
        pass
    scrollable = role in SCROLL_ROLES
    if not (actions or editable or scrollable or role in TEXT_ROLES):
        return None
    label = "" if password else (obj.get_name() or "")
    if not label and not password:
        label = text_of(obj) or (obj.get_description() or "")
    label = " ".join(label.split())[:LABEL]
    if not label and not (editable or scrollable or actions):
        return None
    if not label and actions and not editable and not scrollable and role in (R.PANEL, R.FILLER, R.SECTION, R.UNKNOWN):
        return None
    box = bounds(obj)
    if box is None or box[2] <= 0 or box[3] <= 0:
        return None
    checked = None
    if role in CHECK_ROLES:
        checked = states.contains(Atspi.StateType.CHECKED) or states.contains(Atspi.StateType.PRESSED)
    return {
        "role": obj.get_role_name() or "item", "label": label, "editable": editable, "password": password,
        "scrollable": scrollable, "checked": checked, "enabled": states.contains(Atspi.StateType.ENABLED) or states.contains(Atspi.StateType.SENSITIVE),
        "clickable": bool(actions),
    }


def snapshot(pid, title):
    found = active_frame(pid, title)
    if found is None:
        return None
    _, frame = found
    nodes.clear()
    out = []
    visited = 0
    stack = [(frame, 0, None)]
    while stack and visited < MAX_VISITED and len(out) < MAX_NODES:
        obj, depth, inside = stack.pop()
        visited += 1
        try:
            line = describe(obj)
            if line is not None and depth > 0:
                plain = not (line["clickable"] or line["editable"])
                # A button's own caption says nothing the button did not, and clicking it does nothing.
                caption = not line["editable"] and inside is not None and line["label"] == inside
                # A bare container with no name: nothing to read and nothing to press.
                bare = plain and not line["label"]
                if not (caption or bare):
                    number = len(out) + 1
                    line["id"] = number
                    nodes[number] = obj
                    out.append(line)
                    if line["clickable"] and line["label"]:
                        inside = line["label"]
            if depth < MAX_DEPTH and obj.get_state_set().contains(Atspi.StateType.SHOWING):
                count = min(obj.get_child_count(), 400)
                for i in range(count - 1, -1, -1):
                    child = obj.get_child_at_index(i)
                    if child is not None:
                        stack.append((child, depth + 1, inside))
        except Exception:
            continue
    return {"title": frame.get_name() or "", "nodes": out, "more": bool(stack)}


def centre(obj):
    box = bounds(obj)
    if box is None or box[2] <= 0 or box[3] <= 0:
        return None
    return box[0] + box[2] // 2, box[1] + box[3] // 2


def click(number):
    obj = nodes.get(number)
    if obj is None:
        return False
    try:
        action = obj.get_action_iface()
        if action is not None and obj.get_n_actions() > 0:
            names = [(obj.get_action_name(i) or "").lower() for i in range(obj.get_n_actions())]
            pick = next((i for want in CLICK_NAMES for i, name in enumerate(names) if want in name), 0)
            if obj.do_action(pick):
                return True
    except Exception:
        pass
    at = centre(obj)
    if at is None:
        return False
    return bool(Atspi.generate_mouse_event(at[0], at[1], "b1c"))


def key(sym, how=Atspi.KeySynthType.SYM):
    return bool(Atspi.generate_keyboard_event(sym, None, how))


def keys(names):
    """Presses the last key of [names] with the ones before it held down."""
    syms = [Gdk.keyval_from_name(name) for name in names] if WINDOWS else []
    if not syms or any(s in (0, 0xFFFFFF) for s in syms):
        return False
    for held in syms[:-1]:
        key(held, Atspi.KeySynthType.PRESS)
    try:
        return key(syms[-1])
    finally:
        for held in reversed(syms[:-1]):
            key(held, Atspi.KeySynthType.RELEASE)


def set_text(number, text):
    obj = nodes.get(number)
    if obj is None or obj.get_role() == R.PASSWORD_TEXT:
        return False
    try:
        if obj.get_editable_text_iface() is not None and obj.set_text_contents(text):
            return True
    except Exception:
        pass
    # Programs that do not let text be set: click into the field, select what is there, type.
    try:
        obj.grab_focus()
    except Exception:
        pass
    at = centre(obj)
    if at is None or not Atspi.generate_mouse_event(at[0], at[1], "b1c"):
        return False
    keys(["Control_L", "a"])
    if text == "":
        return keys(["BackSpace"])
    return bool(Atspi.generate_keyboard_event(0, text, Atspi.KeySynthType.STRING))


def scroll(number, down, window_box):
    obj = nodes.get(number) if number is not None else None
    at = centre(obj) if obj is not None else None
    if at is None and window_box:
        at = (window_box[0] + window_box[2] // 2, window_box[1] + window_box[3] // 2)
    if at is None:
        return False
    button = "b5c" if down else "b4c"
    done = False
    for _ in range(4):
        done = bool(Atspi.generate_mouse_event(at[0], at[1], button)) or done
    return done


def window_box(pid, title):
    found = active_frame(pid, title)
    return bounds(found[1]) if found else None


def activate(pid):
    """Brings a window of [pid] to the front. True when it is there."""
    if not WINDOWS:
        return False
    for win in wnck_screen().get_windows():
        if win.get_pid() == pid and win.get_window_type() in (Wnck.WindowType.NORMAL, Wnck.WindowType.DIALOG):
            win.activate(server_time())
            Gdk.Display.get_default().flush()
            return True
    return False


def windows():
    """Every ordinary window: process id and class names. Used to find a program that is already open."""
    if not WINDOWS:
        return []
    return [
        {"pid": w.get_pid(), "wm": [w.get_class_group_name() or "", w.get_class_instance_name() or ""]}
        for w in wnck_screen().get_windows() if w.get_window_type() == Wnck.WindowType.NORMAL
    ]


def pointer():
    if not WINDOWS:
        return None
    try:
        _, x, y = Gdk.Display.get_default().get_default_seat().get_pointer().get_position()
        return [x, y]
    except Exception:
        return None


def handle(req):
    what = req.get("do")
    if what == "hello":
        return {"ok": True, "windows": WINDOWS}
    if what == "front":
        return {"ok": True, "front": front()}
    if what == "windows":
        return {"ok": True, "windows": windows()}
    if what == "snapshot":
        snap = snapshot(req["pid"], req.get("title"))
        return {"ok": snap is not None, "snapshot": snap}
    if what == "click":
        return {"ok": click(req["id"])}
    if what == "text":
        return {"ok": set_text(req["id"], req["text"])}
    if what == "scroll":
        return {"ok": scroll(req.get("id"), bool(req["down"]), window_box(req["pid"], req.get("title")))}
    if what == "keys":
        return {"ok": keys(req["keys"])}
    if what == "activate":
        return {"ok": activate(req["pid"])}
    if what == "pointer":
        return {"ok": True, "at": pointer()}
    return {"ok": False, "error": "unknown request"}


def main():
    Atspi.init()
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            answer = handle(json.loads(line))
        except Exception as e:  # the kind of failure only; never what was on the screen
            answer = {"ok": False, "error": type(e).__name__}
        sys.stdout.write(json.dumps(answer) + "\n")
        sys.stdout.flush()


if __name__ == "__main__":
    main()
