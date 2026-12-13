# Replay: record your phone steps, replay them automatically

Replay is an Android app (Android 8.0+) that watches what you do while recording, like opening apps, tapping, typing, scrolling, and pressing Back or Enter. It then repeats those steps on its own whenever you tap **Run**, tap a Home screen shortcut, or set it to repeat up to 100 times.

## Install

1. Copy `Replay.apk` to your phone and open it. Allow "Install unknown apps" when Android asks.
2. Open Replay and tap **Open Accessibility settings**. Go to **Installed apps** (or **Downloaded apps**), choose **Replay**, and turn it on.
   - If the switch is greyed out (Android 13+), open **Settings > Apps > Replay**, tap the **three-dot menu**, choose **Allow restricted settings**, and try again.

## Record a task

1. Tap **Record new task**. Your phone goes to the Home screen and a red floating bar appears.
2. Do the task normally: open apps, tap, type, and scroll. The step count on the bar goes up with each tap.
3. Use the floating bar for things Android can't detect on its own:
   - **Back**: use this instead of the back swipe gesture.
   - **Enter**: the keyboard's search/send/go key (Android 11+).
   - **Wait**: adds a 2 second pause. Tap it more than once for a longer pause.
   - **Tap** (on by default, shown in blue): every tap or long-press is caught where you touch it, recording **both** the UI element underneath and the exact `(x, y)` spot and press duration, flashes a red ring to confirm, and passes the touch on to the app. This records taps Android never reports, like Google search suggestions and search results. Swipes and scrolls are passed on too, a moment after you lift your finger. Each tap is recorded once: if the touch Replay passes on lands back on its own layer instead of the app, Replay sends it again rather than counting it as another tap. It is turned on again at the start of every recording. Turn it off only if an app needs drag, pinch, or drawing gestures. If an app then reports a tap without saying what was pressed, Replay turns **Tap** back on and tells you to do that tap again.
   - **Stop**: saves the task.
4. Give the task a name.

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
- **Tap a random item:** **⋮ > Tap a random item each run** on a tap (see below). The step then shows a blue **Random item each run** badge. Tap the badge, or **⋮ > Tap the recorded item each run**, to turn it off.
- Tap **Save** to keep your changes. Going back asks whether to save or discard them.

Every step keeps its own pause, so removing, adding or shortening one never changes the timing of the others, and the task plays like any other.

## Random items

Some taps pick one item out of many that look alike: a video in a YouTube feed, a product in a shop's grid, a result in a search. Normally a task taps the very item you tapped while recording, every run. Set such a tap to **Tap a random item each run** (since Replay 1.27) and each run picks a different one instead.

- The scrolls before the tap still play as recorded, so the task goes as deep into the list as you did, then picks from the items showing there.
- Only items of the same kind count: the same type of element, about the same size, in the same list as the one you tapped. Headers, buttons and banners in between are never picked.
- The item you tapped is left out. So are the items the step picked in its last 5 runs, while others are showing, so repeated runs spread over the list.
- On search results, only results leading to other sites are picked.
- If no other item like it shows up within about 3 seconds, the task taps the item you tapped and says so.
- Steps after it that look for words from the item you tapped (like its title on the page it opened) won't find them on a different item. Delete those steps, or set them to random too.

## Copy and paste

- While recording, tap **Clip** on the floating bar, then **Copy** and tap the text you want (a code, an address, a price). When the task runs, Replay copies whatever that spot shows at that moment, so changing values like one-time codes stay current.
- The copy looks for the value next to the same fixed words that sat beside it (like "Your code is"), wherever the page put them this time, and only takes text that looks like what you copied: a 6-digit code for a 6-digit code, never a footer or other words that moved into that spot (since Replay 1.18). If nothing like it shows up, nothing is copied and the paste after it is skipped.
- A scroll right before a copy is skipped when the text to copy is already on screen. Tasks recorded before Replay 1.18 can contain scrolls that a web page made by itself while an email was loading, which used to push the code away before it was copied.
- Tap **Clip > Paste**, then tap the text box to paste the clipboard into it. Replay pastes whatever is on the clipboard when the task runs.
- Pasting the normal way works too (since Replay 1.14): the clipboard chip on the keyboard's suggestion strip, the keyboard's clipboard panel, or **Paste** in the long-press menu. Replay notices that you pasted what was copied and saves it as **Paste clipboard** (or **Type "... [clipboard] ..."** when you typed around it). When the task runs, Replay pastes what it copied in that run, not the words you pasted while recording.
- Code rows with one small box per digit (like 6 boxes for a 6-digit code) work too (since Replay 1.24). Each box only holds one digit, so a pasted code used to be cut to its first digit or not go in at all. Replay now puts one digit in each box, both when you tap **Clip > Paste** while recording and when the task runs. If the copied text has words around the code ("Your code is 482913"), only the code goes in. Pasting or typing the copied code into such a row is saved as one **Paste clipboard** step, so each run puts in the new code, not the one from the recording. Tasks recorded before 1.24 that typed the digits one by one need that part recorded again.
- Pasting with a long-press works when the task runs (since Replay 1.25): long-pressing the first box, then tapping **Paste** in the menu that opens. The task now always holds a finger on the box the way you did, even when the keyboard is up. Before, it could fall back to Android's long-click command, which never opens that menu on a text box, so nothing got pasted. If the menu still doesn't open, the task long-presses the box once more, then pastes the clipboard into the box itself. When the menu's Paste has already filled the boxes, the task doesn't paste a second time over them. Tasks recorded before keep working without recording them again.
- Code rows paste in more apps and sites (since Replay 1.26):
  - Many sites and apps only draw the boxes, over one text box that holds the whole code. Tapping any box with **Clip > Paste** now finds that text box instead of saying it isn't one, and only the code goes in, so "Your code is 482913" isn't cut short or refused.
  - When Replay can't see what's on the clipboard (a code copied from a notification or another app), it reads it for a moment instead of pasting it into the first box alone, where only one digit went in. The keyboard may close while it does.
  - A long-press **Paste** or the keyboard's clipboard chip that only fills the first box is finished by Replay, both while recording and when the task runs.
  - A row that ignores both getting the code and a paste gets it typed key by key, one box at a time (Android 13+).
- Replay knows what's on the clipboard from **Clip > Copy**, from **Copy**/**Cut** in a long-press menu, and from an app's own copy buttons (like **Copy code**). After such a button, Android 12 and later may show "Replay pasted from your clipboard": that's Replay checking what was copied so it can tell a paste apart from typing. Only short buttons like **Copy**, **Copy code** or **Tap to copy** count; tapping an email or message whose text starts with "Copy" doesn't (since Replay 1.19).
- A task never leaves anything on your clipboard that it didn't copy (since Replay 1.19). Only **Clip > Copy** steps and the app copy buttons you tapped while recording copy anything.
- Some text boxes only take text as a paste. For those, Replay borrows the clipboard for a moment, shown as dots in Android's "copied" preview, then puts back what the task copied, or what you had copied before the task started. Before 1.19 the typed words stayed on the clipboard, so they showed up as copied text and could be pasted by a later step. A box that formats what you type (spaces in a card number, dashes in a phone number) now counts as filled, so it doesn't need the clipboard at all.
- When a task that types starts, Android 12 and later may show "Replay pasted from your clipboard". That's Replay noting what you had copied so it can put it back.

## Search bars

- Search bars like the one in the Google app only open the real search screen when touched. When a task taps one, Replay checks that the search screen actually opened (the keyboard came up or a new text box appeared) and, if not, opens Google search directly or tries other ways to tap.
- If a task types into a search box but the tap that opened it was not recorded, Replay opens the search bar itself before typing.

## Links and in-app browsers

- Tapping a link on a web page (like a Google search result) records where the link leads, shown as **Tap ... (link to site.com)**. When the task runs, Replay taps the result that leads to that same site, even if other results show similar words or sit in a different order. If that result isn't on the page at all, Replay opens the address directly.
- Some sites reload themselves right after opening and throw you back to the search results. When that happens while a task runs, Replay opens the same result again and does the task's steps on that site again from the first one, so it goes on where you went deeper into the site (since Replay 1.21). It tries this up to 2 times per site. Going back yourself in the recording (the Back button, or a page's or browser's back or close button) isn't treated as being thrown out.
- Since 1.22 Replay keeps watching for the site to show up, even during a long pause between steps, and opens it again as soon as it's thrown back, without waiting for the pause to end. Before, a slow site that showed and threw the task back during a pause wasn't noticed, and neither were sites that link to the same places their search results do (like their X or App Store page), which looked like the results page itself.
- When a web page opens, some browsers put its title in their own tucked-away address box. Before 1.22 that was recorded as typing the title, and the task then typed it into the site's own box (like v0's "Ask v0 to build" box). It isn't recorded any more, and in tasks recorded before, that step is skipped.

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
- With **Tap** on, only your own swipes are recorded as scrolls (since Replay 1.18). A list or web page that moves by itself, like a page still loading the email you tapped, a page jumping to what it opened, or a banner turning, is not recorded, so the task never scrolls away from what it needs. With **Tap** off, movement right after a tap, a new screen, or the keyboard is ignored instead, for longer on web pages since they keep loading. When a task runs, a scroll only moves the same list it was recorded on. If that list isn't on screen, the step is skipped rather than scrolling something else.
- A scroll goes as far when the task runs as it did while recording (since Replay 1.23). It's measured by how many screens the list really moved, so a fast fling or a few quick swipes that covered many screens are no longer cut short after one or two.
- When you scroll all the way to the bottom of a list or page (or back to the top), the step shows as **Scroll forward to the end** (or **Scroll back to the start**), and the task keeps scrolling until it can't go any further, even if the list has grown since you recorded it. Tasks recorded before 1.23 keep their old scroll counts, so record that scroll again to get this.
- On web pages, Replay only scrolls to look for a button when the recording scrolled to reach it, and only after the page has had a couple of seconds to load. A button that isn't on the page (often a repeated tap on a button the first tap already replaced) is waited for, then skipped, instead of scrolling the whole page up and down. A link elsewhere on the same site (like a footer link) is never scrolled to unless it shows the recorded words.
- Tasks recorded with Replay 1.12 or earlier can contain extra copies of a tap, recorded a split second apart on the very same spot. Those copies are skipped when the task runs, so it may show fewer steps than the step list. Taps you repeated yourself (because the page didn't react) are kept, so recording such a task again gives the cleanest result.
- Taps on Home screen app icons are turned into a direct **Open app** step, so it doesn't matter where the icon is. Taps on widgets, like the Google search bar, are kept as real taps on the Home screen.
- Each run starts from the Home screen, and the first time a run opens an app, the app is opened fresh so every run begins in the same state.
- When you leave an app while recording (Home screen or another app) and come back to it, the task does the same: it reopens the app exactly like its Home screen icon does, so it comes back on the screen it was left on, like inside a project, instead of the app's start screen (since Replay 1.20). This also fixes tasks recorded earlier, without recording them again. Opening a different copy of the app (a clone) still opens that copy fresh.

## Limits

- Password fields are never recorded. If a task needs a login, sign in once yourself and the app will usually stay signed in.
- Games, maps, and other screens drawn with custom graphics have no buttons Android can read, so Replay falls back to tapping screen positions.
- Notification shade and quick settings taps are not recorded.
- Banking and other secure apps may block accessibility tools.

## Build from source

Open this folder in Android Studio (Hedgehog or newer) and press **Run**. You can also build from the command line with `./gradlew assembleDebug`, which needs JDK 17 and the Android SDK 34.
