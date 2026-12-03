# Spooner Systems

> [!IMPORTANT]
> **This page is the only official Spooner Systems.** Copies, ports and changed
> versions from anywhere else aren't made, checked or supported by us, and you
> use them at your own risk. The app only installs updates from here.

A live cockpit dashboard for **Star Citizen**. It shows your ship, power,
flight data, contracts and your own vitals on a second screen or in a floating
window, so you can hide the in-game HUD and still see everything. Tap its
buttons to press your own keybinds in the game.

**Beta 0.1.40 - for invited testers. Please don't share the files or the link.**

Unofficial and fan-made: not affiliated with, endorsed or supported by Cloud
Imperium or Corsair (please don't ask CIG support about it). Star Citizen(R),
Squadron 42(R), RSI(R) and Cloud Imperium(R) are trademarks of Cloud Imperium
Rights LLC; the ships, their models, names and all other game content belong to
Cloud Imperium Rights LLC and Ltd. Free and never for sale: if you paid for it,
you were misled. As-is and at your own risk, and following Star Citizen's own
terms is up to you. See [LICENSE](LICENSE) for what you may and may not do with
it, what it does with the game, and exactly what leaves your PC.

---

## What you need

- Windows 10 or 11 (64-bit)
- Star Citizen
- Microsoft Edge WebView2 Runtime. It is part of Windows 11 and almost every
  Windows 10 PC already has it. If the app says it can't start its web engine,
  install the "Evergreen Standalone Installer" from
  <https://developer.microsoft.com/microsoft-edge/webview2/>.
- An internet connection (the 3D ship view loads its 3D library online).

Nothing else to install.

## Install

1. On this page, open **Releases** (right-hand side), and under the newest
   release click **Source code (zip)** (about 650 MB, mostly ship models).
2. Unzip it somewhere you can write to, for example `Documents\Spooner Systems`.
   Not inside `Program Files`.
3. Open the unzipped folder and double-click **Start Spooner Systems**.

Windows may say "Windows protected your PC" the first time, because the app is
new and not code-signed. Click **More info**, then **Run anyway**.

## First start

1. Tap the **spanner** (top right) to open Settings.
2. Under **Game Folders**, click **FIND**. If it doesn't find your game, click
   **ADD FOLDER** and pick the folder that holds `LIVE` (and `PTU`), usually
   `C:\Program Files\Roberts Space Industries\StarCitizen`.
3. If a build shows a cross next to "TELEMETRY IN USER.CFG", click
   **SWITCH ON TELEMETRY**, then restart the game. This adds the game's own
   telemetry setting to its `USER.cfg` (your old file is backed up next to it).
4. Start Star Citizen and get in a ship. The badge at the top changes from
   DEMO to **LIVE**.

Until the game is sending data, the dash runs a demo so you can look around.

## How it shows on screen

- With a 32:9 screen (like the Corsair Xeneon Edge), it fills that screen.
- Otherwise it opens as a **floating window**: drag any edge to resize it
  (16:9 up to 32:9), drag an empty part of the top bar to move it, and click
  the **pin** to keep it on top of the game.
- It has a taskbar button like any app: click it to minimise or bring it
  back, right-click it and **Close window** to quit.
- Right-click the **tray icon** (bottom right of the taskbar) to change
  **Display**, keep it on top, reload, or **Quit**. Double-click the tray icon
  to bring the window to the front.
- **Game overlay** (on-screen notifications; the app asks ON or OFF the first
  time, and tray icon > Game overlay changes it):
  invites, friend requests, join requests and beacons also show as a banner at
  the top of the game's screen while Star Citizen is in front, so you know to
  answer in the app. You can't click it and it never takes the mouse or
  keyboard from the game. It needs the game in **Borderless** (Windows lets
  nothing draw over exclusive Fullscreen), and it's hidden from OBS.

It never takes the keyboard from the game: clicking it doesn't pull the game
out of focus.

## Using it

- **Tabs**: ON FOOT, FLIGHT, GROUND, MFD, SOCIAL. **AUTO SWITCH** follows what you're doing.
  - **Right-click a tab** and pick **OPEN ... IN ITS OWN WINDOW** to have that tab
    in a window of its own (move it, resize it, pin it on top, close it with its
    X). While it's out it leaves the tab bar; closing the window puts it back.
  - Settings > **TABS** turns tabs you don't use off the bar.
- **Cockpit lock**: stops accidental clicks. To unlock with the mouse,
  **hold** the lock button for a second.
- **Buttons that press keys** (power, landing gear, lights, flight assists,
  countermeasures...): the dash presses *your* keybind for that action, and
  only while Star Citizen is the window in front.
  - Settings > **Keybinds** lists what it can press. It reads your own
    keybinds; the dash can only press keyboard keys, not stick buttons.
  - **ADD KEYBOARD KEYS FOR THE REST** gives any action without a keyboard key
    a spare one. It only changes your keybind file with the game closed, and
    backs it up first.
- **Layout**: hold a tab, tile or panel title for half a second, then drag it
  onto another to swap them. Settings > Layout puts everything back.
- **MFD tab**: pick the page for each screen from its name at the bottom.
- **Ship hologram**: by default it follows your ship, banking into turns and
  pitching with climbs. Drag it to look around. Settings > Ship Rotation has
  other options.
- **SOCIAL tab** (new, an early test): a party with your friends while you play.
  - Press **START A PARTY** for a short code, and give it to your friends. They
    tap the boxes under **HAVE A CODE?**, type it and press **JOIN**. Each
    session gets a new code, and the party ends when everyone leaves.
  - The list shows everyone in the party: online (green), away (orange: game
    shut and nobody at the app for 5 minutes) or offline (red: lost contact; out
    of the party after 2 minutes). Closing the app leaves the party. Also their
    ship, and where they are. Friends in the same place as you appear beside you as
    holograms, with their hull and shields. Tap a ship for its details.
  - The party leader can make squads: tap a name and pick a letter.
  - **Quick messages**: tap a name, then the chat icon, and pick a phrase or an
    emote (there's no typing). The whole party sees it by your name.
  - The leader can switch the party to **PRIVATE**: then only the leader can
    invite friends or send beacons for it.
  - The leader can take someone out of a squad or out of the party (squad
    leads can take people out of their own squad). Someone taken out of the
    party can't rejoin with that code: they wait for a new party.
  - Where people are needs the game to report locations (Star Citizen 5.0).
    On builds that don't, you still see ships and status, but nobody is shown
    beside you.
  - With no game running, the tab plays a made-up demo party until a real
    person joins.

## Updates

The app checks for new versions by itself. When one is out, an amber
**UPDATE AVAILABLE** line appears under the name at the top: click it (or go to
Settings > **Updates**) and press **INSTALL**. It downloads the update, installs
it and restarts. Your settings are kept.

## Good to know

- Everything runs on your PC, and the dash's own page is only served to this PC.
  What does leave it is listed in LICENSE (section 6). Once a day the app tells
  the party server it's running, with a random number it made for itself and its
  version, so we know how many people use it; **Settings > COUNT ME** turns that
  off. And while you're in a party on the SOCIAL tab, your player name, ship, hull,
  shields, flight mode, speed and the place you're in are sent to the party
  server (party.citizenspooner.com) for the others in that party. Nothing is
  kept: a party exists only while people are in it. Leave the party (or close
  the app) and sending stops.
- **Friends** (SOCIAL > FRIENDS, or the **FRIENDS** and **+** buttons at the
  bottom right of every other tab): in a party, tap someone's name and choose
  ADD FRIEND; once they accept, you see when each other is online and can
  invite each other straight to a party. Your friends list is kept on your PC,
  unless you **sign in with Twitch** (asked once at the start, or Settings >
  ACCOUNT): then it's kept with your account and comes back on another PC or
  after a reinstall.
  While the app is open and you have a friend (or are in a party), it stays
  connected to the party server so friends can see you're online and invite
  you; nothing is kept there. **APPEAR OFFLINE** in the FRIENDS panel hides
  you, **FRIEND REQUESTS** switches requests off, and an invite always asks JOIN
  or NO first (it goes after 20 seconds). A friend who's in a party shows
  **JOIN** (an open party: you go straight in) or **REQUEST** (a private party:
  its leader gets asked and lets you in or not), and the party sees who joined.
  The **+** next to FRIENDS shows your friend code, and sends a request by
  someone else's. Settings > **MOVE TO A NEW APP** links two copies of the app
  (another PC, a reinstall) so they share one friends list. Tick **ORG** next to a friend,
  then switch the panel to **ORG** to see just your org's people; only you see
  those marks.
- **Beacons** (SOCIAL > BEACON): call for **medical help**, **reinforcements**,
  **mining** help (breaking rocks) or **fuel**; swipe or tap the arrows for the
  next kind. A beacon starts a party if you're not in one. **SEND TO** picks who
  gets it: **ORG** or **FRIENDS** (the ones who've switched that kind on), or
  **ALL**: your friends, plus anyone using Spooner Systems on **your game
  server** who has switched on **ALSO FROM ANYONE ON MY SERVER**. Tapping ACCEPT
  joins your party. People already in your party get it too (if they've
  switched it on) and answer **ON MY WAY**, which tells you they're coming. It
  sends your name, where you are and your party code. Getting beacons is
  **off** until you tick each kind you want, and beacons from people who aren't
  your friends also need that extra switch. While it's on, and when you send to
  ALL, the app tells the party server which game server you're on (the id in
  the game's log, never its address).
- It reads the game's local telemetry and its `Game.log`. It only changes game
  files when you press **SWITCH ON TELEMETRY** or **ADD KEYBOARD KEYS**, and
  backs them up first.
- The game doesn't send everything: no ammo counts, and no pitch or roll. The
  hologram's movement is worked out from your heading and speed, so it's an
  impression, not an exact copy.
- Some game builds (often PTU) don't send telemetry at all. The dash then says
  so.
- The app (`bin\SpoonerSystems.exe`) is built from `src\SpoonerSystems.cs`,
  which is here for anyone to read. The build line is at the top of that file.

## Found a bug? Have an idea?

Open the **Issues** tab on this page and choose **Bug report** or
**Suggestion**. For a bug, please attach a crash report, and a screenshot if
you can:

- **Settings > SEND REPORT** sends the app's logs, your settings and your game
  handle straight to Spooner Systems, into a private place only the developer
  can see (your Windows username is taken out first). After a crash the
  app also asks, once, whether to send one. Nothing is sent unless you choose to.
- **Settings > SAVE CRASH REPORT** (or **Save a crash report** in the tray
  icon's menu, if the app won't show) puts `SpoonerSystems-report-(date and time).zip`
  on your Desktop. It holds the app's logs, any crash files, and your settings
  and window files. This one stays on your PC: you attach it yourself.
- If the app won't start at all, the same files are in the app's `data` folder.
- **Settings > SEND GAME CRASH** is for when Star Citizen itself crashes. It sends
  the game's own crash notes (its log, its build and graphics details, and the
  Easy Anti-Cheat log), with your Windows username, account number and IP
  addresses taken out. Only when you press it.

## Remove it

Close it (taskbar button > **Close window**, or tray icon > **Quit**), then delete the folder. To switch the
game's telemetry off again, use the `USER.cfg.before-spooner-...` backup in
your game folder, or delete the lines marked "Spooner Systems" from `USER.cfg`.
