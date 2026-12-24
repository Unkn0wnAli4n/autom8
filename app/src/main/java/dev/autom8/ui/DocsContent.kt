package dev.autom8.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector

/** Documentation content. Inline `code` and **bold** are rendered by DocsScreen. */
internal sealed interface Doc {
    data class H(val text: String) : Doc
    data class P(val text: String) : Doc
    data class Code(val text: String) : Doc
    data class Bullets(val items: List<String>) : Doc
    data class Tip(val text: String) : Doc
    data class Warn(val text: String) : Doc
    data class Table(val rows: List<Pair<String, String>>) : Doc
}
internal data class DocTopic(val id: String, val group: String, val title: String, val summary: String, val icon: ImageVector, val color: Color, val content: List<Doc>, val related: List<String> = emptyList())

private const val TQ = "\"\"\""
private fun h(t: String) = Doc.H(t)
private fun p(t: String) = Doc.P(t)
private fun code(t: String) = Doc.Code(t.trimIndent())
private fun bullets(vararg t: String) = Doc.Bullets(t.toList())
private fun tip(t: String) = Doc.Tip(t)
private fun warn(t: String) = Doc.Warn(t)
private fun table(vararg r: Pair<String, String>) = Doc.Table(r.toList())

internal val DocTopics: List<DocTopic> = listOf(

    DocTopic("start", "Start here", "Getting started", "What an automation is and how to make your first one", Icons.Outlined.RocketLaunch, Accent.Logic, listOf(
        p("An **automation** waits for a **trigger** (something that happens, such as plugging in the charger) and then runs its **steps** (things to do, such as showing a notification or replying to a message)."),
        h("Your first automation"),
        bullets(
            "On **Automations**, tap **New** and choose **Start with blocks**.",
            "Tap the yellow **When** block at the top and pick a trigger, for example **Charger connected**.",
            "Tap **Add a step** and choose **Show a notification** under Notifications. Fill in a title and message, then **Apply action**.",
            "A banner says the automation **needs access** to post notifications. Tap **Allow**.",
            "Tap **Run** to test it right away. The run's output slides up from the bottom.",
            "Turn the **On** switch on. From now on it runs whenever the trigger happens, even with Autom8 closed."
        ),
        tip("**Run** always works, whatever the trigger. It starts the flow manually so you can test it. During a manual run the trigger details (`event`) describe a manual run, not a real charger or message event."),
        h("The main screens"),
        table(
            "Automations" to "Your automations. Turn them on or off, run them, and see their last result.",
            "Activity" to "Every run with its result and log messages. Filter by result or automation.",
            "Data" to "Values that automations remember: shared values, each automation's own values, and files.",
            "Settings (⚙)" to "Background engine, permissions, and connections: messaging apps, AI models, speech and developer tools (secrets, HTTP endpoints, Lua modules).",
            "Docs (📖)" to "This documentation, including the full Lua API reference."
        ),
        h("The background engine"),
        p("Event triggers (charging, screen, battery, network, notifications, messages, app opened, data changes and restarts) are only delivered while the **background engine** is on. It shows a small ongoing notification. Turn it on from the banner on the Automations screen or in Settings. **Manual** and **Every 15 minutes** automations don't need it."),
        warn("Android may still stop background work if you force-stop the app or battery optimisation is set to Restricted. In Settings, open **Battery optimisation** and choose **Unrestricted** for reliable triggers.")
    ), related = listOf("triggers", "blocks", "access")),

    DocTopic("triggers", "Building", "Triggers", "Every trigger, what it needs, and the details it provides", Icons.Outlined.Bolt, Accent.Trigger, listOf(
        p("The trigger decides **when** an automation runs. Change it with the **When** block in the block editor or in the automation's settings (the sliders icon). Tap **Add another trigger** under it to run on several (\"when I get home **or** at 6pm\"); `event.type` tells you which one fired."),
        h("When another automation finishes"),
        p("Pick **Another automation finishes**, then the automation it follows and whether it should run when that one **succeeds**, **fails** or **either**. It starts as a run of its own once the other has finished. The block editor shows the link (“Runs after Morning routine”), and the automation it follows lists what runs after it."),
        table(
            "`event.name`, `event.id`" to "The automation that finished",
            "`event.succeeded`" to "`true` if it worked, `false` if it failed",
            "`event.result`" to "What it returned, as text (a table arrives as JSON text: use `json.decode`)",
            "`event.error`" to "What went wrong, when it failed"
        ),
        p("An automation can't follow itself, and a choice that would go round in a loop is refused. If automations still end up starting each other over and over, the chain is cut after 8 in a row and the run that was cut shows why in Activity."),
        h("Custom triggers"),
        p("Make your own trigger: pick **Custom trigger** and give it a name. Any automation fires it with `triggers.fire`; the data arrives in `event.data`. Turn on **Allow other apps** to fire it from Tasker, MacroDroid or adb with the broadcast `dev.autom8.action.FIRE` (extras `name` and `data`)."),
        code("""
            -- In a checker automation (e.g. Every 15 minutes):
            local battery = device.battery()
            if battery.percent < 20 then
              triggers.fire({name = "Low battery", data = {percent = battery.percent}})
            end
            -- Any automation whose trigger is Custom → "Low battery" now runs, with event.data.percent
        """),
        Doc.Table(Triggers.map { it.label to (it.description + (it.requirement?.let { r -> " Needs: $r." } ?: "")) }),
        h("Trigger details (`event`)"),
        p("While a flow runs, `event` holds details about what triggered it. In blocks, choose **Trigger detail** as a value. In Lua, read fields such as `event.text`. Every event has `event.type` and `event.time` (milliseconds since 1970)."),
        table(
            "Battery level changes" to "`event.percent`",
            "Notification arrives" to "`event.app` (an app value such as `apps.WhatsApp`, or nil for unknown apps), `event.package`, `event.title`, `event.text`",
            "Message received" to "`event.text`, `event.sender`, `event.app`, `event.conversation`, `event.messageId`, `event.isGroup`, `event.canReply`",
            "App opened" to "`event.app`, `event.package`",
            "Shared data changes" to "`event.key` (which value), `event.origin` (the automation that changed it)"
        ),
        code("""
            -- Trigger: Notification arrives
            if event.app == apps.Discord and string.find(tostring(event.text), "deploy", 1, true) then
              notifications.post({title = "Deploy mentioned", message = event.title})
            end
        """),
        h("Requirements"),
        bullets(
            "**Notification arrives**: Android notification access (Settings → Permissions), plus the automation's **Notification contents** access. Without that access, notifications are not delivered to the automation at all.",
            "**Message received**: notification access, the messaging app enabled in Settings → Messaging, and the conversation approved in the automation's settings.",
            "**App opened**: usage access. Autom8 checks the foreground app about every two seconds.",
            "**Every 15 minutes**: Android may run it later when the phone is idle. It never runs more often than every 15 minutes.",
            "**Shared data changes**: never fires for the automation that made the change, to prevent loops."
        ),
        tip("Bursts of the same event are combined: if a trigger fires again while the automation is still running, the new event is merged rather than queued without limit. Messages are the exception. Each message is queued and gets at most one reply.")
    ), related = listOf("blocks", "access", "engine")),

    DocTopic("looks", "Features", "Themes and icon packs", "Change how Autom8 looks, and share your own looks in the Library", Icons.Outlined.Palette, Accent.Logic, listOf(
        p("Themes and icon packs come from the Library, or from a file you open with Autom8. Once added, they're in **Settings → Appearance**: tap **Theme**. An icon pack in use is listed there too, where it can be removed. They hold no code, only colours, fonts, settings and pictures."),
        h("Themes"),
        p("A theme is a zip with **theme.json** at the top, fonts in **fonts/** and pictures in **images/** if it carries any. A **full theme** sets colours. A **style theme** sets only the style and keeps the colours of the theme picked in Appearance. Either can also move parts of the main screen and put pictures behind it. Everything is optional: what a theme leaves out stays as the theme picked in Appearance has it."),
        code("""
            {
              "format": "autom8-theme", "schema": 1,
              "id": "coral_reef", "name": "Coral Reef", "version": "1.0",
              "author": "you", "description": "Warm coral on deep teal",
              "colors": {
                "dark":  {"background": "#0B1F24", "onBackground": "#E6F2EF", "primary": "#FF8A70"},
                "light": {"background": "#F4FBF9", "onBackground": "#10211F", "primary": "#B5442A"}
              },
              "style": {
                "corners": 14, "panels": 18, "outlines": false, "headingWeight": 700,
                "fonts": {"headings": "fonts/Heading.ttf", "body": "sans", "labels": "mono"}
              }
            }
        """),
        bullets(
            "**id**: 2 to 32 lowercase letters, numbers or underscores, starting with a letter. A file with the same id replaces the copy on the phone.",
            "**colors**: a **dark** set, a **light** set, or both. With both, the one that matches the theme picked in Appearance is used, so System follows the phone. One set without dark or light inside works too: add \"mode\": \"dark\" or \"light\", or Autom8 judges it by the background.",
            "Colours are `#RRGGBB` or `#AARRGGBB`, by colour-scheme role: primary, onPrimary, primaryContainer, onPrimaryContainer, secondary, tertiary (with their on and Container roles), background, onBackground, surface, onSurface, surfaceVariant, onSurfaceVariant, outline, outlineVariant, error, errorContainer, and surfaceContainerLowest to surfaceContainerHighest.",
            "Leave roles out and they're worked out: the surfaces from background and onBackground, everything else from Autom8's own dark or light theme.",
            "**style**: **corners** (0 to 28) for buttons, chips and fields; **panels** (0 to 32) for cards, boxes and dialogs; **outlines** false to drop the thin lines around panels; **headingWeight** 100 to 900.",
            "**fonts**: for **headings**, **body** and **labels**, either a font on every phone (sans, serif, mono, condensed, cursive) or a TTF or OTF file in fonts/. Up to 6 font files, 2 MB each."
        ),
        h("Shape, layout and pictures"),
        p("These need \"schema\": 2 or later. An older Autom8 asks to be updated before adding such a theme."),
        code("""
            "style": {
              "shape": "cut", "cornersOn": ["topStart", "bottomEnd"],
              "lineWidth": 1.2, "lineColor": "primary",
              "caps": ["titles", "tabs"], "titleSpacing": 3, "titlePrefix": "// "
            },
            "layout": {
              "nav": "floating", "navLabels": "selected", "navMark": "line",
              "title": "center", "action": "center", "actionLabel": false,
              "tabs": ["library", "automations", "addons", "activity", "data"]
            },
            "art": {
              "background": {"image": "images/city.jpg", "fit": "cover", "opacity": 0.4},
              "header":     {"image": "images/header.gif"},
              "overlay":    {"pattern": "scanlines", "opacity": 0.1}
            }
        """),
        bullets(
            "**shape**: round or cut, for corners rounded or cut off straight. **cornersOn** keeps the corner on only the ones named (topStart, topEnd, bottomEnd, bottomStart) and leaves the rest square.",
            "**lineWidth** (0 to 4) and **lineColor** (a colour role such as primary or outline) for the line around panels.",
            "**caps**: titles, tabs or both in capitals. **titleSpacing** (0 to 8) spreads the letters of page titles. **titlePrefix** and **titleSuffix** put up to 6 characters before and after them.",
            "**nav**: where the tabs go: bottom, top (under the title), floating (a bar over the page) or side. **navLabels**: always, selected or none. **navMark** marks the tab in use: none, pill, line or block.",
            "**title**: start or center. **action**: where the New button sits: end, center or start. **actionLabel** false leaves only its icon. **tabs** puts the five tabs in another order; each is named once.",
            "**background**: a picture behind every page. **fit** is cover, fit or tile; **opacity** is 0 to 1. Pages are see-through over it, so give the surfaceContainer colours some transparency (`#AARRGGBB`) to let it show through panels.",
            "**header**: a picture behind the title bar of the main screen. **overlay**: a picture, or the pattern scanlines or grid, drawn faintly over everything.",
            "Pictures are PNG, JPEG, WebP or GIF, up to 12 of them. GIFs and animated WebP move. A moving background keeps the screen redrawing, which costs battery while Autom8 is open.",
            "Parts a theme says nothing about stay as the theme picked in Settings has them."
        ),
        h("Screens, movement and an opening screen"),
        p("These need \"schema\": 3."),
        code("""
            "layout": {
              "bar": "bottom", "actions": ["profile", "inbox", "settings", "docs"],
              "margin": 10, "gap": 8, "rowIcon": "end", "sections": "center"
            },
            "screens": {
              "automations": {"order": ["list", "search", "notices"], "view": "tiles"},
              "settings":    {"order": ["appearance", "engine"], "hide": ["help"]}
            },
            "motion": {
              "speed": 1.5, "pages": "zoom", "tabs": "fade", "lists": "rise", "press": "grow",
              "effects": ["scan", "flicker", "glitch", "drift", "pulse"]
            },
            "splash": {
              "image": "images/boot.gif", "fit": "cover", "color": "#000000",
              "text": "Starting", "ms": 2200, "enter": "fade", "exit": "zoom", "bar": true
            }
        """),
        bullets(
            "**bar**: top or bottom, where the title bar of the main screen sits. **actions** puts its four buttons (docs, settings, inbox, profile) in another order; each is named once.",
            "**margin** (0 to 32) is the space at the sides of a page and **gap** (0 to 24) the space between cards. **rowIcon** puts a row's icon at the start or the end, or leaves icons out with none. **sections** lines section headings up at the start, center or end.",
            "**screens** rearranges a screen's own parts. **order** names parts from first to last; parts left out follow in their usual order. **hide** leaves a part out.",
            "The screens and their parts: automations (notices, search, list), addons (about, list), activity (filters, runs), library (inbox, search, results), data (search, pinned, shared, owned) and settings (search, engine, access, features, appearance, updates, help).",
            "Only these can be hidden: the search on automations, data and settings, the line about add-ons, and Help in settings. Everything else can be moved but not removed, so nothing a person needs goes missing.",
            "**view** on automations is the view the list starts in: list, compact or tiles. A view picked in the app wins.",
            "**speed** is how fast everything moves: 1 as usual, 2 twice as fast, 0 for no movement at all. **pages** and **tabs** are how a screen or a tab arrives: slide, fade, rise, zoom or none. **lists** is how rows arrive: none, fade, rise, slide or zoom. **press** is what a pressed button does: shrink, grow or none.",
            "**effects** add movement: scan (a band of light passing down the screen), flicker (brief dips in brightness), glitch (titles jump apart now and then), drift (the background picture slides slowly) and pulse (lines and the tab marker breathe).",
            "**pages**, **tabs** and **lists** can instead be a transition you write: `\"pages\": {\"enter\": {\"ms\": 240, \"ease\": \"out\", \"alpha\": 0, \"x\": 0.2, \"scale\": 0.95}, \"exit\": {\"ms\": 140, \"alpha\": 0}}`. What arrives starts from the enter values and what leaves ends at the exit values. **x** and **y** are parts of the screen's width and height (-1 to 1); **alpha** is 0 to 1; **scale** 0 to 3; **ease** is linear, in, out or inOut; **delay** waits first. For **lists** it is one set of values a row starts from, with x and y in dp and **rotate** in degrees.",
            "**animations** gives a part of the interface an animation of your own, as keys along its length: `\"animations\": {\"action\": {\"ms\": 1600, \"loop\": \"reverse\", \"keys\": [{\"at\": 0, \"scale\": 1}, {\"at\": 1, \"scale\": 1.08}]}}`. The parts are title, action (the main button), tab (the icon of the tab in use), tabs (a floating tab bar), icons (the icon boxes in rows), cards, background and header. Each key has **at** (0 to 1, going up) and any of alpha, x, y (dp), scale and rotate. **loop** is none (played once when shown), restart or reverse; 2 to 16 keys.",
            "With animations switched off in the phone's settings, nothing moves whatever the theme says.",
            "**splash** shows while Autom8 opens, after the phone's own brief start screen: a picture (a GIF or animated WebP plays), an optional **color** behind it, up to 40 characters of **text**, and a progress line with **bar**. **ms** is how long it stays, 300 to 6000; a tap skips it. **enter** is fade, zoom, rise or none; **exit** is fade, zoom, slide or none.",
            "Inside the editors, dialogs and the pages of add-ons, things stay where they are; a theme restyles them but doesn't move them.",
            "**live** in **art** is a background that moves, drawn by Autom8 so it costs no file: `\"art\": {\"live\": {\"kind\": \"streams\", \"color\": \"primary\", \"density\": 0.5, \"speed\": 1, \"opacity\": 0.4}}`. **kind** is rain, streams (lines of light falling), particles or lines; **color** is a colour role; **density** is 0 to 1 and **speed** 0 to 3. It goes over the background picture and under the page. Like any moving background it keeps the screen redrawing while Autom8 is open.",
            "A theme can bring icons: put them in ui/ and apps/ the way an icon pack does, and they are used while the theme is on. An icon pack picked in Settings comes first where both have an icon. \"iconTint\": false keeps the theme's icons in their own colours.",
            "**sounds** gives moments a short sound: `\"sounds\": {\"volume\": 0.6, \"tap\": \"sounds/tap.wav\", \"tab\": \"sounds/tab.wav\"}`. The moments are tap, tab (a change of tab), open and back (a screen opening and closing), message (the note at the bottom of the screen) and splash (the opening screen). Files are OGG or WAV in sounds/, up to 12, each under 400 KB. They follow the phone's own sound setting, and anyone can switch them off in Settings, under Themes. Taps inside dialogs and sheets make no sound."
        ),
        h("Icon packs"),
        p("An icon pack is a zip with **icons.json** at the top and the icons in two folders. A pack can fill either or both. Open the file with Autom8 and choose Add and use; one pack is in use at a time."),
        code("""
            icons.json        {"format": "autom8-icons", "schema": 1, "id": "line_icons", "name": "Line Icons", "version": "1.0"}
            ui/Settings.svg            Autom8's own icons, by name
            ui/AccountTree.svg
            ui/AccountTree.filled.svg  the selected tab in the navigation bar
            apps/com.whatsapp.png      other apps' icons, by package name
        """),
        bullets(
            "**ui/** replaces Autom8's own icons. Name each file after the icon it replaces, using the names of Google's Material icons as written in Compose: Settings, Home, AccountTree, ChevronRight, ArrowBack. Add .filled, .outlined or another style before the extension for one style only. Icons a pack doesn't have stay as they are.",
            "The most visible: the tabs AccountTree, Extension, History, LocalLibrary and Storage; Settings, Notifications, Search and ArrowBack at the top; ChevronRight on rows that open a page.",
            "Icons in ui/ can be SVG, PNG or WebP. SVG icons take the colour around them, like Autom8's own. Pictures do too, unless icons.json says \"tint\": false.",
            "SVG support covers what icon sets use: path, circle, ellipse, rect, line, polyline and polygon, in groups, with fill, stroke, stroke width, caps, joins, fill rule, opacity, and translate, scale or rotate. Gradients, masks, clips, text and matrix transforms are left out.",
            "**apps/** changes app icons on Autom8's home screen and wherever Autom8 lists your apps. Use PNG or WebP, square, 192 pixels across is plenty. Name each file after the app's package, like com.android.chrome.png."
        ),
        h("Sharing"),
        bullets(
            "Upload the zip on the Library website, like an automation or an add-on. It's checked when you upload: only theme.json or icons.json, fonts, icons and a preview.png may be inside.",
            "To update it, upload a new version with the same id.",
            "Limits: 2 MB for the zip; 300 KB for each picture and 64 KB for each SVG."
        )
    ), related = listOf("notifications")),

    DocTopic("notifications", "Features", "Notifications", "Buttons, replies, icons, pictures and updating in place", Icons.Outlined.Notifications, Accent.Device, listOf(
        code("""
            -- Wait for an answer right here
            local r = notifications.post({title = "Leave now?", message = "Traffic is light", wait = 300,
              buttons = {{label = "Go", id = "go"}, {label = "Later", id = "later"}}})
            if r.button == "go" then apps.launch(apps.Maps) end

            -- Or: buttons that run things later
            notifications.post({title = "Laundry done", message = "Tap to snooze", icon = "🧺", color = "#3fb6a8",
              buttons = {{label = "Snooze 10 min", id = "snooze"}, {label = "Reply", reply = true}, {label = "Log it", run = automations.Journal}}})
            if event.button == "snooze" then wait(600) end   -- the same automation runs again with event.button
        """),
        bullets(
            "Up to 3 **buttons**. A press runs this automation again with `event.button` (and `event.text` for `reply = true`), or runs `run = automations.X` with your button's `input`.",
            "`wait = seconds` pauses the script until a button is pressed and returns `{button, text}` (or `timedOut = true`).",
            "**icon**: an emoji or character, an image asset, or \"none\". Android shows it as a single-colour silhouette in the status bar. **largeIcon** is a full-colour picture on the right; **image** a big picture; **color** the accent.",
            "Give an **id** to update the same notification instead of adding new ones; **ongoing = true** keeps it until `notifications.cancel(id)`."
        )
    ), related = listOf("phone", "graphics")),

    DocTopic("blueprints", "Building", "Blueprints", "See a flow as a map of steps and wires", Icons.Outlined.AccountTree, Accent.Logic, listOf(
        p("**Blueprint** is a third view of the same automation, next to **Blocks** and **Lua**. It draws the flow as a map: the trigger at the top, then each step as a card joined to the next by a wire. Changes in any view show in the other two."),
        h("Reading a blueprint"),
        bullets(
            "**Start** is the trigger. Tap it to change what starts the automation.",
            "An **If** splits into two wires: **Yes** runs down, **Otherwise** runs to the right. Without an otherwise, the **No** wire skips past the steps inside.",
            "A **loop** hangs its steps below it with an **Each time** wire, and a dashed **Again** wire goes back to the loop. **Then** carries on once it is done.",
            "**Sections**, **functions** and **event handlers** are drawn as framed groups around their steps.",
            "Steps that are switched off are faded and marked **OFF**."
        ),
        h("Editing"),
        bullets(
            "**Tap** a card to edit it, with the same editors as Blocks.",
            "**Tap +** on any wire to add a step there, including inside an If, a loop or a section.",
            "**Press and hold** a card for its options: run it on its own or from it, duplicate, move up or down, put in a section, switch off or on, delete.",
            "**Pinch** to zoom and **drag** to move around. The buttons at the bottom right zoom in, zoom out and fit the whole flow on screen.",
            "The view you last used is remembered for each automation."
        )
    ), related = listOf("blocks", "lua")),
    DocTopic("blocks", "Building", "Block editor", "Build flows visually, step by step", Icons.Outlined.Widgets, Accent.Logic, listOf(
        p("Blocks are a visual view of the same Lua script. Switch between **Blocks**, **Blueprint** and **Lua** at any time: every change in one shows in the others."),
        h("Working with blocks"),
        bullets(
            "**Tap** a block to edit it. Editors open as a sheet from the bottom; code fields in them work exactly like the Lua view.",
            "**Long flows:** group steps into **Sections** (Basics → Section, or a step's menu → Put in a section) and fold them away; use **Compact**, **Collapse all** and **Outline** (jump to any step) at the top. Folding is remembered.",
            "**Press and hold** a block (or tap **⋮**) for its options: run it on its own, run from it or up to it, add a step above or below, copy and paste, duplicate, move, disable or delete.",
            "**Groups**: press and hold an automation → **Add to group…** (or its settings → Group). Groups collapse, and their ⋮ menu turns every automation in them on or off at once.",
            "**Disable step** keeps a step in the flow but skips it (in Lua it becomes one `--[[~ off … ]]` comment, so steps switched off next to each other stay separate). **Enable step** brings it back exactly as it was.",
            "**Copy** a step, then **Paste** it below another step or at the end, even in a different automation.",
            "**Variables** (the chip above the flow) lists every variable and what it starts as. Rename one to update every step that uses it, change its starting value, add new ones, and see or edit the values this automation has remembered and the shared values it uses.",
            "**Long-press the ⠿ grip** and drag to move a block. Drop it on a highlighted gap, including inside an If or a loop.",
            "**⌃/⌄** collapses or expands a block that contains other steps.",
            "**Undo/redo** are in the top bar."
        ),
        h("Basics"),
        table(
            "If" to "Runs the steps inside only when a condition is true.",
            "If / otherwise" to "Runs one set of steps when the condition is true and another when it's false.",
            "Repeat" to "Runs the steps inside a fixed number of times. `i` counts 1, 2, 3…",
            "For each" to "Runs the steps once for every item in a list. Each item is available by the name you choose, `item` by default.",
            "While" to "Keeps repeating while a condition is true. The automation's time limit stops runaway loops.",
            "Set variable" to "Stores a value under a name for later steps.",
            "Change variable" to "Adds to a number variable. Use a negative amount to subtract.",
            "Wait" to "Pauses before the next step (up to 300 s, within the time limit).",
            "Write to log" to "Records a value in the run's output and in Activity.",
            "Stop the flow" to "Ends the run immediately.",
            "Note" to "A comment explaining your flow. It does nothing when the flow runs.",
            "Lua code" to "Any Lua you type yourself."
        ),
        h("Conditions"),
        p("A condition compares a **value** with another. Choose what kind of value each side is:"),
        table(
            "Text / Number / True-false" to "A fixed value you type.",
            "Variable" to "A name set by an earlier **Set variable** or **Save result as**.",
            "Trigger detail" to "A field of `event`, such as the message text.",
            "Shared value" to "A shared value from Data.",
            "App" to "An installed app, for comparing with `event.app`.",
            "Lua expression" to "Anything else, such as `device.battery().percent`."
        ),
        p("Checks: **is**, **is not**, **is less than**, **is more than**, **is at most**, **is at least**, **contains** (text appears anywhere, matching case), **is empty** and **has a value**. Add several conditions and choose whether **all** or **any** must match. **Edit as Lua** switches to the expression itself."),
        h("Actions"),
        p("Actions come from the Autom8 SDK and are grouped by category: notifications, messages, AI, speech, device, apps, data, web, time and Shizuku. Each form explains its fields."),
        bullets(
            "**Use a value or expression** switches a text field to Lua, so you can use a variable or join text: `\"Battery: \" .. tostring(device.battery().percent)`.",
            "**Insert value** adds a trigger detail, variable or shared value to a text field.",
            "**Save result as** keeps an action's result in a variable for later steps. For example, save **Get battery status** as `battery`, then check `battery.percent`.",
            "If an action needs access the automation doesn't have yet, the editor shows a **Needs access** banner. Tap **Allow**."
        ),
        h("Unrecognised Lua"),
        p("Code the block editor can't show visually (for example `elseif` chains or functions) appears as a **Lua code** block. Your code is never changed or lost by switching views."),
        h("Testing steps"),
        table(
            "Run this step" to "Runs only that step. Steps that rely on earlier variables may fail, since those steps don't run.",
            "Run from here" to "Runs the step and everything after it, ignoring any If or loop around it.",
            "Run up to here" to "Runs the flow from the start and stops after this step, keeping the Ifs and loops around it.",
            "⚗ Test with a sample event" to "Runs the whole flow as if the trigger had just fired with details you type, e.g. a made-up message. See Testing."
        ),
        tip("Older flows may wrap their steps in an **Event handler** block (`events.on`). It's no longer needed, because the trigger at the top decides when the flow runs. Use **⋮ → Unwrap steps** to remove it. If a handler's event doesn't match the trigger, its steps never run, and a warning says so.")
    ), related = listOf("triggers", "lua", "data")),

    DocTopic("lua", "Building", "Lua editor", "Writing scripts: editor features and Lua basics", Icons.Outlined.Code, Accent.Lua, listOf(
        p("Autom8 runs **Lua 5.4** in a sandbox. Each run starts a fresh Lua environment, runs the whole script top to bottom, then stops. Use `storage` or `data` for anything that must survive between runs."),
        h("Editor features"),
        bullets(
            "**Smart Enter**: after `then`, `do`, `function(...)`, `else`, `repeat` or `{`, the next line is indented. If the block isn't closed yet, the matching `end` (or `until`, `}`, `end)`) is added below the cursor.",
            "**Auto-dedent**: typing `end`, `else`, `elseif` or `until` on its own line moves it back to the matching level.",
            "**Format** (the align-left icon) re-indents the whole script by its structure, using two spaces per level.",
            "**Completion** (✨ or while typing) suggests SDK functions, values and keywords, filtered by what the current argument expects.",
            "**Insert (+)** picks an action, app, shared value or other registered value and inserts valid code.",
            "The key bar provides hard-to-reach characters: `⇥` indent, `⇤` unindent, brackets, quotes, `==`, `~=`, `..`, `#` and `local`.",
            "**`--` comments or uncomments** the current line or every selected line. Comments are shown in grey italics; in the block view a comment becomes a **Note**.",
            "Completion shows a coloured badge for each kind: ƒ function, x variable, • field, {} namespace, ◆ value, ⌁ snippet. It knows the variables in your script, `event.` fields for the current trigger, the fields of SDK results (type `reply.` after `local reply = assistant.reply(...)`), and Lua's `string`, `math` and `table` libraries.",
            "Snippets such as `if`, `foreach`, `while`, `function` and `trycatch` insert a whole block with the cursor in the right place.",
            "**Check** compiles the script with the real Lua compiler and runs SDK checks. Warnings are underlined.",
            "Brackets and quotes close automatically."
        ),
        h("Lua in two minutes"),
        code("""
            -- Comments start with two dashes
            local count = 3                 -- numbers
            local name = "Sam"              -- text (strings)
            local ok = true                 -- booleans; nil means "no value"
            local list = {"a", "b", "c"}    -- lists start at index 1
            local person = {name = "Sam", age = 30}

            local greeting = "Hello, " .. name   -- join text with ..
            log.info(#list)                       -- # is the length: 3

            if count > 2 and ok then
              log.info("big")
            elseif count == 2 then
              log.info("two")
            else
              log.info("small")
            end

            for i = 1, 3 do log.info(i) end
            for index, value in ipairs(list) do log.info(value) end
            for key, value in pairs(person) do log.info(key) end

            local function double(n)
              return n * 2
            end
            log.info(double(21))
        """),
        table(
            "Not equal" to "`~=` (not `!=`)",
            "Text search" to "`string.find(text, \"word\", 1, true)` returns nil when not found",
            "Convert" to "`tostring(x)`, `tonumber(\"42\")`",
            "Errors" to "`local ok, err = pcall(function() ... end)` catches errors"
        ),
        h("Calling the SDK"),
        p("SDK functions take either a few positional arguments or one table of named options:"),
        code("""
            log.info("Hello")                                 -- positional
            notifications.post({title = "Hi", message = "Done"})  -- named options
            local battery = device.battery()                  -- returns a table
            if battery.percent < 20 then log.info("Low") end
        """),
        p("Fixed choices are **symbolic values** rather than strings, so typos are caught: `http.Method.POST`, `notifications.Priority.High`, `apps.Chrome`. Misspelled names raise an error instead of silently doing nothing."),
        h("Sandbox limits"),
        bullets(
            "No file, process, OS or Java access. The SDK is the only way to interact with the device.",
            "Each run has a time limit (default 120 s, up to 600 s in the automation's settings).",
            "Up to 1,000 SDK calls and 500 log calls per run; values passed to the SDK are limited to 4,096 entries per table.",
            "Share code between automations with a **module**: **New → New module**. It sits on the home screen with your automations and opens in the full editor. Load it anywhere with `local tools = require(\"MyModule\")` (spaces and capitals don't matter). It never runs by itself."
        )
    ), related = listOf("sdk", "blocks", "data")),

    DocTopic("language", "Building", "Lua language guide", "Text, maths, randomness, bitwise, tables, waiting and logging", Icons.Outlined.MenuBook, Accent.Lua, listOf(
        p("Autom8 runs Lua 5.4 with a few additions that make everyday scripts shorter. Everything here works in the Lua editor and inside Lua fields in the block editor."),
        h("Text"),
        p("Quote text with `\"…\"` or `'…'`. Join pieces with `..`, or use **text with values**: backticks with `{…}` around any variable or expression. Tables inside braces are shown as JSON."),
        code("""
            local name = "Sam"
            log.info(`Hi {name}, you have {count + 1} new messages`)
            log.info(`Battery: {device.battery().percent}%`)
            log.info(`Use \{ and \} for literal braces`)
        """),
        p("Write text over several lines with three quotes on each side. A line break straight after the opening quotes is ignored:"),
        code("""
            local prompt = $TQ
            You are a helpful assistant.
            Reply in one short sentence.
            $TQ
        """),
        tip("In the editor, typing a quote adds its pair. Deleting the opening quote removes the empty closing one; deleting the closing quote keeps the opening one. Typing a third quote makes a multi-line block."),
        table(
            "s:upper() · s:lower()" to "Change case",
            "s:len() · #s" to "Length",
            "s:sub(2, 5)" to "Part of the text (positions start at 1)",
            "string.split(s, \",\")" to "Split into a list",
            "string.trim(s)" to "Remove spaces at both ends",
            "string.startsWith(s, \"Hi\") · string.endsWith(s, \"!\")" to "Check the start or end",
            "string.contains(s, \"word\")" to "Plain-text search (no patterns)",
            "string.replace(s, \"cat\", \"dog\")" to "Replace plain text everywhere",
            "string.join(list, \", \")" to "Join a list into text",
            "string.capitalize(s)" to "First letter upper-case",
            "string.padStart(s, 5, \"0\")" to "Pad to a length",
            "string.format(\"%.1f%%\", x)" to "Format numbers"
        ),
        h("Numbers and maths"),
        p("Operators: `+ - * /`, `//` (whole division), `%` (remainder), `^` (power). Compare with `== ~= < <= > >=`."),
        table(
            "math.floor(x) · math.ceil(x)" to "Round down / up",
            "math.round(x, places)" to "Round to the nearest (optionally to decimal places)",
            "math.clamp(x, min, max)" to "Keep a value in range",
            "math.min(a, b) · math.max(a, b)" to "Smallest / largest",
            "math.abs(x) · math.sign(x)" to "Absolute value / -1, 0 or 1",
            "math.sqrt(x) · math.pi" to "Square root / π",
            "math.lerp(a, b, t)" to "Blend from a to b (t from 0 to 1)",
            "math.map(x, 0, 100, 0, 1)" to "Rescale from one range to another",
            "tonumber(\"42\") · tostring(42)" to "Convert between text and numbers"
        ),
        h("Randomness"),
        code("""
            local roll = random.int(1, 6)          -- whole number, both ends included
            local x = random.number(0, 1)          -- decimal
            if random.chance(0.25) then log.info("1 in 4") end
            local pick = random.choice({"red", "green", "blue"})
            random.shuffle(list)                   -- in place
            local three = random.sample(list, 3)   -- three different items

            local rng = Random.new(42)             -- repeatable sequence
            log.info(rng:NextInteger(1, 10), rng:NextNumber())
        """),
        p("`math.random` also works and is seeded at the start of each run."),
        h("Bitwise operations"),
        p("Lua 5.4 has bitwise operators on integers: `&` (AND), `|` (OR), `~` (XOR), `~x` (NOT), `<<` and `>>`. The `bit32` library offers the same as functions, plus helpers for bit fields:"),
        table(
            "bit32.band(a, b) · bor · bxor · bnot" to "AND, OR, XOR, NOT",
            "bit32.lshift(x, n) · rshift · arshift" to "Shift (arshift keeps the sign)",
            "bit32.btest(a, b)" to "True if any bits are shared",
            "bit32.extract(x, field, width)" to "Read bits",
            "bit32.replace(x, v, field, width)" to "Write bits",
            "bit32.countlz(x)" to "Count leading zero bits"
        ),
        code("""
            local flags = 0
            flags = flags | (1 << 2)               -- set bit 2
            if flags & (1 << 2) ~= 0 then log.info("bit 2 is on") end
        """),
        h("Tables (lists and records)"),
        code("""
            local list = {"a", "b", "c"}
            table.insert(list, "d")
            log.info(#list, table.find(list, "b"))   -- 4  2
            local person = {name = "Sam", age = 30}
            for key, value in pairs(person) do log.info(key, value) end
            local copy = table.clone(person)
        """),
        p("Also: `table.remove`, `table.sort`, `table.concat`, `table.clear`, `table.count` (keys in any table), `table.keys`, `table.create(n, value)`."),
        h("Waiting"),
        p("`wait(seconds)` (or `task.wait`) pauses the run and returns how long it waited. Stopping an automation interrupts a wait. Waits count toward the run's time limit."),
        h("Logging and printing"),
        p("`log.info`, `log.debug`, `log.warn` and `log.error` take **any number of values**, joined with spaces. Tables are shown as JSON. `print` is the same as `log.info`."),
        code("""
            log.info("Battery:", device.battery().percent, "%")
            log.warn("Unexpected reply", reply)
        """),
        h("Types"),
        p("`type(x)` gives the Lua type (`\"string\"`, `\"number\"`, `\"table\"`…). `typeof(x)` also names Autom8 values such as symbolic values and assets."),
        h("Comments"),
        p("`--` comments to the end of the line; `--[[ … ]]` spans several lines. Use the `--` key on the editor's key bar to comment or uncomment selected lines.")
    ), related = listOf("lua", "input", "blocks")),

    DocTopic("input", "Features", "Asking for input", "Ask the user for text, numbers, choices, photos, audio or files", Icons.Outlined.QuestionAnswer, Accent.Trigger, listOf(
        p("`input.ask` asks you something and waits for the answer. If Autom8 is open, the question appears straight away as a sheet in the app. Otherwise it's a notification: short answers can be typed into it, everything else opens an answer sheet."),
        code("""
            local name = input.ask({prompt = "What's your name?"})
            local n = input.ask({prompt = "How many?", kind = input.Kind.Number})
            local ok = input.ask({prompt = "Send it?", kind = input.Kind.YesNo})
            local mood = input.ask({prompt = "Mood?", kind = input.Kind.Choice, choices = {"Good", "Okay", "Bad"}})
            local photo = input.ask({prompt = "Take a picture of the receipt", kind = input.Kind.Photo})
            if photo then ai.chat({prompt = "What's the total?", images = {photo}}) end
        """),
        table(
            "Text · Number" to "Typed answer (numbers are checked)",
            "YesNo" to "true or false",
            "Choice" to "One of `choices` (up to 3 show as notification buttons)",
            "Image · Photo" to "Pick an image, or take a photo with the camera",
            "Audio" to "Record from the microphone or pick an audio file",
            "Video · File" to "Pick a video or any file",
            "Any" to "Let the person choose what to send"
        ),
        p("Images, audio, video and files are saved as **assets** and returned as an asset value you can pass to other functions, such as `audio.play`, `ai.chat` images or `tts.cloneVoice`."),
        p("The answer is `nil` when the question is skipped or nobody answers within `timeout` seconds (default 10 minutes). Needs notifications to be allowed."),
        tip("In the block editor, use **Ask for input** from the Basics section; it stores the answer in a variable.")
    ), related = listOf("assets", "language")),

    DocTopic("agent", "Building", "Screen agent", "Let AI operate an app or the whole phone for you, in the background", Icons.Outlined.SmartToy, Accent.Ai, listOf(
        h("Tools: calls, messages, automations and more"),
        p("Besides tapping, the agent can use Autom8 itself: phone people, send texts and WhatsApp messages, look up contacts, set alarms and timers, read and add calendar events, post notifications, run your automations, fire custom triggers, play/pause media and more. It picks a tool when that's quicker than going through an app. Add your own with `tools`:"),
        code("""
            agent.run({
              task = "Find my next shift in UKG Pro and text it to Sam",
              open = apps.UKGPro,
              tools = {
                "phone.call",                                -- a built-in one by name
                {name = "log_shift", description = "save the shift {start, end}",
                 run = function(args) storage.set({key = "shift", value = args}) end},
              },
            })
        """),
        p("`tools = false` turns them off; `tools = {replace = true, …}` uses only yours. Tools need the same access as calling them in code (e.g. Phone calls)."),
        p("`agent.run` does a task by itself: it reads the app's own elements (buttons, text, fields, lists), looks at a screenshot, asks your AI for one action, does it, and repeats until done. It returns the AI's answer."),
        code("""
            local answer = agent.run({
              task = "Check my next shift in the Rota app",
              app = apps.Rota,            -- optional: stay inside one app
              profile = ai.profiles.Gemini, -- optional: your first cloud profile
            })
            return answer
        """),
        p("With **Shizuku** it works on a hidden background screen, so you can keep using your phone. Autom8 shows a “working” pill and a notification: **Watch** it live, **Take over** (touch the live view to control the app yourself), **Hand back**, or **Stop**. Without Shizuku, or with `background = false`, it uses the real screen."),
        table(
            "agent.run({task, app, open, apps, profile, background, maxSteps, screenshot, delay, extraRules, onStep})" to "The whole loop. `app` keeps it inside one app; `open` opens an app first without limiting it; `apps` lists apps the AI can open by name. `onStep(step, action, screen)` can log or return false to stop.",
            "Record & replay" to "Settings → Screen agent → Record a task: do it once yourself, then agent.replay(\"name\") repeats it in the background without the AI (fast and free). Give task = \"…\" so the AI takes over if the app changed.",
            "Skills & memory" to "After a successful run the agent remembers the path that worked (per app and task) and follows it next time. It can also save notes with its remember action; see them in Settings → Screen agent, or use agent.memory.add(apps.X, \"tip\").",
            "agent.check({task, …})" to "Runs a task and notifies you only when the answer changes. Pair it with an Every… trigger (e.g. every 6 hours) for scheduled checks. agent.changed(key, value) does the comparison for any value.",
            "Guardrails" to "On by default (Settings → Screen agent → Guardrails). Before a tap or typing that falls under payments and purchases, accounts and security, or personal details, the agent asks you first, every time. Messages and posts, deleting and calls ask only when the task didn't ask for them. Nobody answering counts as no. Each one can be switched off, or all of them; with them off the agent decides by itself, so only do that for tasks you trust.",
            "Stop and Take over" to "While the agent works, a small bar with Stop and Take over is drawn over other apps (not inside Autom8, which has its own controls). Take over pauses it so you can use the screen; Hand back lets it carry on. By default the bar is left out of the agent's screenshots and its taps pass through it; Settings → Screen agent → On-screen buttons changes that and where it sits.",
            "Screen-off runs" to "If the phone is asleep when a background run starts, it stays dark and locked while the agent works (ui.background({screenOff = false}) to wake it instead).",
            "agent.help(question) · ui.askForHelp({question})" to "Ask you for help and wait. When stuck (or needing a sign-in or a decision) the agent does this by itself: a notification opens the live view, you take over, then hand back with an optional note. `help = false` turns it off.",
            "Sign-in checks" to "Android only lets the app in front on your real screen use the fingerprint sensor (it cancels checks from apps out of sight). So when one is needed, the agent brings the app to your screen just for the check, re-opens the prompt and tells you; as soon as it succeeds the app goes back to the background and the agent carries on (nothing to press). For fully hands-free runs, switch the app to password sign-in and give the agent `secrets = {\"work.password\"}`: it types it with type_secret and the AI only ever sees the name",
            "agent.open(app or \"name\")" to "Open an app directly by value or name (forgiving: \"UKG Pro\", \"ukgpro\" and the package all work).",
            "agent.look({screenshot})" to "What's on screen: app, elements, outline (and a screenshot).",
            "agent.find(text) · agent.tapText(text) · agent.waitFor(text, seconds)" to "Simple steps without AI.",
            "agent.decide({task, screen, history})" to "Ask the AI for the next action without doing it.",
            "agent.act(action, {app})" to "Do one action table: tap, long_press, type, scroll, tap_point, back, home, open_app, wait.",
            "ui.elements · ui.tapElement · ui.type · ui.scroll · ui.swipe" to "The low-level pieces agent.* is built from."
        ),
        tip("The background screen has no home screen or app drawer, so the agent opens apps by name. Give it `open = apps.X` (or `apps = {...}`) when you know which app it needs; that's faster and more reliable than finding it."),
        tip("Needs Autom8 UI automation on (Settings → Accessibility) and an AI profile that can see images. `screenshot = false` works with text-only models and is faster.")
    ), related = listOf("ai", "shizuku", "functions")),

    DocTopic("triggers-more", "Building", "Trigger settings", "Every X, times, places, Wi-Fi, Bluetooth, calendar, webhooks and more", Icons.Outlined.Bolt, Accent.Trigger, listOf(
        p("Pick a trigger, then set its options (tap ⚙ on the trigger at the top of a flow). Time, place, connection, call and webhook triggers run through the background engine, so keep it on."),
        table(
            "Every…" to "Any number of minutes, hours or days (1 minute at least). Android may delay a run by a few minutes while the phone is idle.",
            "At a time of day" to "HH:MM, every day or on chosen days.",
            "Sunrise · Sunset" to "With an offset in minutes; uses your last known location.",
            "Before a calendar event · Calendar event starts" to "Minutes before, and optionally only events whose title contains a word (like “shift”). event.title, event.start, event.event.",
            "Arrive at / Leave a place" to "“Use where I am now”, a name and a radius. Needs location “all the time”.",
            "Wi-Fi · Bluetooth · Headphones" to "Optionally a particular network or device name. event.ssid / event.device.",
            "Phone ringing · answered · ended" to "On Call ended: event.missed, and event.number and event.name for who it was (needs call log access).",
            "App closed · Text appears on screen" to "Optionally one app; the text trigger fires when the text appears (Autom8 UI automation).",
            "Shake · Face down · Face up" to "Motion gestures.",
            "NFC tag" to "Write autom8://tag/<name> onto a sticker with any NFC writer app; event.tag.",
            "Webhook" to "Each automation gets a private ntfy.sh topic: POST text to it from anywhere (scripts, IFTTT, Home Assistant). event.text."
        )
    ), related = listOf("triggers", "reliability")),

    DocTopic("reliability", "Building", "Retries, alerts and limits", "Try again on failure, get notified, and set battery/data budgets", Icons.Outlined.Shield, Accent.Note, listOf(
        p("In an automation's settings (⚙ in the editor) under **Reliability & limits**:"),
        bullets(
            "**If it fails, try again** up to 5 times. The first retry waits the delay you set; each later one waits twice as long.",
            "**Notify me when it fails** (after the last try). The notification opens Activity.",
            "**Only run automatically when** the battery is above a level (or it's charging), when charging, or on Wi-Fi.",
            "**Max runs/day** and **max data MB/day**. Skipped runs show in Activity with the reason.",
            "Runs you start yourself (Run, tests, other automations) aren't limited."
        )
    ), related = listOf("testing")),

    DocTopic("debugging", "Building", "Debugging and versions", "Step through a script and go back to earlier versions", Icons.Outlined.BugReport, Accent.Lua, listOf(
        p("**Debug (step through)** in the editor's ⋮ menu runs the automation for real but pauses before each line: you see the line, the variables and the log. **Step** runs one line, **Continue** runs until a `breakpoint()` line or the end, **Stop** ends it."),
        code("""
            local shifts = calendar.events({days = 7, match = "shift"})
            breakpoint()   -- Continue stops here
            log.info(#shifts)
        """),
        p("**Version history** (⋮ menu) keeps the last 30 versions of each automation, saved automatically as you edit. Open one to read it, then Restore (your current version is saved first).")
    ), related = listOf("testing", "lua")),

    DocTopic("integrations", "Features", "Calendar, contacts and other services", "Read and write your calendar, look up contacts, reach other services", Icons.Outlined.CalendarMonth, Accent.Data, listOf(
        code("""
            -- Add your next shift to the calendar (once)
            local shift = automations.run({automation = automations.CheckShift}).result
            calendar.add({title = "Work", start = "2026-11-16 11:00", ["end"] = "2026-11-16 17:00"})

            for _, e in ipairs(calendar.events({days = 3})) do log.info(e.title, e.start) end
            local sam = contacts.find("Sam")[1]
            webhook.send({topic = "my-other-phone", text = "Leaving work"})
        """),
        bullets(
            "Calendar and contacts need their permissions (Settings → Permissions) and the Calendar / Contacts access in the automation.",
            "Times can be numbers (milliseconds, like time.now()) or text like \"2026-11-16 11:00\".",
            "Google Sheets: deploy a Google Apps Script web app that appends rows, and call its URL with http.request (or webhook.send to a topic it listens to)."
        )
    ), related = listOf("web", "triggers-more")),

    DocTopic("chaining", "Building", "Automations calling automations", "Run one automation from another and chain their results", Icons.Outlined.AccountTree, Accent.Logic, listOf(
        p("Every automation is available as `automations.Name`. `automations.run` runs it right away and waits; whatever it `return`s comes back as `result` (tables stay tables), so you can chain them."),
        code("""
            local shift = automations.run({automation = automations.CheckShift}).result
            local summary = automations.run({automation = automations.Summarise, input = shift}).result
            notifications.post({title = "Next shift", message = summary})
        """),
        bullets(
            "The called automation reads what you pass as `event.input` (and `event.caller` is your automation's name).",
            "It runs with **its own** access settings, so give each automation only what it needs.",
            "If it fails, your run stops too; pass `stopOnError = false` to get `{ok = false, error = …}` instead.",
            "`automations.start` runs one in the background without waiting. Calls can nest up to 5 deep."
        ),
        h("automations.run or “Another automation finishes”?"),
        table(
            "`automations.run`" to "Inside your script, right now. Your run waits for it and gets its result back; if it fails, yours stops too (unless `stopOnError = false`).",
            "Another automation finishes (trigger)" to "Set on the automation that comes next. It starts after the first one has finished, as a run of its own with its own entry in Activity, and only for the outcome you picked. The first one doesn't know or wait."
        )
    ), related = listOf("functions", "language", "triggers")),

    DocTopic("graphics", "Features", "Graphics: 2D, 3D and HTML", "Draw, render 3D scenes and show them live", Icons.Outlined.ViewInAr, Accent.Ai, listOf(
        p("`render` turns code into pictures. Each render becomes an image asset you can show, send, share, put in a notification or give to an AI. `render.show` displays things full screen."),
        h("2D drawing"),
        code("""
            local card = render.draw({width = 800, height = 400, background = {from = "#14171c", to = "#2a2140", angle = 45}, shapes = {
              {type = "circle", x = 160, y = 200, r = 110, fill = {from = "#8e7cf0", to = "#3fb6a8"}},
              {type = "text", text = "Battery", x = 320, y = 120, size = 44, color = "#ffffffaa"},
              {type = "text", text = `{device.battery().percent}%`, x = 320, y = 180, size = 96, bold = true},
              {type = "arc", x = 160, y = 200, r = 130, start = -90, sweep = 3.6 * device.battery().percent, stroke = "#3fb6a8", width = 14},
            }})
            notifications.post({title = "Battery", message = "", image = card})
        """),
        table(
            "rect" to "x, y, w, h, radius, fill, stroke, width",
            "circle · ellipse" to "x, y, r (or rx, ry), fill, stroke",
            "line · path · polygon" to "x1, y1, x2, y2 · points = {{x, y}, …}, closed, smooth",
            "arc" to "x, y, r, start, sweep (degrees)",
            "text" to "text, x, y, size, color, bold, font (sans, serif, mono), align, maxWidth",
            "image" to "asset, x, y, w, h",
            "Any shape" to "opacity, rotate (degrees). Colours: names or #RRGGBB / #RRGGBBAA. Fills can be gradients {from, to, angle}."
        ),
        h("3D scenes"),
        code("""
            local scene = {
              camera = {position = {3, 2.5, 4}, lookAt = {0, 0.5, 0}},
              objects = {
                {shape = "torusKnot", position = {0, 1, 0}, color = "#8e7cf0", metalness = 0.6, roughness = 0.25, spin = {0, 40, 0}},
                {shape = "plane", size = 10, color = "#23262c"},
                {shape = "label", text = "Autom8", position = {0, 2.2, 0}},
              },
            }
            local picture = render.scene(scene)          -- an image
            render.show({title = "3D", scene = scene})  -- live: drag to orbit, pinch to zoom
        """),
        bullets(
            "Shapes: box, sphere, cylinder, cone, torus, torusKnot, capsule, plane, ring, tetrahedron, octahedron, icosahedron, dodecahedron, label, line (points), group (children).",
            "Models: `{shape = \"model\", asset = assets.Robot}` with .glb, .gltf, .obj or .stl assets (scaled to fit; `fit = 3` for bigger).",
            "Materials: color, metalness, roughness, opacity, emissive, wireframe, flat, texture = an image asset.",
            "Place with position, rotation (degrees) and scale. Animate live views with spin = {x, y, z} degrees per second, bob = height, or autoRotate = true on the scene.",
            "Scene options: camera (position, lookAt, fov, orthographic), lights (ambient, hemisphere, directional, point, spot), shadows, grid, axes, fog, background or transparent."
        ),
        h("HTML and Markdown"),
        p("`render.html({html = …})` turns HTML and CSS into an image (great for styled cards and tables). `render.show({html = …})` shows a live, interactive page, so scripts, canvas and WebGL work too. `render.show({markdown = …})` shows formatted text, such as an AI answer."),
        tip("Renders are kept as the asset `Render` (replaced each time) unless you give `name = \"Something\"`.")
    ), related = listOf("assets", "saving")),

    DocTopic("overlays", "Features", "Drawing over the screen", "Effects, particles, physics and interactive pages on top of every app", Icons.Outlined.AutoAwesome, Accent.Ai, listOf(
        p("Draw on top of whatever app is open. Needs Autom8 UI automation (or \"Display over other apps\") and **Screen control** access."),
        h("Effects"),
        code("""
            overlay.effect({kind = "confetti"})
            overlay.effect({kind = "fireworks", seconds = 6})
            overlay.effect({kind = "text", options = {text = "Shift at 9am", color = "#f2bf6c", size = 56}})
            overlay.effect({kind = "emoji", options = {emoji = "🎉", count = 40}})
        """),
        p("Kinds: confetti, fireworks, snow, hearts, emoji, burst, ripple, text. Touches pass straight through effects."),
        h("Your own animations, particles and physics"),
        p("`overlay.show` runs your JavaScript in a full-screen transparent page. It has `fx` (particles, `fx.loop` for your own animation, `fx.physics()` for real physics with dragging and flicking) and `autom8` (talk to Lua). With `touch = true` it's interactive: it takes all touches and shows a ✕ to close."),
        code("""
            local o = overlay.show({touch = true, script = [[
              const world = fx.physics({gravity: 1})
              for (let i = 0; i < 15; i++) world.ball({r: 20 + i})
              world.text("Drag me", {size: 56, report: true})
              autom8.on(msg => fx.text(msg.say))
            ]]})
            overlay.send({id = o.id, data = {say = "Hello from Lua"}})
            while true do
              local e = overlay.wait({id = o.id})
              if not e or e.type == "closed" then break end
              if e.type == "drop" then log.info(`Dropped {e.data.name} at {e.data.x}, {e.data.y}`) end
            end
        """),
        table(
            "fx.confetti / fireworks / snow / hearts / emoji(ch) / burst(x, y) / ripple(x, y) / text(t)" to "Particle effects; each takes options like count, colors, x, y, size, seconds.",
            "fx.physics({gravity, walls})" to "A physics world: world.ball({x, y, r, color, bounce}), world.box({w, h}), world.text(\"Hi\", {size}), world.push(body, fx, fy), world.clear(). Fixed bodies: fixed = true.",
            "fx.loop(function(dt) … end)" to "Called every frame to draw your own things (the canvas context is the page's).",
            "autom8.send(type, data) → overlay.wait" to "Events to Lua. Built in: ready, tap {x, y}, grab, drop, collide (bodies with report = true), error, closed.",
            "autom8.on(fn) ← overlay.send" to "Data from Lua."
        ),
        tip("Overlays a run opens close when it ends, unless you pass keep = true or seconds. html = \"…\" adds your own HTML (with scripts) under the effects.")
    ), related = listOf("graphics", "phone")),

    DocTopic("clockalarms", "Features", "Your existing alarms", "Read and switch the alarms you already have in Samsung Clock, including whole groups", Icons.Outlined.Alarm, Accent.Device, listOf(
        p("Android doesn't let apps read or switch another app's alarms, so `clock.*` does it through the Clock app's screen (on the hidden screen with Shizuku, so your phone isn't taken over). Needs **Screen control** access."),
        code("""
            local groups = clock.groups()                    -- {{name = "Work", on = 0, off = 68}}
            local work = clock.alarms({group = "Work"})      -- {{time = "05:15", hour = 5, minute = 15, on = false, when = "Sat, 14 Nov"}, …}
            clock.setGroup({name = "Work", on = false})      -- the group's Turn all off button
            -- Turn on just the ones you need, and every other Work alarm off:
            clock.setAlarms({group = "Work", times = {"05:15", "05:30"}, on = true, others = false})
            -- …but leave these alone (say, a later shift's alarms):
            clock.setAlarms({group = "Work", times = {"05:15"}, on = true, others = false, keep = {"13:00", "13:15"}})
            log.info(alarms.next())                          -- the next alarm that will ring, from any app
        """),
        tip("Reading a big group (68 alarms) takes about a minute. alarms.set still makes new alarms.")
    ), related = listOf("phone", "agent")),

    DocTopic("sensors", "Features", "Sensors, motion & effects", "Accelerometer, gyroscope, tilt, light and more; particles and physics that move with the phone", Icons.Outlined.Sensors, Accent.Device, listOf(
        p("`sensors.read`, `sensors.sample` and `sensors.waitFor` use the phone's built-in sensors: accelerometer, gyroscope, gravity, linear (motion without gravity), rotation (pitch / roll / azimuth), magnetometer, light, proximity, pressure, temperature, humidity and steps."),
        code("""
            local r = sensors.read("rotation")            -- {pitch, roll, azimuth} in degrees
            if sensors.waitFor({type = "linear", above = 15, seconds = 30}) then overlay.effect({kind = "fireworks"}) end
            if sensors.read("light").value < 5 then log.info("It's dark in here") end
        """),
        p("Effects for `overlay.effect` (combine with commas): confetti, fireworks, snow, hearts, sparkles, stars, rain, storm, bubbles, petals, leaves, balloons, fireflies, embers, matrix, shower, vortex, aura, glitter, warp, notes, steam, raincloud, orbs, orbit, plus any feeling (`overlay.mood`). Add `tilt = true` and they fall towards the real ground as you tilt the phone."),
        code("""
            overlay.effect({kind = "confetti", options = {tilt = true}, seconds = 8})
            overlay.mood({emotion = "love", intensity = 3})
            -- Physics you can tip around: balls roll to whichever side is down; shake to scatter them
            overlay.show({sensors = true, touch = true, script = [[
              const w = fx.physics({tilt: true})
              for (let i = 0; i < 20; i++) w.ball({r: 18 + i})
              fx.onShake(() => w.bodies.forEach(b => w.push(b, (Math.random() - .5) * .2, -.2)))
            ]]})
        """),
        tip("In your own pages: fx.sensors() starts them; fx.sensor has ax, ay, az, gx, gy, gz, pitch, roll, azimuth, tiltX, tiltY; fx.onSensor(fn) and fx.onShake(fn) (also sent to Lua as a \"shake\" event)."),
    ), related = listOf("phone")),

    DocTopic("notifactions", "Features", "Acting on notifications", "Reply, press buttons, open, dismiss or snooze other apps' notifications", Icons.Outlined.MarkChatRead, Accent.Messages, listOf(
        p("With Notification access on, automations can act on what other apps show, without opening them. A **Notification received** trigger gives you `event.key` (and `event.canReply`, `event.actions`); `notifications.list()` gives every notification showing now."),
        code("""
            -- Auto-reply while driving
            if event.canReply and device.state().car then
              notifications.reply({key = event.key, text = "Driving, I'll get back to you soon"})
            end
            -- Tidy up: mark WhatsApp messages read, clear a noisy app
            notifications.press({key = event.key, button = "Mark as read"})
            notifications.dismissAll({app = apps.Shopping})
            notifications.snooze({key = event.key, minutes = 60})
        """),
    ), related = listOf("messages")),

    DocTopic("limits", "Features", "Conditions, budgets & tiles", "Only run when…, AI spending limits, Insights and Quick Settings tiles", Icons.Outlined.Rule, Accent.Logic, listOf(
        p("**Only when…** (automation settings): conditions every automatic run must meet: time of day, days, a named Wi-Fi, mobile data, no internet, charging, battery above / below, screen on, headphones, VPN, ringer mode, Do Not Disturb, or a shared value. Choose whether all or any must match, or reverse one. When they aren't met the run quietly doesn't happen."),
        p("**Only if still true after…**: give it a number of minutes and, when the trigger fires and the conditions are met, the automation waits that long, looks again and runs only if they are still met (with the event from when it fired). If the trigger fires again meanwhile, the wait starts over. 0 turns it off. The wait carries on even if the phone restarts Autom8."),
        p("**AI budget** (automation settings): a daily and / or monthly limit in dollars. Over it, the automation carries on with free models (on device, or your Gemini app), or its AI steps stop, your choice. Costs are estimated from list prices."),
        p("**Insights** (Activity → Insights): runs, success rate, a runs-per-day chart, average time and the most common error, overall and per automation, for today, 7 or 30 days."),
        p("**Quick Settings tiles**: pick a tile (1–5) in an automation's settings; tapping it in the pull-down panel runs the automation, or switches it on and off."),
    ), related = listOf("phone")),

    DocTopic("context", "Features", "The moment & Worth knowing", "Decide by what's going on right now, and leave things worth knowing without a notification", Icons.Outlined.TipsAndUpdates, Accent.Logic, listOf(
        Doc.H("The situation right now"),
        Doc.P("context.now() gives the moment in one table, so a script can decide what fits without asking a dozen things. Nothing is switched on to answer it: it's what the phone already knows."),
        Doc.Code("local now = context.now()\nif now.doNotDisturb then return end\nif now.place == \"Work\" and now.partOfDay == \"morning\" then\n  speech.say(\"Morning. \" .. (now.next and (now.next.what .. \" at \" .. now.next.time) or \"Nothing booked.\"))\nend"),
        Doc.Table(listOf("partOfDay, hour, minute, weekday, weekend" to "morning / afternoon / evening / night, and the clock", "screenOn, locked" to "Whether the phone is in use", "battery, charging, powerSave" to "Power",
            "headphones, musicPlaying" to "What you're hearing through", "doNotDisturb" to "Whether Do Not Disturb is on", "wifiName, place" to "The Wi-Fi, and the saved place you're at when a recent position is known",
            "next" to "{what, time, minutes}: the next alarm or calendar event", "btw" to "The thing most worth knowing right now, if there is one")),
        Doc.H("Worth knowing"),
        Doc.P("Some things are worth knowing but not worth a notification. They wait under Worth knowing on the Automations screen. Autom8 leaves its own (an automation that keeps not finishing, one you keep running by hand at the same hour, a battery that won't last the night), and your automations can too."),
        Doc.Code("btw.add(\"The bins go out tonight\", {key = \"bins\", hours = 12})\nbtw.add(\"Rain from 4 pm\", {key = \"rain\", hours = 6, open = true})   -- tapping it opens this automation\nbtw.remove(\"bins\")"),
        Doc.Bullets(listOf("Adding the same key again replaces what was there, and it's said again even if the old one was waved away.", "It goes by itself after its hours (24 unless you say).", "btw.list() returns everything there is to mention right now, including Autom8's own.", "Turn off the assistant's mentions in Add-ons → Assistant → Does things for you.")),
        Doc.Tip("A notification says “look now”. A by-the-way says “next time you're here”. Use it for things that can wait until you'd see them anyway.")
    ), listOf("limits", "notifications")),
    DocTopic("vpn", "Features", "VPN", "Check, connect and disconnect VPNs, and run automations when one goes up or down", Icons.Outlined.VpnLock, Accent.Web, listOf(
        p("`vpn.status()` tells you whether a VPN is up. `vpn.connect` / `vpn.disconnect` switch one and wait until it's done. **WireGuard**, **Tailscale** and **OpenVPN for Android** take commands directly (instant, no screen). Any other VPN app (Proton, Nord, Surfshark, Mullvad, your work VPN…) is switched through its own screen by the screen agent, on the hidden screen with Shizuku."),
        code("""
            if not vpn.status().connected then
              vpn.connect({app = apps.WireGuard, profile = "home"})   -- tunnel name
            end
            vpn.connect({app = apps.ProtonVPN})                       -- any VPN app, through its screen
            vpn.disconnect({app = apps.Tailscale})
            vpn.toggle({app = apps.WireGuard, profile = "home"})
        """),
        p("Triggers: **VPN connected** and **VPN disconnected** (Places & connections), for any VPN. Pair them with a Wi-Fi trigger to connect on public Wi-Fi and disconnect at home."),
        tip("WireGuard needs two switches once: Android Settings → Apps → Autom8 → Permissions → Additional permissions → Control WireGuard tunnels, and \"Allow remote control apps\" in WireGuard's settings."),
    ), related = listOf("phone", "agent")),

    DocTopic("phone", "Features", "Phone features", "Edge lighting, haptics, torch, media, Do Not Disturb, alarms and more", Icons.Outlined.PhoneAndroid, Accent.Device, listOf(
        code("""
            device.edgeLight({colors = {"#3fb6a8", "#8e7cf0"}, style = "flow", seconds = 5})
            device.vibrate({pattern = {100, 80, 100, 80, 400}})
            device.flashlight({enabled = true, level = 0.3})
            if device.state().headphones then media.play() end
            device.doNotDisturb("priority")
            alarms.timer({seconds = 600, label = "Tea"})
        """),
        table(
            "device.edgeLight" to "Glowing screen edges over any app: pulse, solid, flow or rainbow; colours, width, seconds, wake. Needs Autom8 UI automation on.",
            "device.vibrate" to "milliseconds, pattern (on/off ms), effect (click, double, heavy, tick), strength 0–1",
            "device.flashlight · device.flash" to "Torch on/off with brightness level · strobe a number of times",
            "device.wake · device.toast" to "Turn the screen on · show a short message bubble",
            "device.state" to "flashlight, wifi, wifiName, bluetooth, mobileData, airplaneMode, location, nfc, vpn, network, screenOn, locked, darkMode, autoRotate, brightness, battery, charging, powerSave, ringer, volume, doNotDisturb, headphones, musicPlaying, inCall, app, orientation, model, android",
            "device.doNotDisturb" to "off, priority, alarms or silent",
            "media.play · pause · toggle · next · previous · stop · nowPlaying" to "Control whatever is playing; nowPlaying gives title, artist, position. Uses notification access.",
            "clipboard.set · clipboard.get" to "Copy text. Android only lets the app in front read the clipboard, so get is usually empty in the background.",
            "alarms.set · alarms.timer" to "Set an alarm (hour, minute, days, label) or a timer in the Clock app"
        )
    ), related = listOf("device", "notifications")),

    DocTopic("functions", "Building", "Functions", "Reusable steps with inputs and a returned value", Icons.Outlined.Functions, Accent.Function, listOf(
        p("A **Function** block groups steps under a name so you can run them from several places. Its **inputs** become variables inside it, and a **Return** block gives a value back."),
        code("""
            local function greet(name)
              local message = `Hi {name}!`
              notifications.post({title = "Hello", message = message})
              return message
            end

            local sent = greet("Sam")
        """),
        bullets(
            "In blocks: add **Function** from Basics, put steps inside it, then use **Call function** wherever you need it. Call function lists the flow's functions and asks for each input.",
            "Keep the result with “Keep the returned value as”, then use it like any variable.",
            "Define a function above the places that call it. For functions shared between automations, put them in a Lua module and `require` it."
        )
    ), related = listOf("blocks", "language")),

    DocTopic("sdk", "Building", "SDK conventions", "How functions, values, results and errors work", Icons.Outlined.DataObject, Accent.Lua, listOf(
        p("Everything Autom8 can do is in one registry. The **API reference** tab lists every function with its parameters, result, required access and an example."),
        h("Symbolic values"),
        p("Choices like apps, HTTP methods and event types are registered values. They compare by identity: `event.app == apps.WhatsApp`. Each has `id`, `name` and `available` fields. For example, an app value is unavailable when the app isn't installed."),
        h("Results"),
        p("Functions return plain Lua values or tables. Results that Android can't confirm say so. For example `apps.launch` returns `{requested = true}`: the launch was requested, but Android may still block it in the background."),
        h("Errors"),
        p("Missing access, invalid arguments, network failures and timeouts **raise errors** that stop the run and appear in Activity. Catch them with `pcall` where recovery makes sense:"),
        code("""
            local ok, result = pcall(http.request, {url = "https://example.com"})
            if not ok then log.error("Request failed: " .. tostring(result)) end
        """),
        p("A web response with a non-2xx status is **not** an error: it returns `ok = false` with the real `status`.")
    ), related = listOf("lua", "access")),

    DocTopic("data", "Features", "Data & storage", "Remember values between runs and share them", Icons.Outlined.Storage, Accent.Data, listOf(
        p("Each run starts fresh, so ordinary variables are forgotten when it ends. To remember something, store it."),
        h("Private values"),
        p("Belong to one automation. No extra access needed. See and edit them in Data, under the automation's name."),
        code("""
            local runs = storage.increment("runs", 1)   -- atomic counter
            storage.set("lastSeen", time.now())
            local last = storage.get("lastSeen")         -- nil if never set
            storage.delete("lastSeen")
            log.info(storage.keys())
        """),
        h("Shared values"),
        p("Created in Data with a name and type (text, number, true/false, list or object). Any automation with **Shared data** access can read and update them, and their type is enforced. Updating one fires the **Shared data changes** trigger for other automations."),
        code("""
            local count = data.get(data.keys.Counter)
            data.increment(data.keys.Counter, 1)
            data.set(data.keys.Status, "Away")
        """),
        tip("Tap the copy icon on a shared value to copy its Lua reference."),
        h("JSON"),
        p("`json.encode(table)` turns a table into text; `json.decode(text)` reads it back. Stored values must be JSON-compatible: text, numbers, booleans, lists and tables, up to 128 KB each.")
    ), related = listOf("lua", "triggers")),

    DocTopic("assets", "Features", "Assets", "Sounds, images, text, video and documents your automations can use", Icons.Outlined.PermMedia, Accent.Speech, listOf(
        p("Import files in **Data → Assets**. Each becomes a value like `assets.Chime` that you can pick in block forms or type in Lua. Press and hold an asset for options; open one to preview it, rename it and copy ready-made snippets."),
        h("What you can do with them"),
        table(
            "Sounds" to "Play an alert with `audio.play({asset = assets.Chime})`; **clone a voice** from a clip for speech; share a voice note to a chat.",
            "Images" to "Show a picture in a notification (`image = assets.Photo`), set the wallpaper by time or weather, send it to WhatsApp or Discord with `apps.share`, or ask a vision AI about it with `ai.chat({… images = {assets.Photo}})`.",
            "Screenshots" to "`ui.screenshot()` saves the screen as a new image asset. Ask AI what's on screen, or keep a visual log.",
            "Text" to "AI personas and prompts (`instruction = assets.read(assets.Persona)`), canned replies, lists to pick from at random, JSON settings (`json.decode(assets.read(assets.Config))`), CSV data.",
            "Video" to "Share it to an app or play its sound.",
            "Documents & other files" to "Upload to a web service (`http.request({endpoint = …, file = assets.Report})`) or share to an app."
        ),
        code("""
            -- Trigger: Charger connected
            audio.play({asset = assets.Chime, volume = 60})
            notifications.post({title = "Charging", message = "Topping up", image = assets.Battery})
        """),
        h("Cloning a voice"),
        bullets(
            "Settings → Speech → **Clone a voice** (or press and hold a sound asset).",
            "Choose about 10 seconds of one person speaking clearly. Longer clips are trimmed and silence is removed.",
            "Check the words: tap **Transcribe automatically** or type them. The model needs the exact words.",
            "Use it anywhere as `tts.voices.Name`, e.g. `tts.speak({text = \"Hi\", engine = tts.Engine.Audio8, voice = tts.voices.Name})`. Automations can clone too with `tts.cloneVoice`.",
            "Cloning needs a one-off ~420 MB add-on download. Only clone your own voice or one you have permission to use."
        ),
        tip("Sharing opens the other app's send screen; Android doesn't let apps send in the background. Add `ui.clickText(\"Send\")` (Screen control) to finish automatically.")
    ), related = listOf("data", "speech", "ai")),

    DocTopic("saving", "Features", "Saving things", "Keep generated speech, answers, text, downloads and more as assets", Icons.Outlined.Save, Accent.Data, listOf(
        p("Many things an automation makes are temporary. `assets.save` keeps them as an **asset** (`assets.Name`) you can play, send, share, read or export later."),
        code("""
            local speech = tts.synthesize({text = "Good morning!", engine = tts.Engine.Audio8})
            assets.save({value = speech, name = "Greeting"})        -- a sound
            audio.play(assets.Greeting)

            assets.save({value = reply.text, name = "LastReply"})   -- text
            assets.save({value = {city = "Leeds", temp = 12}, name = "Weather"})  -- a table, as JSON
            local photo = input.ask({prompt = "Snap the receipt", kind = input.Kind.Photo})
            assets.save({value = photo, name = "Receipt", replace = true})
        """),
        table(
            "assets.save" to "Speech results, assets (recordings, photos, screenshots), text, numbers or tables. `replace = true` overwrites the asset with the same name; `format = \"md\"` or \"csv\"… sets the text file type.",
            "assets.append" to "Add a line to a text asset, creating it if needed. Good for journals and CSV logs.",
            "assets.download" to "Save a file from the web (needs Network access).",
            "assets.export" to "Copy an asset to the phone's Downloads, Music, Pictures, Movies, Documents or Recordings folder (in an Autom8 subfolder) so other apps and your computer can see it.",
            "assets.rename · assets.delete" to "Tidy up."
        ),
        p("Ideas: keep a daily AI summary as a text file, collect voice notes and their transcripts, save a screenshot when something changes, download the day's image, build a CSV of battery or step counts, or keep the best AI-generated speech to replay without regenerating it."),
        tip("To remember small values (counts, flags, settings) between runs, use `storage.set` / `storage.get` or shared Data values instead.")
    ), related = listOf("assets", "data", "speech")),

    DocTopic("access", "Features", "Access & permissions", "Why each automation asks for access, and Android permissions", Icons.Outlined.Shield, Accent.Device, listOf(
        p("Autom8 has two layers of permission:"),
        bullets(
            "**Android permissions** are granted once to the Autom8 app, in Settings → Permissions. Examples: notification access, usage access, camera for the flashlight.",
            "**Automation access** is granted per automation, in its settings (sliders icon). An automation can only use what you've allowed, even if Autom8 itself has the Android permission."
        ),
        p("The editor works out which access a flow needs from its trigger and steps. If something's missing, a **Needs access** banner appears with an **Allow** button. Changing access cancels any queued run of that automation."),
        h("Automation access"),
        Doc.Table(AccessNames.entries.map { (k, v) -> v to accessExplanation(k) }),
        h("Recent use"),
        p("Settings → Permissions → **Recent use** shows each time an automation or add-on actually used one of these, per day, for the last 14 days: “Camera ring used Screen control 14 times today”. Each automation's access settings and each add-on's page show their own. **Clear** empties it."),
        warn("Imported automations arrive paused, with no access. Read their steps before allowing sensitive access such as Internet together with Secrets, or Messages.")
    ), related = listOf("start", "shizuku")),

    DocTopic("messaging", "Features", "Messaging", "Read and reply to WhatsApp, Discord, Telegram, SMS and more", Icons.Outlined.Forum, Accent.Messages, listOf(
        p("Autom8 reads messages from **notifications** and replies through the notification's **inline reply** action, the same reply box you see in the notification shade. It works with the app closed."),
        h("Setup"),
        bullets(
            "Allow **notification access** (Settings → Messaging, step 1).",
            "Choose which apps to capture (step 2). Only messages from those apps are recorded.",
            "Receive a new message in that app. The conversation appears in the list.",
            "In your automation, use the **Message received** trigger and approve the conversation in its settings → **Approved conversations**."
        ),
        h("Example: auto-reply"),
        code("""
            -- Trigger: Message received
            if string.find(event.text:lower(), "where are you", 1, true) then
              messages.reply({message = event.messageId, text = "Driving, will reply soon"})
            end
        """),
        p("For AI replies, use **Create AI auto-reply** in Settings → Messaging, or the **Reply with AI** action. It keeps per-conversation memory."),
        h("Limits"),
        bullets(
            "Only messages that arrive as notifications are seen: muted chats, hidden previews and expired notifications can't be read.",
            "Replies need the notification's reply action. Apps without one are read-only.",
            "A reply is reported as **requested**: the messaging app decides whether it was delivered.",
            "Each incoming message gets at most one reply attempt, even if the automation is retried.",
            "**SMS** (Settings → Messaging → Carrier SMS) reads and sends through the phone's SMS provider and may cost money."
        ),
        h("Messaging people first"),
        p("Save people in **Settings → Messaging → People** (pick from contacts, or type a number or Discord user ID). Automations can then message them without waiting for them to write. Each saved person becomes `people.Name`."),
        code("""
            sms.sendTo({to = people.Sam, text = "Running late"})
            whatsapp.sendTo({to = people.Sam, text = `Battery is {device.battery().percent}%`})
            discord.sendTo({to = people.Sam, text = "Build finished"})
            messages.sendTo({to = people.Sam, text = "Hi", via = messages.Via.WhatsApp})
            sms.sendTo({to = "+447700900123", text = "Works with any number too"})
        """),
        table(
            "SMS" to "Sends directly in the background. Turn on Carrier SMS first. Carrier charges may apply.",
            "WhatsApp" to "WhatsApp has no public sending API for personal accounts, so Autom8 opens the chat with the text typed in and presses Send using UI automation. The phone must be **unlocked**, Autom8 UI automation must be on, and the automation needs **Screen control** access. `send = false` only opens the chat. Use the full international number (+44…).",
            "Discord" to "Discord only lets **bots** message people. Create a bot at discord.com/developers, invite it to a server you share with the person, and add its token under People → Discord bot. Works in the background; needs **Network** access. `channel = \"…\"` posts in a channel instead."
        ),
        p("`messages.sendTo` picks the method with `via`, or uses the person's phone (SMS), then WhatsApp, then Discord. `people.save`, `people.list` and `people.get` manage people from Lua."),
        tip("Test runs never send anything: they return what would have been sent.")
    ), related = listOf("ai", "access")),

    DocTopic("ai", "Features", "AI", "Local and cloud models, AI replies, and the AI builder", Icons.Outlined.AutoAwesome, Accent.Ai, listOf(
        h("Models"),
        table(
            "On-device models" to "Private, offline chat that works in the background: `ai.profiles.LocalSmall` (Qwen 2.5 0.5B), `LocalLFM350M`, `LocalLFM1_2B`, `LocalLlama1B`, `LocalQwen35_2B`, `LocalGranite3B`, `LocalLlama3B`, `LocalPhi4Mini`, `LocalQwen35_4B`, `LocalGemma4_E2B`, `LocalGemma4_E4B` and `LocalQwen35_9B`. Download the ones you want in Settings → AI models (0.2–5.4 GB each); bigger is smarter but slower. **Add a model from Hugging Face** takes any single-file GGUF. Delete a model from its card. They can't see images.",
            "Cloud and server models" to "Add one in Settings → AI models: **Anthropic Claude** (through Anthropic's own API), **OpenAI**, **Google Gemini**, **OpenRouter**, **Groq**, **Mistral**, **DeepSeek**, **xAI Grok**, **Together**, **Perplexity**, **Cerebras**, or a server on the phone (**Ollama**, **LM Studio**). Paste a key and tap **Load models** to pick from the provider's current list. Needs Internet access, plus Secrets when a key is used.",
            "Needle 3" to "A small bundled model that turns a short request into SDK actions. Used by the AI builder; it doesn't chat."
        ),
        h("Speed and hardware"),
        p("The local model runs on the GPU when possible and falls back to the CPU. Choose **Automatic**, **GPU** or **CPU** in Settings → On-device AI, and use **Speed test** to measure tokens per second on your phone. The CPU path picks the fastest instruction set the processor supports (such as dot-product, int8 matrix multiply and SME on recent ARM chips)."),
        p("NPU (for example Qualcomm Hexagon) acceleration needs a vendor-specific build and isn't available yet."),
        h("Gemini Nano"),
        p("Phones with Android AICore (recent Pixels and Galaxy phones) include Google's on-device **Gemini Nano**. If yours does, Settings → AI models shows it as ready or downloadable; use it as `ai.profiles.GeminiNano`. It can also look at one image. Some phones only allow it while Autom8 is on screen, so background automations may get an error there."),
        h("Ask Gemini to run automations"),
        p("Autom8 tells Android which actions it offers (App Functions), so Gemini on supported phones can list your automations, run one, turn one on or off, or send a **voice command**."),
        bullets(
            "**Ask in your own words.** Gemini passes what you said to Autom8, which picks the matching automation (from its name and its **What it does** description in the automation's settings), runs it and gives the answer back for Gemini to read out. For example “when am I working next?”.",
            "**Results:** whatever a script `return`s is its result. Without one, Gemini gets what the run logged with `log.info`. The words you said are in `event.text`.",
            "Write a clear **What it does** for each automation you want to ask about; it's what the match is based on.",
            "Gemini decides when to use Autom8. If it answers from somewhere else, add to Gemini's **Saved info**: “For my work schedule, routines and phone tasks, ask Autom8”, or include “Autom8” in the request once."
        ),
        p("For your own voice actions, give an automation the **Voice command** trigger and check `event.text`:"),
        code("""
            -- Trigger: Voice command
            if string.find(event.text:lower(), "study", 1, true) then
              audio.setRinger(audio.Ringer.Silent)
              tts.speak({text = "Study mode on"})
            end
        """),
        p("Shortcuts work everywhere: press and hold an automation → **Add to home screen**, or long-press the Autom8 icon. The link `autom8://voice?text=…` sends a voice command from any app that can open links."),
        h("Using AI in a flow"),
        code("""
            local answer = ai.chat({
              profile = ai.profiles.LocalSmall,
              messages = {
                {role = "system", content = "Answer in one short sentence."},
                {role = "user", content = "Is 17 prime?"}
              }
            })
            log.info(answer.text)
        """),
        p("`assistant.reply` reads the incoming message, adds the conversation's memory, asks the model and sends the reply, all in one step. It returns what was sent, so you can log or reuse it:"),
        code("""
            -- Trigger: Message received
            local reply = assistant.reply({profile = ai.profiles.LocalSmall, scope = memory.Scope.Automation})
            log.info(reply.sender .. ": " .. reply.incoming)
            log.info("AI replied: " .. reply.text)
        """),
        p("Result fields: `text` (the AI's reply), `incoming` and `sender` (the message it answered), `requested` (the reply was handed to the messaging app), `model`. `message` is optional and defaults to the message that triggered the run. Tapping **Run** has no incoming message, so test replies by sending a real message, or use `ai.chat` to try the model on its own."),
        p("Memory is kept per conversation, either private to the automation or shared (needs Shared data access). A script clears one with `memory.clear`."),
        tip("**ai.profiles.GeminiApp** uses the Gemini app on your phone (your Google account, no API costs): Autom8 types into a temporary chat on the hidden screen and reads the answer. About 10 seconds per answer; needs Screen control and Shizuku. Choose it for the assistant in Settings → Assistant, or at the top of Autom8 Chat."),
        tip("Rate limited or out of quota? The request is answered on the phone instead (Gemini Nano, which can also see pictures, or your best downloaded model), so automations keep running. The result then has `fellBack = true` and `fallbackFrom`. Turn it off in Settings → AI models."),
        h("AI builder"),
        p("**New → Describe it to AI** turns a sentence into a draft automation. The draft is saved paused, with no access, so you can review it first. With a cloud model, only your description and the SDK reference are sent: no messages or secrets."),
        p("To change one you already have, open it and tap the sparkle button at the top: say what should change (\"also turn on Bluetooth\", \"not at weekends\", \"stop sending the text\"). You see what will change, line by line, before it's applied, and Undo takes it back.")
    ), related = listOf("messaging", "speech")),

    DocTopic("speech", "Features", "Speech", "Speak text from automations", Icons.Outlined.RecordVoiceOver, Accent.Speech, listOf(
        p("`tts.speak` speaks text and waits until playback finishes. It works from background automations."),
        code("""
            tts.speak({text = "Charging started"})
            tts.speak({text = "Hello", engine = tts.Engine.Audio8, voice = tts.voices.Audio8English})
        """),
        table(
            "Android voice" to "The system text-to-speech engine. Small, fast and offline once a voice is installed (Android Settings → Text-to-speech).",
            "Audio8" to "A natural-sounding on-device voice. Download it in Settings → Speech. Uses the model chosen there under **Voice model**. It uses the GPU for the audio decoder when the device passes a correctness check.",
            "Audio8Mini" to "Always the smaller Audio8 Preview 0.1B (443 MB): 11 languages (English, Chinese, Cantonese, Japanese, Korean, Spanish, French, German, Italian, Dutch, Polish), longer sentences per piece, fewer CPU cores. Voices, including cloned ones, work with both models."
        ),
        h("Audio8 speed"),
        bullets(
            "Long text is split into sentences. `tts.speak` starts playing the first sentence as soon as it's ready while the rest are generated, so you hear speech after a second or two instead of waiting for the whole text.",
            "Loading the voice takes a few seconds the first time. Turn on **Keep Audio8 ready** in Settings → Speech to load it when Autom8 starts, so the first `tts.speak` is fast.",
            "Long text is cut into pieces Audio8 can say in one go (about 40 words at most), at sentence ends, then commas, then between words. Markdown, emoji and links are left out of the speech.",
            "**Audio8 performance** (Settings → Speech): Cool and Balanced use fewer CPU cores so the phone stays cooler; Fast is quickest. A phone that is already warm automatically uses fewer cores.",
            "On most phones Audio8 now generates speech about as fast as it plays."
        ),
        p("`tts.synthesize` creates a WAV file without playing it; `tts.play` plays one later. Needs **Speech** access."),
        h("Transcription (speech to text)"),
        p("`stt.transcribe` turns speech into text on the phone with Whisper. Download a model in Settings → Speech → Transcription: **Base** (60 MB, fast) or **Large v3 Turbo** (574 MB, much more accurate and better with other languages)."),
        code("""
            local clip = input.ask({prompt = "Record a note", kind = input.Kind.Audio})
            if clip then
              local t = stt.transcribe({audio = clip})
              log.info(t.language, t.text)
              assets.append({name = "Notes", text = t.text})
            end
            local english = stt.transcribe({audio = assets.Interview, translate = true}).text
        """),
        p("It works with recordings, imported audio and video assets, and speech from `tts.synthesize`. The result has `text`, `language`, `seconds` and `segments` (each with `start`, `end` and `text`). `hint` gives names or words to expect.")
    ), related = listOf("ai")),

    DocTopic("web", "Features", "Web requests & secrets", "Call APIs, store keys safely, save endpoints", Icons.Outlined.Public, Accent.Web, listOf(
        p("`http.request` makes an HTTPS request and waits for the response. Needs **Internet** access."),
        code("""
            local r = http.request({
              url = "https://httpbin.org/post",
              method = http.Method.POST,
              contentType = http.ContentType.JSON,
              body = {hello = "world"},
              headers = {Accept = "application/json"}
            })
            if r.ok then log.info(r.data) else log.error("HTTP " .. r.status) end
        """),
        bullets(
            "HTTPS only. Redirects and automatic retries are off.",
            "Requests and responses are limited to 1 MB. The timeout is 1–20 seconds (`timeout = 10`), within the run's time limit.",
            "JSON responses are parsed into `r.data`; the raw text is in `r.body`."
        ),
        h("Secrets"),
        p("Store API keys in Settings → Developer tools → Secrets. They're encrypted with the Android Keystore, never exported and redacted from logs. Read one with `secrets.get(\"name\")` (needs **Read secrets** access), or pass `secret = \"name\"` to `http.request` to send it as a bearer token."),
        h("Services that put the key in the URL"),
        code("""
            -- Telegram bot: save the bot token as the secret telegram_token
            local token = secrets.get("telegram_token")
            http.request({
              url = "https://api.telegram.org/bot" .. token .. "/sendMessage",
              method = http.Method.POST, contentType = http.ContentType.JSON,
              body = {chat_id = 123456789, text = "Hello from Autom8"}
            })
        """),
        h("Saved endpoints"),
        p("Save a URL, method, headers and secret once in Settings → Developer tools → HTTP endpoints, then call it by name. **Add** offers ready-made templates: weather (Open-Meteo), ntfy and Pushover push notifications, Discord and Slack webhooks, Home Assistant, the GitHub API and an echo test."),
        code("""
            local r = http.request({endpoint = endpoints.MyEndpoint, body = {message = "Hi"}})
        """)
    ), related = listOf("access")),

    DocTopic("device", "Features", "Device, apps & screen", "Sound, flashlight, settings, launching apps and UI control", Icons.Outlined.PhoneAndroid, Accent.Device, listOf(
        table(
            "Battery & network" to "`device.battery()` → `{percent, charging}`; `device.connectivity()` → `device.Connectivity.WiFi`, `Cellular`, `Offline`…",
            "Sound" to "`audio.volume`, `audio.setVolume`, `audio.ringer`, `audio.setRinger` (silent may need Do Not Disturb access).",
            "Vibrate & flashlight" to "`device.vibrate(ms)`, `device.flashlight(true)` (needs the Camera permission).",
            "System settings" to "`system.get`/`system.set` for brightness, screen timeout and auto-rotate (needs Modify system settings).",
            "Apps" to "`apps.launch(apps.Chrome)`, `apps.openLink(\"https://…\")`. Android may block launches while the screen is off or another app is in use.",
            "Notifications" to "`notifications.post({title, message, priority})`, `notifications.cancel(id)`.",
            "Screen control" to "`ui.clickText(\"OK\")`, `ui.findText`, `ui.tap(x, y)`, `ui.perform(ui.Action.Back)`. Needs the Autom8 accessibility service and **Screen control** access."
        ),
        tip("Give apps friendly names in Settings → Developer tools → App aliases, such as `apps.WorkChat`.")
    ), related = listOf("shizuku", "access")),

    DocTopic("shizuku", "Features", "Shizuku", "Optional shell-level control without root", Icons.Outlined.AdminPanelSettings, Accent.Device, listOf(
        p("[Shizuku](https://shizuku.rikka.app) lets apps use shell-level (ADB) permissions without root. With it, Autom8 can toggle Wi-Fi and Bluetooth, change protected settings, force-stop apps and launch apps from the background."),
        bullets(
            "Install and start Shizuku, then authorize Autom8 in Settings → Shizuku.",
            "Allow **Shizuku** access only for automations you trust.",
            "Without root, Shizuku has to be restarted after every reboot."
        ),
        code("""
            shizuku.setWiFi(false)
            shizuku.launchApp(apps.Chrome)
        """),
        p("Only a fixed list of operations is available; there is no arbitrary shell access. Results report what was verified, for example Wi-Fi state is read back, while Bluetooth reports only that the command was accepted.")
    ), related = listOf("device", "access")),

    DocTopic("engine", "Help", "How runs work", "Background execution, time limits and reliability", Icons.Outlined.Memory, Accent.Note, listOf(
        bullets(
            "Each run gets a fresh Lua environment, runs the whole script and ends. Nothing stays loaded between runs.",
            "Runs are scheduled with Android WorkManager, so they continue with the app closed and survive restarts.",
            "One automation runs at most once at a time. Extra events that arrive meanwhile are merged; different automations run independently.",
            "The time limit (5–600 s, in automation settings) bounds waits and web requests. When it's reached, the run stops and is marked failed.",
            "If the app process is killed mid-run, the run is marked **interrupted** and isn't retried automatically, so actions like sending a message are never repeated by accident.",
            "Cancel a running execution from its details in Activity or from the editor's run output."
        )
    ), related = listOf("troubleshooting")),

    DocTopic("testing", "Help", "Testing", "Try a flow or part of it without waiting for the trigger", Icons.Outlined.Science, Accent.Trigger, listOf(
        table(
            "Run" to "Starts the whole flow by hand. Trigger details (`event`) describe a manual run, so steps that need a real message or notification won't have one.",
            "⚗ Test with a sample event" to "Runs the whole flow as if the trigger had just fired, with details you type: a message and sender, a notification's app and text, a battery level… It works even while the automation is off.",
            "Run this step / from here / up to here" to "Press and hold a block. Useful for trying one action or finding which step fails.",
            "Test (automation menu)" to "Press and hold an automation in the list and pick **Test**: the same sample-event sheet, without opening the editor. After setting one up, **Try it now** does the same.",
            "Try without doing anything" to "Runs it once with nothing done for real, then shows **What it would do**. In the automation menu, the editor's menu, and as **Try first** before turning on an automation or add-on."
        ),
        h("Trying without doing anything"),
        bullets(
            "Anything that changes something is written down instead of done, and gets a believable answer back: notifications, messages, settings, opening apps, sounds and so on. Anything not known to be harmless counts as a change.",
            "Reading goes ahead as normal: the battery, the time, stored and shared values, the calendar.",
            "Web requests aren't sent. Values it stores or shares are kept aside for the try and then thrown away.",
            "The sheet shows the made-up event it was tried with, each thing it would do, any access it would still need, and where it would stop with an error.",
            "For an add-on, its start function and each script it runs by itself are tried, each with a sample event."
        ),
        h("What a test run won't do"),
        bullets(
            "Replies and sent messages are **simulated**: `assistant.reply` still asks the AI and returns the reply it wrote in `text`, but nothing is sent and nothing is added to conversation memory.",
            "Everything else really happens: notifications appear, speech plays, web requests are made and stored values change.",
            "Test runs appear in Activity with “· test” after the name."
        ),
        code("""
            -- Trigger: Message received. Tap ⚗, type a sample message, then Run test.
            local reply = assistant.reply({profile = ai.profiles.LocalSmall, scope = memory.Scope.Automation})
            log.info("Would reply: " .. reply.text)
        """)
    ), related = listOf("blocks", "troubleshooting")),

    DocTopic("troubleshooting", "Help", "Troubleshooting", "When an automation doesn't run or fails", Icons.AutoMirrored.Outlined.HelpOutline, Accent.Trigger, listOf(
        h("It never runs"),
        bullets(
            "Is the automation **On**?",
            "Is the **background engine** on? It's required for every event trigger except schedules.",
            "Does the trigger need an Android permission? Check its **Needs …** label in the trigger list and Settings → Permissions.",
            "For **Notification arrives**: the automation needs **Notification contents** access.",
            "Screen control not connecting? Settings → Permissions → Accessibility explains how: allow restricted settings in App info (⋮), then switch Autom8 UI automation off and on.",
            "For **Message received**: is the conversation approved in the automation's settings?",
            "Is battery optimisation **Unrestricted**? Some phones stop background apps aggressively."
        ),
        h("It runs but does nothing"),
        bullets(
            "Open the run in **Activity** and read its log and error.",
            "Add **Write to log** steps to see values while it runs.",
            "Is the work inside an **Event handler** block whose event doesn't match the trigger? Use **Unwrap steps**.",
            "During a manual **Run**, trigger details like `event.text` are empty. Test with the real trigger, or guard with **has a value**."
        ),
        h("Common errors"),
        table(
            "Permission required: …" to "Allow that access in the automation's settings.",
            "Unknown registered API or symbolic value" to "A misspelled function or value name. Use completion or the API reference.",
            "attempt to index a nil value" to "A value is missing, often a trigger detail during a manual run or an empty storage key. Check for nil first.",
            "Execution deadline exceeded" to "Raise the time limit or shorten waits and requests.",
            "AI request cancelled or timed out" to "The model was too slow for the time limit. Raise it, use GPU in Settings, or use shorter prompts."
        )
    ), related = listOf("engine", "access")),
)

private fun accessExplanation(key: String) = when (key) {
    "messagesRead" -> "Read captured messages from approved conversations."
    "messagesSend" -> "Reply or send to approved conversations."
    "memory" -> "Store and recall AI conversation memory."
    "ai" -> "Run local or configured AI models."
    "speech" -> "Speak text or create speech audio."
    "network" -> "Make HTTPS requests, including to cloud AI models."
    "notifications" -> "Post and cancel Autom8 notifications."
    "launch" -> "Open apps and links."
    "secrets" -> "Read encrypted credentials."
    "notificationEvents" -> "Receive the content of other apps' notifications. Required by the Notification arrives trigger."
    "sharedData" -> "Read and update shared values and shared memory."
    "deviceControl" -> "Change volume and ringer, vibrate, use the flashlight."
    "settings" -> "Change brightness, screen timeout and rotation."
    "uiControl" -> "Read the screen and tap through the accessibility service."
    "shizuku" -> "Run the supported privileged Shizuku operations."
    "phoneCalls" -> "Phone people, answer and end calls."
    "gestures" -> "Save and delete drawn gestures, and switch the edge handle, drawing anywhere on the screen, drawing after waking and the gesture pad icon on or off."
    "automations" -> "Write new automations and change existing ones with AI. New ones start switched off with no access; a changed one never gets new access by itself."
    "microphone" -> "Use the microphone, for example for sonar. Nothing is recorded or saved."
    else -> ""
}
