# Replay: record your phone steps, replay them automatically

Replay is an Android app (Android 8.0+) that watches what you do while recording, like opening apps, tapping, typing, scrolling, and pressing Back or Enter. It then repeats those steps on its own whenever you tap **Run**, tap a Home screen shortcut, or set it to repeat up to 100 times.

## Install

1. Copy `Replay.apk` to your phone and open it. Allow "Install unknown apps" when Android asks.
2. Open Replay and tap **Open Accessibility settings**. Go to **Installed apps** (or **Downloaded apps**), choose **Replay**, and turn it on.
   - If the switch is greyed out (Android 13+), open **Settings > Apps > Replay**, tap the **three-dot menu**, choose **Allow restricted settings**, and try again.

## Record a task

1. Tap **Record new task** (starts from the Home screen, or stays on your current screen automatically if a pop-up window is already open or Replay itself is in a pop-up window) — or tap **Record on current screen (keep pop-ups)** to start right on top of your already-open main screen and pop-up window.
2. Do the task normally: open apps, tap, type, scroll, and manage pop-up windows and the main screen together. The step count on the bar goes up with each step.
3. Use the floating bar for things Android can't detect on its own:
   - **Back**: use this instead of the back swipe gesture.
   - **Enter**: the keyboard's search/send/go key (Android 11+).
   - **Wait**: adds a 2 second pause. Tap it more than once for a longer pause.
   - **Tap** (on by default, shown in blue): every tap, long-press, and pop-up window move/resize drag is caught where you touch it, recording **both** the UI element underneath and the exact `(x, y)` spot inside its window (pop-up or main screen), flashes a red ring to confirm, and passes the touch on. Moving or scaling a pop-up window bigger or smaller is recorded as a drag step and replayed accurately on Realme UI (Flexible Windows), Motorola (Freeform), and Samsung One UI (Pop-up view). Even if you turn **Tap** off temporarily to live-drag a pop-up smoothly under your finger, Replay still detects and records the resulting pop-up move or resize automatically.
   - **More**: opens **Copy**, **Paste**, **Recents** (helpful for opening an app in Pop-up view / Floating window), and **Home**.
   - **Stop**: saves the task.
4. Give the task a name.

## Pop-up windows, main screen & scaling (Realme, Motorola, Samsung)

- **Works across OEM pop-up window modes:** supports Realme UI / ColorOS Flexible Windows (including scaled floating windows), Motorola Freeform / Sidebar windows, and Samsung One UI Pop-up view. Replay itself is also fully resizeable so you can run Replay in a pop-up window too.
- **Pop-up + main screen together:** while recording and playing, you can freely switch between tapping, typing, copying, and scrolling inside a pop-up window and on the main screen behind it. Replay tracks each step's window (`[pop-up]` in the step editor) and avoids accidentally relaunching or resetting already-open windows.
- **Scaling big or small & moving pop-ups:** dragging a pop-up window's top handle or resize corners to move it or scale it bigger/smaller is recorded (e.g., **Move pop-up**, **Resize pop-up (bigger)**, **Resize pop-up (smaller)**, **Maximize pop-up**, **Minimize pop-up**). During playback, Replay anchors the grab point to the pop-up's live handle/corner, replays the smooth drag, and maps every subsequent tap, scroll, and swipe inside the pop-up proportionally to its current size and position — including correcting OEM virtual-coordinate scaling quirks on ColorOS/Realme UI and One UI.
- **Pop-up window buttons & sidebars:** taps on pop-up controls (top pill handle, Maximize, Minimize, Close) as well as Smart Sidebar, Edge Panel, Moto Sidebar, and Recents are recorded and replayed.
- **Start mode (`⋮ > Start`):** choose **Auto** (goes Home for classic tasks, keeps open windows for pop-up tasks), **Keep open windows** (never presses Home between rounds so your pop-up + main screen stay open), or **Home screen**.

## Run a task

- Tap **Run** next to a task. A blue bar shows progress. Tap **Stop** on the bar or press **Volume Down** to stop at any time.
- Use **⋮ > Add to Home screen** to start a task with one tap.
- Use **⋮ > Repeat** to run a task several times in a row.
- Replay waits between steps as long as you did while recording (since Replay 1.15), even for minutes, so a step that has to wait for something to finish still gets that time. Typing and scrolling to find something don't count as waiting. A long wait counts down on the blue bar, like **Step 3/10  Wait 1:45**.
- Use **⋮ > Speed** to run steps faster: 1x (as recorded) up to 6x, or **Maximum**. Waits get shorter with the speed: a 1 minute wait takes 30 seconds at 2x and 10 seconds at 6x. While a task runs, tap the speed button (like **2x**) on the blue bar to switch to the next speed, even in the middle of a wait; the task keeps it for next time. Pauses added with the **Wait** button stay as long as you set them, at any speed. They count toward the real wait instead of adding to it. If steps start getting missed, an app is slower to load than the chosen speed, so pick a lower one.
- Use **⋮ > Edit recording** to fix a task (see below). A step shown as **Tap (spot not recorded, record again)** was saved without anything to find it by (usually because **Tap** was off), so Replay skips it and says so. Record the task again to fix it.
- The version you have installed is shown under the title on Replay's main screen.

## Edit a recording

Open **⋮ > Edit recording** on a task. Each step shows the pause before it.

- **Delete a step:** tap the bin icon. Tap **Undo** if it was the wrong one.
- **Change a pause:** tap **Pause ...** above a step (or a Wait step) and enter the seconds.
- **Trim idle time:** shortens every pause longer than the limit you choose (0.5s to 5s). Wait steps you added on purpose are kept.
- **Reorder:** **⋮ > Move up / Move down** on a step.
- **Add steps:** tap **Record more** to add at the end, or **⋮ > Record new steps before/after this** on any step. Replay first plays the task up to that point so your phone is on the right screen, then starts recording. Tap **Stop** and the new steps are placed there.
- Tap **Save** to keep your changes. Going back asks whether to save or discard them.

Every step keeps its own pause, so removing, adding or shortening one never changes the timing of the others, and the task plays like any other.

## Copy and paste

- While recording, tap **Clip** on the floating bar, then **Copy** and tap the text you want (a code, an address, a price). When the task runs, Replay copies whatever that spot shows at that moment, so changing values like one-time codes stay current.
- Tap **Clip > Paste**, then tap the text box to paste the clipboard into it. Replay pastes whatever is on the clipboard when the task runs.
- Pasting the normal way works too (since Replay 1.14): the clipboard chip on the keyboard's suggestion strip, the keyboard's clipboard panel, or **Paste** in the long-press menu. Replay notices that you pasted what was copied and saves it as **Paste clipboard** (or **Type "... [clipboard] ..."** when you typed around it). When the task runs, Replay pastes what it copied in that run, not the words you pasted while recording.
- Replay knows what's on the clipboard from **Clip > Copy**, from **Copy**/**Cut** in a long-press menu, and from an app's own copy buttons (like **Copy code**). After such a button, Android 12 and later may show "Replay pasted from your clipboard": that's Replay checking what was copied so it can tell a paste apart from typing.
- When Replay has to fall back on the clipboard to type into a stubborn text box, it puts back what the task copied right after, so a later paste still gets the copied text.

## Search bars

- Search bars like the one in the Google app only open the real search screen when touched. When a task taps one, Replay checks that the search screen actually opened (the keyboard came up or a new text box appeared) and, if not, opens Google search directly or tries other ways to tap.
- If a task types into a search box but the tap that opened it was not recorded, Replay opens the search bar itself before typing.

## Links and in-app browsers

- Tapping a link on a web page (like a Google search result) records where the link leads, shown as **Tap ... (link to site.com)**. When the task runs, Replay taps the result that leads to that same site, even if other results show similar words or sit in a different order. If that result isn't on the page at all, Replay opens the address directly.

- When an app opens a web page in its built-in browser (like Google search results opening a site), Replay records it as **Open link** with the page address. When the task runs, it opens that address directly instead of the browser's start page.
- Only the address shown in the browser's address bar is saved. Some in-app browsers show just the site name, so a deep page may open at the site's home page.

## Back up and restore tasks

- Tap **Backup** next to "Your tasks", then **Back up all tasks to a file**. Choose where to save it, like Downloads or Google Drive.
- To get your tasks back (for example after reinstalling Replay or on a new phone), tap **Backup > Restore tasks from a file** and pick the backup. Restored tasks are added to your list, and a task that already exists is replaced by its backup copy.
- Home screen shortcuts are not part of the backup. Add them again from **⋮ > Add to Home screen**.

## How it works

- Taps are matched by the button's ID, text, description (including child icons/labels), tree path, link destination, and screen position, so Replay picks the right control even when multiple identical buttons appear on screen.
- When exact coordinates are recorded, Replay preserves both the element and your exact relative spot inside it — tapping the exact pixel when the layout is unchanged, or the same relative spot on the element if it shifted slightly, and falling back to scaled screen coordinates when no UI element exists (like games, maps, or canvases).
- Before each tap, Replay waits until the element stops moving (a screen sliding in, a list loading) and checks that nothing is drawn over that spot, like a bottom bar, a floating button, the keyboard, or a dialog. If something is, it taps a free part of the element or brings it into view instead of pressing what's on top.
- Taps recorded only by position are repeated at that exact pixel, never moved to the center of a nearby button.
- **Press Enter** uses the keyboard's own Search/Go/Send key directly on Android 13+, so no key has to be found on screen. If Replay ever has to guess the key's position and a system menu (like "Choose input method") opens by mistake, it closes it so the rest of the task keeps running.
- On phones with cloned apps (App Cloner, Dual Apps), when Android asks which copy to open, Replay picks the copy whose icon you tapped while recording. If the recording doesn't say (the icon tap wasn't recorded), Replay asks you to tap the right copy once, remembers it for that task, and shows it in the step list (like **Open Multi Login Browser (Clone)**).
- After a tap that Replay could only send as Android's accessibility "click", a screen that merely changed (a list still loading) isn't taken as proof it worked: what the next step needs has to appear too, or the element is tapped again like a real finger.
- A brief tap ring flashes on screen when recording (red) and when replaying taps (blue) so you can see the exact spot being tapped.
- Taps are performed like a real finger touch (including exact long-press durations), which works even on controls that ignore Android's accessibility "click" command, like Google's search bar.
- Lists that move on their own (when a screen opens, the keyboard appears, or a tap changes the content) are not recorded as scrolls. When a task runs, a scroll only moves the same list it was recorded on. If that list isn't on screen, the step is skipped rather than scrolling something else.
- On web pages, Replay only scrolls to look for a button when the recording scrolled to reach it. A button that isn't on the page (often a repeated tap on a button the first tap already replaced) is waited for, then skipped, instead of scrolling the whole page up and down.
- Tasks recorded with Replay 1.12 or earlier can contain extra copies of a tap, recorded a split second apart on the very same spot. Those copies are skipped when the task runs, so it may show fewer steps than the step list. Taps you repeated yourself (because the page didn't react) are kept, so recording such a task again gives the cleanest result.
- Taps on Home screen app icons are turned into a direct **Open app** step, so it doesn't matter where the icon is. Taps on widgets, like the Google search bar, are kept as real taps on the Home screen.
- Each run starts from the Home screen, and apps are opened fresh so every run begins in the same state.

## Limits

- Password fields are never recorded. If a task needs a login, sign in once yourself and the app will usually stay signed in.
- Games, maps, and other screens drawn with custom graphics have no buttons Android can read, so Replay falls back to tapping screen positions.
- Notification shade and quick settings taps are not recorded.
- Banking and other secure apps may block accessibility tools.

## Build from source

Open this folder in Android Studio (Hedgehog or newer) and press **Run**. You can also build from the command line with `./gradlew assembleDebug`, which needs JDK 17 and the Android SDK 34.
