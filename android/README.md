# Replay: record your phone steps, replay them automatically

Replay is an Android app (Android 8.0+) that watches what you do while recording, like opening apps, tapping, typing, scrolling, and pressing Back or Enter. It then repeats those steps on its own whenever you tap **Run**, tap a Home screen shortcut, or set it to repeat up to 100 times.

## Install

1. Copy `Replay.apk` to your phone and open it. Allow "Install unknown apps" when Android asks.
2. Open Replay and tap **Open Accessibility settings**. Go to **Installed apps** (or **Downloaded apps**), choose **Replay**, and turn it on.
   - If the switch is greyed out (Android 13+), open **Settings > Apps > Replay**, tap the **three-dot menu**, choose **Allow restricted settings**, and try again.

## Record a task

1. Tap **Record new task**. Your phone goes to the Home screen and a red floating bar appears.
2. Do the task normally: open apps, tap, type, and scroll.
3. Use the floating bar for things Android can't detect on its own:
   - **Back**: use this instead of the back swipe gesture.
   - **Enter**: the keyboard's search/send/go key (Android 11+).
   - **Wait**: adds a 2 second pause. Tap it more than once for a longer pause.
   - **Tap**: toggles **Exact Tap Mode** (`Tap ON`). While enabled, every tap or long-press anywhere on screen records **both** the UI element underneath and the exact `(x, y)` spot and press duration, flashes a red ring to confirm, and passes the real touch straight through to the app (swipes pass through too). Tap **Tap ON** again to turn it off.
   - **Stop**: saves the task.
4. Give the task a name.

## Run a task

- Tap **Run** next to a task. A blue bar shows progress. Tap **Stop** on the bar or press **Volume Down** to stop at any time.
- Use **⋮ > Add to Home screen** to start a task with one tap.
- Use **⋮ > Repeat** to run a task several times in a row.
- Use **⋮ > View and edit steps** to remove extra steps that were recorded by mistake.

## Copy and paste

- While recording, tap **Clip** on the floating bar, then **Copy** and tap the text you want (a code, an address, a price). When the task runs, Replay copies whatever that spot shows at that moment, so changing values like one-time codes stay current.
- Tap **Clip > Paste**, then tap the text box to paste the clipboard into it. Replay pastes whatever is on the clipboard when the task runs.
- Pasting with the keyboard or the long-press menu is recorded as typing the exact words, so use **Clip > Paste** when the text should change from run to run.

## Search bars

- Search bars like the one in the Google app only open the real search screen when touched. When a task taps one, Replay checks that a text box opened and, if not, tries again in other ways, including opening Google search directly.
- If a task types into a search box but the tap that opened it was not recorded, Replay opens the search bar itself before typing.

## Back up and restore tasks

- Tap **Backup** next to "Your tasks", then **Back up all tasks to a file**. Choose where to save it, like Downloads or Google Drive.
- To get your tasks back (for example after reinstalling Replay or on a new phone), tap **Backup > Restore tasks from a file** and pick the backup. Restored tasks are added to your list, and a task that already exists is replaced by its backup copy.
- Home screen shortcuts are not part of the backup. Add them again from **⋮ > Add to Home screen**.

## How it works

- Taps are matched by the button's ID, text, description (including child icons/labels), tree path, and screen position, so Replay picks the right control even when multiple identical buttons appear on screen.
- When exact coordinates are recorded (in Exact Tap Mode), Replay preserves both the element and your exact relative spot inside it — tapping the exact pixel when the layout is unchanged, or the same relative spot on the element if it shifted slightly, and falling back to scaled screen coordinates when no UI element exists (like games, maps, or canvases).
- A brief tap ring flashes on screen when recording in Exact Tap Mode (red) and when replaying taps (blue) so you can see the exact spot being tapped.
- Taps are performed like a real finger touch (including exact long-press durations), which works even on controls that ignore Android's accessibility "click" command, like Google's search bar.
- Taps on Home screen app icons are turned into a direct **Open app** step, so it doesn't matter where the icon is. Taps on widgets, like the Google search bar, are kept as real taps on the Home screen.
- Each run starts from the Home screen, and apps are opened fresh so every run begins in the same state.

## Limits

- Password fields are never recorded. If a task needs a login, sign in once yourself and the app will usually stay signed in.
- Games, maps, and other screens drawn with custom graphics have no buttons Android can read, so Replay falls back to tapping screen positions.
- Notification shade and quick settings taps are not recorded.
- Banking and other secure apps may block accessibility tools.

## Build from source

Open this folder in Android Studio (Hedgehog or newer) and press **Run**. You can also build from the command line with `./gradlew assembleDebug`, which needs JDK 17 and the Android SDK 34.
