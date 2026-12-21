# Making add-ons for Autom8

An add-on is a feature someone installs into Autom8 and switches on. It has its own code, its own settings, things it
does by itself, and it can put its own elements into Autom8's screens. You write it on a computer, pack it into one
`.autom8` file, and anyone can install that file by tapping it.

You need a text editor and Python 3. You do not need Android Studio.

- [Quick start](#quick-start)
- [What an add-on is made of](#what-an-add-on-is-made-of)
- [addon.json](#addonjson)
- [main.lua](#mainlua)
- [Settings](#settings)
- [Scripts: what it does by itself](#scripts-what-it-does-by-itself)
- [Places: putting things into Autom8's screens](#places-putting-things-into-autom8s-screens)
- [Assets](#assets)
- [Buzzes and sounds on the watch](#buzzes-and-sounds-on-the-watch)
- [Sound: listening and playing](#sound-listening-and-playing)
- [Access and safety](#access-and-safety)
- [Testing on a phone](#testing-on-a-phone)
- [Limits](#limits)
- [What stays the same between versions](#what-stays-the-same-between-versions)

## Quick start

```sh
./autom8-addon new my-addon      # makes the project folder
./autom8-addon check my-addon    # looks for mistakes
./autom8-addon pack my-addon     # writes my-addon/dist/My_addon-1.0.autom8
```

Send the `.autom8` file to a phone with Autom8 0.4.3 or newer, tap it and choose **Autom8**. The add-on appears on the
**Add-ons** tab, switched off. Switch it on.

## What an add-on is made of

```
my-addon/
  addon.json        what the add-on is: name, settings, scripts, places
  main.lua          its functions
  scripts/*.lua     things it does by itself, each with triggers
  assets/*          sounds, pictures and files it brings along
```

The `.autom8` file is this folder zipped. `autom8-addon pack` checks it first and leaves out anything `addon.json`
doesn't mention.

## addon.json

```json
{
  "format": "autom8-addon",
  "schema": 2,
  "id": "my_addon",
  "name": "My add-on",
  "version": "1.2",
  "author": "You",
  "description": "A ring around the camera hole: red when no app is using a camera, green when one is.",
  "settings": [],
  "scripts": [],
  "contributes": [],
  "assets": []
}
```

| Field | What it is |
|---|---|
| `format` | Always `"autom8-addon"`. |
| `schema` | Always `2`. |
| `id` | The add-on's name in code: 2 to 24 lowercase letters, numbers or underscores, starting with a letter. Its functions are called as `id.name()`. It can't be a name Autom8 already uses (`device`, `log`, `ai`…). Choose it once: an add-on with the same `id` replaces the installed one. |
| `name` | What people see on the Add-ons tab. |
| `version` | Any text, shown to people. |
| `author`, `description` | Shown before installing and on the add-on's page. |
| `icon` | Optional. The icon it has in the add-on list: one of the icon names listed under Elements. Older versions of Autom8 ignore it. |
| `requires` | Optional: `{"api": 2, "addons": ["other_id"]}`: the lowest add-on level it works on (see [Compatibility](#compatibility)) and the add-ons it can't work without (see [Working with other add-ons](#working-with-other-add-ons)). |
| `devices` | Optional: a list of `"phone"`, `"watch"`, `"earbuds"` saying what the add-on is for, shown as tags in the library. When left out, the library works it out from what the add-on does. |
| `categories` | Optional: up to two of `"watch"`, `"health"`, `"screen"`, `"earbuds"`, `"assistant"`, `"messages"`, `"media"`, `"home"`, `"places"`, `"tools"`, shown as tags on the Add-ons tab and in the library (Autom8 0.10.12 and newer). When left out, they are worked out from `devices`, what the code calls and what it reacts to. An add-on without an `icon` is drawn with its first category's icon. |
| `listens` | See [Working with other add-ons](#working-with-other-add-ons). |
| `access` | Optional: access to ask for on top of what Autom8 finds in your code. See [Access and safety](#access-and-safety). |
| `settings` | See [Settings](#settings). |
| `pages` | See [Pages](#pages-screens-of-your-own). |
| `scripts` | See [Scripts](#scripts-what-it-does-by-itself). |
| `contributes` | See [Places](#places-putting-things-into-autom8s-screens). |
| `assets` | See [Assets](#assets). |

## main.lua

`main.lua` builds a table of functions and returns it. The language is the same Lua automations use, with every
function automations have (`device.state()`, `notifications.post{…}`, `http.request{…}`, `overlay.show{…}` and the
rest). The in-app **Docs → Reference** lists them all.

```lua
local M = {}

--- Runs when the add-on is switched on, and again when one of its settings changes.
function M.start()
  M.update()
end

--- Runs when the add-on is switched off (level 10): put back anything it changed.
function M.stop()
end

--- Draws the ring, or recolours it if it is already up.
function M.update()
  ...
end

return M
```

- **Everything on the returned table is public.** The add-on's own scripts call it as `my_addon.update()`, and so can
  any automation the person writes. Functions appear in the editor's suggestions.
- **A line starting with `---` above a function is its description.**
- **Names starting with `_` are private**: `function M._helper()` is not offered to anyone.
- **`start`** is special: Autom8 runs it when the add-on is switched on and whenever a setting changes. Make it safe to
  run twice.
- **`open`** is special: if it exists and the add-on has no [pages](#pages-screens-of-your-own), its entry shows an
  **Open** button that runs it. With pages, **Open** shows the first page.
- **`settings`, `data`, `show`, `emit` and `api`** are provided by Autom8 on your add-on's name, so don't name functions that.
- **Inside `main.lua`, refer to yourself by id**: `my_addon.settings`, `my_addon.update()`.

## Settings

Settings are what the person using the add-on can change without seeing code. Autom8 draws the fields on the add-on's
page.

```json
"settings": [
  {"key": "gap", "label": "Gap around the hole", "type": "number", "default": 16},
  {"key": "idle_colour", "label": "Colour when idle", "type": "colour", "default": "#ff2d2d", "group": "Look"},
  {"key": "style", "label": "Style", "type": "choice", "default": "plain", "group": "Look",
   "options": [{"value": "plain", "label": "Plain"}, {"value": "bold", "label": "Bold"}]},
  {"key": "speed", "label": "Time for one turn", "type": "number", "default": 6, "min": 0.5, "max": 30, "step": 0.5,
   "unit": "s", "group": "Motion", "help": "Lower is faster."},
  {"key": "show_list", "label": "List what spent it", "type": "switch", "default": true}
]
```

| Field | What it is |
|---|---|
| `key` | The name in code: `my_addon.settings.gap`. |
| `label` | What people see. |
| `type` | `text`, `number`, `switch`, `secret`, and from level 4 `colour` (a picker; the value is `"#rrggbb"`) and `choice` (one of `options`, each `{value, label}`). A type an older Autom8 doesn't know is drawn as text. A `secret` is for tokens and passwords: typed once, stored encrypted, never shown again or exported, and readable only by your add-on's own code (`my_addon.settings.token`, `""` until filled in). On Autom8 below add-on level 3 it is an ordinary text setting. |
| `default` | The value until the person changes it. |
| `min`, `max`, `step`, `unit` | Level 4, for a `number`: with `min` and `max` it is drawn as a slider that moves in `step`s and shows the `unit`. |
| `group` | Level 4. Settings with the same `group` are drawn together under that heading. |
| `help` | Level 4. A line of small print under the field. |
| `showIf` | Level 14. Shown only while another setting allows it: `"key"` (that switch is on or that text is filled in), `"key=value"`, `"key!=value"`, or several of these joined with `|` for either. Hidden settings keep their value. |
| `advanced` | Level 14. `true` tucks it under "More options" in its group, for settings most people never change. |

Each group folds into one row that says how many of its settings were changed, with Reset to put them back; the first
group starts open. With more than 12 settings, a search field appears above them. Older Autom8 ignores `showIf` and
`advanced` and shows everything, so an add-on can use them without raising its `requires`.

When a setting is changed while the add-on is on, Autom8 runs the add-on's `start` function again, so the change can
be shown at once.

Read them with `id.settings.key`. The value is always there and always the right type: a number setting is never
`nil` or text. Read settings when you need them rather than keeping a copy, so a change takes effect at once.

## Scripts: what it does by itself

A script is a Lua file with triggers. While the add-on is on, Autom8 runs the script when any of its triggers fires.
People never see these in their automations list.

```json
"scripts": [
  {"file": "scripts/camera.lua", "name": "Camera used or released",
   "triggers": ["camera.inUse", "camera.released", "device.boot"], "timeout": 30},
  {"file": "scripts/morning.lua", "name": "Every morning",
   "triggers": [{"type": "time.daily", "options": {"time": "08:00"}}]}
]
```

| Field | What it is |
|---|---|
| `file` | The Lua file, inside the project. |
| `name` | Shown on the add-on's page under "Does by itself", and in run history. |
| `triggers` | One or more. A trigger is its name (`"camera.inUse"`), or `{"type": …, "options": {…}}` when it needs options. |
| `timeout` | Seconds the script may run, 1 to 600. Default 60. |

Trigger names and their options are the same as for automations; the in-app **Docs → Triggers** lists them. Inside a
script, `event` describes what fired it, as in an automation.

Keep scripts short and put the work in `main.lua`:

```lua
-- scripts/camera.lua
my_addon.update()
```

## Places: putting things into Autom8's screens

A place is a spot in one of Autom8's own screens where add-ons can put elements. Your add-on never draws anything.
It names a place and a function; when the screen is shown, Autom8 calls the function and draws what it returns, in
Autom8's own style. Switch the add-on off and its elements are gone.

```json
"contributes": [
  {"place": "insights.cards", "function": "insights"}
]
```

```lua
function M.insights(args)
  local use = usage.ai({days = args.days})
  return {
    {kind = "stat", label = "Usage", value = use.text, icon = "payments"},
  }
end
```

The function returns one element or a list of them. Each element is a table with a `kind`; the kinds are listed under
[Elements](#elements). An element of a kind the place doesn't take is left out.

| Place | Where | Called with | Takes |
|---|---|---|---|
| `insights.cards` | Activity → Insights, under the charts | `{days = 1, 7 or 30}`, the period the person picked | `stat`, `list`, `button` |
| `home.cards` | The top of the Automations screen | `{}` | `stat`, `list`, `button` |

A place function must be quick: it has 4 seconds, it is called again while the screen is open, and each call may put
up to 12 elements there. What it logs is dropped. If it fails, the add-on's elements are simply not shown.

More places will be added. If you need one that isn't here, ask for it: a place is added to Autom8 once and then every
add-on can use it.

## Pages: screens of your own

A page is a whole screen that belongs to your add-on. Like a place, you don't draw it: a function returns what is on
it and Autom8 draws it.

```json
"pages": [
  {"id": "chat", "title": "Chat", "function": "chat", "opens_on": ["assist"]},
  {"id": "cost", "title": "Usage", "function": "cost"}
]
```

```lua
function M.cost(args)
  local use = usage.ai({days = 30})
  return {
    title = "Usage",
    elements = {
      {kind = "stat", label = "30 days", value = use.text, icon = "payments"},
      {kind = "button", label = "Reset", style = "danger", action = {call = "reset"}},
    },
  }
end
```

The page function gets the `args` the page was opened with and returns:

| Field | What it is |
|---|---|
| `title` | The title in the bar (otherwise the one in `addon.json`). |
| `elements` | What is on the page, top to bottom. See [Elements](#elements). |
| `input` | Optional bar at the bottom to type or speak into: `{hint, voice = true, listen = true, action = {call = "send"}}`. The action's function gets `{text = "…"}`. `voice` adds a microphone button; `listen` starts listening as the page opens. |
| `refresh` | Optional: fill the page again every this many seconds (2 or more). |

| `bubble` | Optional, for a floating page: the icon of its bubble (see the icon list below). |

A page function has 20 seconds. The first page in `addon.json` is what **Open** on the add-on's own entry shows.

How a page gets opened:

- **From an element**, anywhere: `action = {open = "cost", args = {…}}`. This is how a tile on Insights opens a page.
- **From code**: `my_addon.show("cost", {…})` in a script or automation brings Autom8 forward with the page open.
- **By itself**: `"opens_on": ["assist"]` opens the page when the person calls up the phone's assistant (long-press of
  the side or home button) and has chosen Autom8 as the digital assistant app in Android's settings.

### Floating pages

A page with `"float": true` in `addon.json` doesn't open inside Autom8. It floats over whatever app is showing: a
panel at the bottom of the screen, with the app above it still usable. The person can shrink it to a bubble, drag the
bubble anywhere, tap it to bring the panel back, and drag it to the bottom of the screen (or long-press it) to close.

```json
"pages": [{"id": "bubble", "title": "Chat", "function": "bubble", "float": true, "opens_on": ["assist"]}]
```

It is an ordinary page otherwise: the same elements, actions and `input`. Two things are worth knowing:

- In a floating page the `input` bar listens with the phone's speech recogniser without leaving the app underneath.
  The action's function gets `{text = "…", spoken = true or false}`. `continue = true` in `input` listens again
  after each spoken question has been answered, for a hands-free conversation.
- Pages opened from a floating page (`action = {open = …}`) open in the same panel.

Autom8 needs to be allowed to show over other apps (its accessibility service, or "Display over other apps"). When it
isn't, the page opens inside Autom8 instead. Floating pages need add-on level 3; on older Autom8 the page opens inside
the app.

### Live voice on a floating page

A floating page can hold a live spoken conversation (Gemini Live: it hears and answers in a voice, and can be talked
over). Autom8 runs the conversation, draws an animated face and shows what is said; your add-on says who is talking
and what it can do. Return `live` from the page function (add-on level 4):

```lua
function M.talk()
  return {
    title = "Helper",
    live = {
      instructions = "You are Helper. Be brief.",   -- who it is and how it behaves
      voice = "Kore",                               -- a Gemini voice; optional
      model = "",                                   -- a Gemini Live model; blank = Autom8's default
      tools = {                                     -- what it can do; optional
        {name = "set_timer", description = "Start a timer.",
         parameters = {seconds = {type = "integer", description = "How long"}, label = "What it is for"},
         required = {"seconds"}},
      },
      tool = "tool",      -- your function that does a tool: called with {name, args, via}, returns text for the model
      turn = "turn",      -- your function told each finished exchange: {user, assistant}; optional
      idle = 60,          -- close after this many quiet seconds; 0 = never
      face = true,        -- let it show feelings on its face
      look = {theme = "aurora", bubble = 64, accessory = "none"},
    },
    input = {hint = "Or type"},   -- typed text goes to the same conversation
  }
end

function M.tool(call)
  if call.name == "set_timer" then alarms.timer({seconds = call.args.seconds, label = call.args.label}); return "Timer started" end
  return "There is no tool called " .. call.name
end
```

A parameter is either a description (a string) or `{type = "string" | "integer" | "number" | "boolean", description}`.
The tool function runs with your add-on's access, like any of its functions. The person needs a Gemini model with an
API key under Settings → AI models, and to allow the microphone; without them the panel says so. Themes: `aurora`,
`ocean`, `sunset`, `forest`, `neon`, `red`, `rose`, `mono`. While it is small, the bubble is the face.

Other things `live` can say: `start = "panel"` opens the full panel instead of the bubble, `style = "plain"` draws it
in the app's plain style instead of dark glass, `say` is said to it when it starts, and `awake = false` lets the screen
sleep (otherwise the screen stays on while it is showing).

`via` in the tool call says where the conversation is: `"live"` (the floating window on the phone) or `"watch"`. Use it to ask for a yes in the right place, for example with `watch.ask` only when the conversation isn't on the watch already.

**On the watch.** With the Autom8 watch app, the same conversation can be held on the person's watch, with its
microphone, speaker and the face. The watch talks to the page that has `"opens_on": ["watch"]`, or else to the one
that opens on `assist`. Its page function is called with `{on = "watch"}`, so it can change what it returns there. The
tools still run on the phone, through your `tool` function, and `turn` hears each exchange as it does on the phone.
`watch = false` in `live` keeps the page off the watch. `watchInstructions` replaces the line Autom8 adds to the
instructions on the watch (that it's a small screen on their wrist, so answers should be short).

### Home screens (launchers)

A page marked `"home": true` can be the phone's home screen. The person switches on Settings, Home screen, picks
Autom8 as the home app in Android's prompt, and chooses your add-on as the launcher. Your page then fills the screen
over their wallpaper, with no title bar, in light words on a dimmed wallpaper.

```json
"pages": [{"id": "home", "title": "My launcher", "function": "home", "home": true}]
```

```lua
function M.home(args)          -- args.home is true when it is drawn as the home screen
  return {
    refresh = 60,
    elements = {
      {kind = "clock"},
      {kind = "apps", apps = my_launcher.data.get("pinned") or {}, hold = {call = "pin"}},
      {kind = "apps", search = true, title = "All apps"},
    },
  }
end
```

The page is filled again each time the person comes back to the home screen, when an add-on changes, and every
`refresh` seconds. The last one drawn shows at once while the new one is made, so keep the function quick. If it fails,
the home screen shows the time and every app instead, with a line saying why, so a broken launcher never leaves the
person without their apps. A page your launcher opens (`action = {open = …}`) opens in Autom8. Level 14.

#### A whole home screen: `desktop`

Put a `desktop` element in your home page and Autom8 draws a full home screen around the rest of your page: pages the
person swipes between, a dock, every app in a drawer (swipe up), folders, Android widgets from any app, app shortcuts,
automations, and an edit mode (touch and hold an empty spot) for the grid, icon size, wallpaper and gestures. Everything
else your page returns becomes your launcher's cards, a block the person can move, resize or take off like any widget.
Your function still runs as usual, so the cards change with the day.

```lua
function M.home(args)
  return {refresh = 60, elements = {
    {kind = "desktop", columns = 5, start = {apps = {"com.android.chrome"}, panel_rows = 3},
     gestures = {double_tap = {call = "quiet"}}},
    {kind = "clock"},
    {kind = "card", title = "Next shift", text = "Mon 07:00"},
  }}
end
```

What is where (the layout) is kept by Autom8 for each launcher, not by your add-on, so it stays when your add-on is
updated, and when your function fails the home screen keeps it and shows the reason where your cards were. Your
options are starting points: once the person changes the grid, size or a gesture on the home screen, theirs wins.
Level 15.

| Option | What it does |
|---|---|
| `columns`, `rows` | The grid, 1 to 8 columns and 3 to 12 rows. Defaults 4 and 5. |
| `size` | Icon side in dp, 32 to 80. Default 52. |
| `icons` | `false` shows every app, folder and automation as its name in large type, with no icons, here and in the drawer. Default true. |
| `icon_style` | `"mono"` draws every app in white: the one-colour glyph apps give for Android's themed icons, or a thin ring with the app's first letter. `"line"` is the same traced as thin lines. |
| `panel_align` | `"center"` centres your cards from top to bottom within their block. |
| `folder_style` | `"plain"` draws folders as up to nine small icons with nothing behind them. |
| `background` | A colour such as `"#000000"` in place of the wallpaper. |
| `dock_columns` | How many apps fit in the dock, 1 to 8. Same as `columns` when left out. |
| `text_size`, `align` | Without icons: the size of the names in sp, 14 to 40 (default 24), and `"center"` to centre them (default `"start"`). |
| `labels` | App names under icons. Default true. |
| `drawer_labels` | App names in the list of every app. Same as `labels` when left out. |
| `dock`, `dock_background` | The row along the bottom, and the shade behind it. Both default true. |
| `drawer_columns` | Columns in the list of every app. Same as `columns` when left out. |
| `drawer_list` | `false` lists no apps in the drawer until something is typed in its search. |
| `badges` | `false` for no dots on apps with notifications showing. |
| `gestures` | `swipe_up`, `swipe_down` and `double_tap`: `"drawer"`, `"search"`, `"notifications"`, `"quickSettings"`, `"lock"`, `"recents"`, `"none"`, or an action such as `{call = "fn"}`. Defaults: drawer, notifications, lock. Locking and recent apps need screen control. |
| `start` | Used once, the first time: `apps` (packages to put on the first page), `panel` (`false` to leave your cards off), `panel_rows` (how tall your cards start, default 2). The dock starts with the phone, messages, browser and camera apps; with `dock = false` they start on the first page instead. |

Shortcuts other apps add with "Add to home screen" land on the first free spot.

### Elements

| Kind | Fields | Drawn as |
|---|---|---|
| `text` | `text`, `style` (`title`, `heading`, `small`; leave out for normal), `align` (`"center"`, level 15) | A paragraph. |
| `stat` | `label`, `value`, `icon`, `action` | A tile with a big value. Tiles that follow each other sit three to a row. |
| `list` | `title`, `rows = {{title, detail, value, icon, action}, …}`, `empty`, `note` | A titled group of rows. `empty` is shown when there are no rows, `note` is small print underneath. |
| `button` | `label`, `icon`, `style` (`plain`, `danger`; leave out for the main one), `action` | A button. |
| `switch` | `label`, `value` (true/false), `action` | A switch. The action's function gets `{value = true/false}`. |
| `chat` | `messages = {{from = "me" or "them", text}, …}` | A conversation in bubbles; the page stays at the newest. |
| `card` | `title`, `text`, `detail`, `icon`, `tone` (`ask`, `warning`, `done`, `info`), `buttons = {{label, style, icon, action}, …}` (up to 3; `style` `plain` or `danger`) | A tinted card that asks or tells something, with its buttons along the bottom. For confirmations: "Send this text?" with Cancel and Do it. Add-on level 10. |
| `apps` | `apps = {"package", …}` (every app when left out), `columns` (default 4), `labels` (default true), `badges` (a dot on apps with notifications showing; default true), `size` (icon side in dp, default 48), `search`, `hint`, `list`, `title`, `action`, `hold` | A grid of apps; a tap opens one. `search = true` puts a field above that finds any app as the person types (Enter opens the first); with `list = false` and no `apps`, only the field shows until something is typed. `action` and `hold` replace what a tap and a long press do (a long press opens the app's info otherwise); their function gets `{package = "…"}`. Level 14. |
| `clock` | `time` (a pattern like `"HH:mm"`; the phone's 12 or 24-hour style when left out), `date` (`"EEEE d MMMM"` when left out; `false` for none), `size` (`large`, `medium`, or a number in sp from level 15), `align` (`start`, `center`). From level 15: `seconds` (true adds seconds to the phone's style), `weight` (`light`, `regular`, `medium`, `bold`), `date_above` (true puts the date over the time), `date_case` (`upper`) | The time, ticking by itself. Level 14. |
| `desktop` | See [A whole home screen](#a-whole-home-screen-desktop) | A full home screen around the rest of the page. Level 15. |
| `place` | `place` (`home.cards` or `insights.cards`) | What other switched-on add-ons put in that place, here: a launcher can show the cards other add-ons put on the Automations screen. Level 14. |
| `divider`, `space` | | A line; a gap. |
| `html` | `html`, `script`, `height` (dp, default 320), `channel`, `handler`, `grab` | Your own drawing inside the page, made like an overlay (`html` and `script`, with `autom8.on` and `autom8.send`). It keeps running while the page refreshes, as long as `html` and `script` stay the same. What is sent on `channel` (`live.send`, or a listener's `feed`) reaches its `autom8.on`; with `handler`, what it sends calls that function of yours and the reply comes back to `autom8.on`. `autom8.dark` says whether the app is in its dark look (the page's colour scheme already follows it). `grab = true` keeps a finger that lands on it with it, so the page doesn't scroll while you draw (level 10). |

`icon` is one of: `payments`, `chart`, `bolt`, `star`, `time`, `check`, `warning`, `heart`, `message`, `sparkle`,
`mic`, `delete`, `settings`, `person`, `note`, `play`, `add`, `info`, `memory`, `open`, `watch`, `vibration`, `camera`,
`home`, `notifications`, `phone`, `music`, `place`, `calendar`, `mail`, `battery`, `light`, `sleep`, `pulse`, `calm`,
`assistant`, `layers`, `lock`, `wifi`, `car`, `code`, `search`, `weather`, `package`, `tag`, `chat`, `bluetooth`, `key`, `call`, `walk`, `gesture`, `draw`. From Autom8 0.10.12 also: `earbuds`, `earbudsBattery`, `headphones`, `headset`, `speaker`, `target`, `focus`, `radar`, `timer`, `alarm`, `map`, `explore`, `delivery`, `savings`, `fitness`, `run`, `water`, `food`, `school`, `work`, `pets`, `tv`, `cast`, `keyboard`, `palette`, `brush`, `language`, `translate`, `cloud`, `dashboard`, `widgets`, `pip`, `usb`, `nfc`, `router`, `visibility`, `flashlight`, `game`, `notes`, `feed`, `insights`. From Autom8 0.10.15 also: `download`, `history`, `record`. A name this version does not know is drawn as the
plain add-on icon.

### Actions

Anything with an `action` can be tapped. An action is one of:

| Action | What happens |
|---|---|
| `{open = "page", args = {…}}` | Opens one of your pages. |
| `{call = "function", args = {…}}` | Runs one of your functions (up to 3 minutes; a progress bar shows), then fills the page again. |
| `{back = true}` | Closes the page. |
| `{launch = "package"}` | Opens that app. Level 14. |

A called function may return nothing, or a table: `{toast = "Saved"}` shows a short message, and `open` or `back`
there work as above. If it fails, the person sees the error, so raise errors in plain words: `error("No AI model is
set up yet", 0)`.

## Drawing over other apps

`overlay.show` draws a page of your own HTML and JavaScript on top of whatever app is open: a badge, a panel, an
animation. From level 4 an add-on's overlay can be touched and can talk to the add-on's code.

```lua
overlay.show({id = "badge", width = 320, height = 120, touch = true, handler = "pressed", keep = true,
  html = "<button id='b'>Done</button>",
  script = "b.onclick = function() { autom8.haptic('click'); autom8.send('done', {at: Date.now()}) }; autom8.on(function(d) { b.textContent = d.label })"})

function M.pressed(message)            -- {type = "done", data = {at = …}}
  return {label = "Thanks"}            -- goes back to the page's autom8.on; return {} when there is nothing to say
end
```

| `overlay.show` | What it does |
|---|---|
| `id`, `html`, `script` | The overlay's name and what it draws. |
| `touch` | `true`: the page takes touches. Left out, touches pass through to the app underneath. |
| `handler` | The name of one of your add-on's functions. Everything the page sends with `autom8.send(type, data)` goes to it as `{type, data}`, and what it returns arrives in the page's `autom8.on`. Always return a table. |
| `area = "camera"` | Around the front camera hole. `padding`, `size`, `dx`, `dy` place a ring; `width` and `height` give a box centred on the hole. |
| `width`, `height` | The window's size in pixels. |
| `keep`, `seconds` | Stay until closed, or for that long. Otherwise it closes when the function that showed it ends. |

Also `overlay.send({id, data})` (to the page's `autom8.on`) and `overlay.close({id})`.

In the page:

| In the page | What it does |
|---|---|
| `autom8.send(type, data)` | To your `handler` function. |
| `autom8.on(function(data) … end)` | What your code sent, or what the handler returned. |
| `autom8.close()` | Closes the overlay. |
| `autom8.hole` | `{x, y, r}` of the camera hole inside the page, when `area` is `"camera"`. |
| `autom8.resize(width, height, shift)` | Changes the window's size. Do it while nothing is showing: the page's own size follows a moment later, so wait for `innerWidth` to change before drawing. |
| `autom8.region(x, y, width, height)` | Only that part of the window takes touches; the rest passes them through. A width of 0 means the whole window again. Works where `autom8.canRegion` is true (Android 13 and up, with Autom8's accessibility service on). |
| `autom8.touchable(on)` | `false`: the whole window lets touches through (use it while the overlay shows nothing to touch); `true`: it takes them again. Any Android version. Check `autom8.touchable` exists first; older app versions don't have it. |
| `autom8.focus(on)` | `true` lets the page take the keyboard, for a text box. |
| `autom8.outside(on)` | `true`: a touch anywhere else on the screen arrives in `autom8.on` as `{outside = true}` (it still reaches the app underneath). |
| `autom8.haptic(kind)` | A small buzz: `"tick"`, `"click"`, `"heavy"`, `"ok"` or `"no"`. |

Things an overlay often needs: `apps.icon({package, size})` and `media.art({size})` return a picture as a `data:`
address for an `<img>`; `media.nowPlaying()` says what is playing (with `appName`), `media.open()` opens that player;
`device.state().app` is the app in front.

Keeping track of things that are going on (level 11):

| | |
|---|---|
| `media.changed` trigger | Something started or stopped playing, the track changed, it jumped, or the cover arrived. `event.change` is `track`, `playing`, `paused`, `stopped`, `jumped` or `art`; with `title`, `artist`, `album`, `app`, `appName`, `playing`, `position` and `duration` (seconds), `at` (when `position` was true, in ms) and `canSeek`. Plain progress isn't an event: work the position out from `position`, `playing` and `at`. |
| `media.seek({seconds})` / `media.seek({by})` | Jump to a point in the track, or by some seconds from where it is (negative goes back). `canSeek` in `media.nowPlaying()` says whether the player allows it. `nowPlaying().position` is now where the track is at this moment. |
| `notification.removed` trigger | A notification went away (swiped, or taken down by its app: a timer that finished, a download that completed). `key`, `package`, `appName`, `title`, `ongoing`. |
| On notifications | Events and `notifications.list()` also give `category` (`alarm`, `call`, `navigation`, `progress`, `transport`…), `subText`, `color`, a running clock as `clock` (`{ends}` counting down or `{start}` counting up, in ms; `{paused, left}` when it is stopped) and a bar as `progress` (`{value, max, indeterminate}`). These come from the app's own drawing too, so Clock timers and stopwatches have them. From level 14 also, where the app gives them: `bigText`, `bigTitle`, `lines` (inbox-style lines), `texts` (every line of words in an app's own drawing), `shortText` (an Android 16 live update's short status, such as "5 min"), `live` (true when it asks to be shown as a live update), `marks` (points along its bar), `style` and `when` (ms). |

Bluetooth devices and where the sound goes (level 12):

| | |
|---|---|
| `bluetooth.devices()` | The connected Bluetooth devices: `name`, `address`, `kind` (`headphones`, `speaker`, `car`, `watch`, `tv`, `phone`, `computer`, `input`, `health` or `other`), `battery` (percent, or nil when it doesn't report one), `audio` (it can play sound), `playing` (the sound goes to it now) and `services` (the ids of the services it offers). Earbuds count as `headphones`. |
| `audio.output()` | Where media sound is going now: `type` (`speaker`, `bluetooth`, `wired`, `usb`, `hdmi`, `hearing aid`, `other`), `name`, and for Bluetooth its `address`, `kind` and `battery`. |
| `bluetooth.battery` trigger | A device reported its battery: `device`, `address`, `kind`, `percent` and `before` (the last report, or nil). With the option `below`, only when it drops to that level or under. |
| `bluetooth.exchange({address, uuid, steps})` | Talks to a paired device over one of its Bluetooth serial (RFCOMM) services, the way makers' own apps talk to their earbuds, watches and speakers. Connects to the service `uuid`, runs `steps` in order (`{send = "fd0a00…"}` sends bytes written as hex, `{wait = 500}` waits that many ms), keeps everything the device sends meanwhile and disconnects. Returns `received` (hex) and `ended` (true when another exchange with the same device took over, which is how a stop can follow a long start). The waits can add up to a minute. `services` in `bluetooth.devices()` lists the service ids a device offers. |
| `bluetooth.connected` / `disconnected` | Now also give `kind`. |

Most earbuds report one battery number (usually the lower of the two buds) a few seconds after they connect. Left, right and
the case separately, and whether they're in someone's ears, are only shared with the maker's own app.

To hear about ongoing notifications as well, give the trigger `{"type": "notification.received", "options": {"ongoing": true}}`
in `scripts`. A notification that only updates its clock or bar counts again only when its words change, the clock starts or stops, or the bar
moves on by a tenth.

Nothing should sit still on the screen for hours: draw when there is something to show, and take it away again.

## Storage

Each add-on has its own storage. Only your add-on's code reads or writes it (anything else that tries gets an error), it is removed with the add-on, and it is
never part of an exported file.

```lua
my_addon.data.set("history", {{from = "me", text = "Hi"}})   -- text, numbers, true/false, tables
local history = my_addon.data.get("history") or {}
my_addon.data.remove("history")
local keys = my_addon.data.keys()
```

Keys are up to 80 letters, numbers or `_ . : -`; an add-on can keep 2,000 of them. Settings the person fills in belong
in [Settings](#settings); storage is for what the add-on itself keeps.

### Data for places

Some functions exist so add-ons can show what Autom8 knows:

| Function | Returns |
|---|---|
| `usage.ai({days = 7})` | What AI models cost: `{usd, text, calls, tokens, owners = {{id, name, usd, text, calls, tokens}}}`. `text` is ready to show (`"$0.12"`). |

## Working with other add-ons

Add-ons can use each other. There are three ways, and they can be mixed.

**Call its functions.** Everything another add-on returns from its `main.lua` is public, to automations and to other
add-ons alike:

```lua
local forecast = weather.today("London")
```

A function you call runs with *your* add-on's access, not the other one's, so Autom8 asks the person for it when your
add-on is switched on. What is not public: the other add-on's storage (`other.data`) and sending its events
(`other.emit`). If you want others to read or change something you keep, give them a function for it.

**Check it is there.** Calling an add-on that isn't installed is an error, so look first when it is optional:

```lua
local a = addons.get("weather")   -- nil, or {id, name, version, on, functions, pages}
if a and a.on then … end
```

`addons.list()` returns all of them. When your add-on is no use without another, say so in `addon.json` instead:

```json
"requires": {"api": 2, "addons": ["weather"]}
```

People are told before installing, and your add-on can't be switched on until the ones it needs are installed and on.

**Events.** An add-on announces that something happened; any other add-on can listen without the sender knowing it
exists. The sender, in its own code:

```lua
weather.emit("changed", {place = "London", now = "rain"})   -- returns how many listeners were told
```

The listener, in its `addon.json` and `main.lua`:

```json
"listens": [{"event": "weather.changed", "function": "on_weather"}]
```

```lua
function M.on_weather(e)
  -- e.event = "weather.changed", e.from = "weather", e.name = "changed", e.data = what was sent
  my_addon.data.set("last", e.data.now)
end
```

- An event's full name is the sender's id, a dot, and the name it gave. Only an add-on's own code can send its events.
- `emit` doesn't wait. Each listener runs afterwards as a run of its own (Activity → Runs shows it as "*Name* ·
  *function*", with any error), with the access its add-on was given.
- Listeners only hear events while their add-on is switched on. Nothing is kept for later.
- The data is plain values and tables, 100 KB at most. A listener may emit too, up to 4 events deep, and an add-on can
  send 120 events a minute.
- Say in your add-on's description or README which events it sends and what their data holds: that is your promise
  to other add-ons, so keep the names and fields when you update it.

This needs add-on level 2 (Autom8 0.4.4). On level 1, `emit` and `addons` don't exist: an add-on that can do without
them checks `my_addon.api >= 2` first; one that can't says `"requires": {"api": 2}`.

## Assets

Files the add-on brings: sounds, pictures, text.

```json
"assets": [
  {"file": "assets/chime.wav", "name": "RingChime", "folder": "My add-on", "description": "Played when the camera opens"}
]
```

They are added to the person's assets when the add-on is installed, and code uses them like any asset:
`audio.play({asset = assets.RingChime})`. One asset can be 20 MB at most, all of them together 60 MB.


## Buzzes and sounds on the watch

The watch plays whatever it is given, so how something buzzes or sounds is decided by your add-on alone. What to play
is a score: a line of symbols, one step each, and a table saying what each symbol is.

```lua
watch.play({
  code = "0a1b1",
  symbols = {
    ["0"] = {ms = 60,  buzz = 45,  sound = {hz = 1080, to = 720}},
    ["1"] = {ms = 240, buzz = 100, sound = {hz = 1600, to = 2400, harmonics = {1, 0, 0.35, 0, 0.2}}},
    a = {ms = 130},                       -- a gap: no buzz, no sound
    b = {ms = 260},
  },
  volume = 60, stopWhenLowered = true,
})
```

A symbol has `ms` (how long the step lasts), `buzz` (how hard, 0 to 100; 0 or missing is still), `sound`, and `text`
(how it reads in the watch's note of what it played; `""` for a gap). Symbols missing from the table are skipped.

A sound is a tone made on the watch:

| Field | Meaning |
|---|---|
| `hz`, `to` | The pitch, gliding from `hz` to `to` over the step |
| `wave` | `sine`, `triangle`, `square`, `saw` or `noise` |
| `harmonics` | Overtones by strength, instead of a named wave: `{1, 0, 0.35}` |
| `volume` | 0 to 1 |
| `attack`, `release` | Fade in and out, in ms (default 4) |
| `decay` | Dies away, halving every this many ms, like a pluck |
| `delay` | Starts this many ms into the step |
| `layers` | Several sounds at once: `{sound, sound}` |

or a sound file your add-on brings: `{clip = assets.Name, fit = "cut", rate = 1}`. `fit` is `cut` (stops with the step),
`loop` (repeats to fill it), `whole` (plays to its end) or `stretch` (sped up or slowed to fit). A file can be 2 MB at
most; it crosses to the watch once and stays there while something uses it.

`watch.tapTime` takes the same symbols, with `times`: one score per minute of the day, 1440 of them (or 720 for a
12-hour clock), worked out by your add-on. The watch then plays the score for the minute it is lifted in.

## Sound: listening and playing

`sound.listen` lets a script react to what the phone hears, without recording anything. You say what to listen for
(detectors), and optionally what steady tones to play while listening. The app does the listening; your scripts get a
`sound.heard` trigger each time a detector notices something.

```lua
-- Sonar: a tone too high to hear, and movement in its echo.
sound.listen({id = "sonar", tones = {19000}, detectors = {{kind = "doppler", sensitivity = 6}}})

-- Claps, and a washing machine's hum starting and stopping.
sound.listen({id = "room", detectors = {
  {kind = "band", name = "clap", from = 2000, to = 8000, above = 15, max_ms = 200},
  {kind = "band", name = "machine", from = 80, to = 400, level = -50, min_ms = 5000, starts = true},
}})
```

A script with the `sound.heard` trigger gets each one as `event`: `id` (which listener), `detector` (its `name`, or its
kind), `kind`, and the detector's own fields. Several add-ons can listen at once, so check `event.id`.

| Detector | What it finds | What the event has |
|---|---|---|
| `doppler` | Movement near the phone, in the echo of one of the tones (`hz`, default the first tone). `sensitivity` 1-10. | `gesture` (`"wave"`, `"toward"`, `"away"`), `passes` (2 for one wave, 3 or more back and forth), `speed` (m/s), `strength` (dB), `seconds` |
| `band` | Sound between `from` and `to` Hz getting loud: `above` dB over the room's normal (default 12, learnt as it goes) or a fixed `level` in dB below full scale for sounds that last. `min_ms`, `max_ms`, `end_ms` (quiet needed to end it, default 120), `starts = true` | `phase` (`"end"`, and `"start"` with `starts`), `ms`, `level`, `above` |
| `echo` | The distance to things moving near the phone, from the echo of a `sweep` (needs `sweep = {from = 17000, to = 19500, volume}` on the listener). `range` in metres (default 2), `sensitivity` 1-10, `near` (metres), `end_ms`, `closest` (metres, default 0.15: anything nearer is ignored, such as the hand holding the phone), and `direction = true` to listen with two microphones and also tell which way each thing is. Only what moves shows; it can tell how far, not which side. | `phase` (`"enter"` when something starts moving in range, `"near"` when the nearest comes within `near`, `"leave"`), `distance`. Its reading (state and feed) has `targets = {{distance, speed, strength}, …}` (speed positive coming closer; with `direction`, also `angle`: 0° straight out past the top of the phone, 90° out to its side, 180° past its bottom, on either side), `nearest`, and for drawing or checking: `hearing` (dB its own sweep stands above the rest of the recording; under about 15 it can hardly hear itself), `profile` (40 values, dB of movement from the phone out to `range`), `peak`, `peak_at`, `needs` (dB a target must reach), `directions` (whether the phone gave two separate microphones) and `spacing` (metres between them) |
| `tone` | Pure tones between `from` and `to` Hz (beeps, whistles, chirps): `prominence` dB above the sound around them (default 15), lasting `min_ms` (default 40). `sequence = true` collects tones until `gap_ms` (default 200) passes without one. | `hz`, `ms`, `level`; with `sequence`, `notes = {{hz, ms}, …}` and `count` |

A `sweep` is played alongside any tones: rising from `from` to `to` Hz every 43 ms, which is what `echo` times.
One sweep plays at a time; keep it apart from any `doppler` tone (say a sweep of 17000-19500 and a tone of 20000).

Tones are up to 4, 20-23000 Hz, each `{hz, volume}` (or just the number), at the media volume or with `stream = "alarm"`
the alarm volume. They play on the phone's own speaker and listening uses its own microphone, even with headphones in.
Calling `sound.listen` again with the same `id` updates that listener. It keeps going after the script ends, until
`sound.stop`, or until the automation or add-on is switched off. Each listener reports at most 10 things a second.

To draw readings as they change (a radar, a meter), add `feed = {to = "channel", every_ms = 100}`: about ten times a
second the listener's readings (`{id, level, detectors = {name = reading, …}, last}`) go to the overlay with that id and
to any page `html` element with that `channel`, straight to its `autom8.on`, without a script running each time.
`live.send({channel, data})` sends anything else the same way.

`sound.state({id})` says whether it is on, listening or paused, `silenced` (another app, such as a call, has the
microphone), `level` (how loud it is), `tones` (each tone's level and whether it is `heard` back: if not, the volume is
too low or the speaker can't play that high), `detectors` (what each reads right now) and `last` (the last event).

Android only lets an app start using the microphone while it is open. So start listening when your add-on is switched
on (`M.start`), and to listen only some of the time use `sound.pause()` and `sound.resume()`: those work with Autom8
closed. If listening ever has to start from the background (after the phone restarts, say), it shows a notification to
tap instead. Android shows its microphone dot while anything listens.

`sound.play` plays a score on the phone, in the same format as `watch.play` (see
[Buzzes and sounds on the watch](#buzzes-and-sounds-on-the-watch)), with tones up to 23000 Hz and sound files. Add
`speaker = true` to use the phone's own speaker even with headphones in, and `wait = true` to wait until it has
finished. Together with a `tone` detector with `sequence = true`, two phones can pass short messages by sound.

## Reaching anything on the phone

Autom8's own functions cover common things. For everything else there are general ones, so an add-on can use what
any app, the system or a gadget offers without waiting for a new Autom8. Check what the Autom8 it runs on has with
`app.has`, and switch features off when they're missing:

```lua
if app and app.has and app.has("bluetooth.gatt") then ... end
local about = app.info()   -- version, api (the add-on level), android, model …
```

### Other apps and Android (the "android" access)

Intents are how Android apps offer things to each other. One table describes one: `action`, `data`, `type`, `package`,
`component` (`"package/class"`), `categories`, `extras` and `flags` (by name, like `{"clear_top"}`).

| Function | What it does |
|---|---|
| `android.open(intent)` | Opens an activity: another app's screen, a system page, a share or view. |
| `android.request(intent)` | Opens one that gives an answer (a picker, a scanner) and waits: `{code, ok, data}`. |
| `android.service(intent)` | Starts another app's service (give `package` or `component`; `foreground = true` for a foreground one). |
| `android.broadcast(intent)` | Sends a broadcast. With `ordered = true` it waits for the receivers' answer: `{code, data, extras}`. |
| `android.resolve(intent)` | Which apps would take it (`kind`: `activity`, `service` or `receiver`). |
| `android.packages({package})` | One app's details, or every app with a launcher icon (`all = true` for every app). |
| `android.permissions({names})` / `android.requestPermissions({names})` | Whether Autom8 holds Android permissions, and asking for them (a dialog, or the settings page for special ones). |
| `android.query`, `insert`, `update`, `delete`, `call` | Shared data other apps and the system offer (content providers): `{uri, columns, where, args, order, limit}`. |
| `android.read({uri, as})` | A file another app shares, as `text`, `hex` or `base64`. |
| `android.setting({name, table})` | Any setting: `table` is `system` (default), `secure` or `global`. |

Extras: text, true/false, whole numbers (an int, or a long when too big), other numbers (a double), lists of text or
numbers, and tables (a nested bundle). For an exact Android type use a one-key table: `{long = 5}`, `{float = 1.5}`,
`{uri = "content://…"}`, `{bytes = "0a1b"}`, `{strings = {…}}`, `{stringList = {…}}`, `{intList = {…}}`,
`{component = "pkg/.Cls"}`, `{intent = {…}}`. What comes back (extras, results, rows) arrives as plain Lua values.

```lua
-- Open a map at an address, start a navigation app's service, ask a barcode scanner app for a code.
android.open({action = "android.intent.action.VIEW", data = "geo:0,0?q=Eiffel+Tower"})
local r = android.request({action = "com.google.zxing.client.android.SCAN"})
if r.ok then log.info(r.data.extras.SCAN_RESULT) end

-- The ten newest photos.
local photos = android.query({uri = "content://media/external/images/media", columns = {"_display_name", "date_added"},
  order = "date_added DESC", limit = 10})
```

Three triggers go with these (they need the same access):

| Trigger | Options | Event |
|---|---|---|
| `android.broadcast` | `action` (several: commas), `data` (contains), `scheme` (some broadcasts need it; package ones get `package` by themselves) | `action`, `data`, `type`, `package`, `extras` |
| `setting.changed` | `name`, `table`, `value` (only when it becomes this) | `table`, `name`, `value`, `before` |
| `content.changed` | `uri` | `uri` (what changed), `watching` |

```json
{"file": "scripts/plane.lua", "triggers": [{"type": "android.broadcast", "options": {"action": "android.intent.action.AIRPLANE_MODE"}}]}
```

Nothing here reaches Autom8 itself: its own parts go through its own functions, with their own access. Data that has
its own access in Autom8 still needs it: contacts (`contacts`), calendar (`calendar`), texts (`messagesRead`), calls
(`phoneCalls`) and settings changes (`settings`). Intents can't hand out access to files.

### Devices: Bluetooth LE, USB and NFC (the "devices" access)

Each gadget's own protocol lives in your add-on; Autom8 only carries the bytes. Bytes are written as hex (`"0a1bff"`).

| Function | What it does |
|---|---|
| `bluetooth.scan({seconds, name, services, address})` | What's advertising nearby: `name`, `address`, `rssi`, `connectable`, `services`, `manufacturer` (id → hex), `serviceData`, `txPower`, `paired`. |
| `bluetooth.gatt({address, steps})` | Connects, runs the steps and disconnects. Returns `services` (with each characteristic's `properties`), one result per step, and `notifications` that arrived. |
| `usb.devices()` | What's plugged in, with interfaces and endpoints. |
| `usb.request({device})` | Asks the person to allow it (Android's own dialog). |
| `usb.exchange({device, interface, steps})` | Steps: `{send = "hex"}`, `{receive = 64}`, `{control = {requestType, request, value, index, hex \| length}}`, `{wait = ms}`. |
| `nfc.read()` | Waits for a tag: `id`, `tech`, `records` (each with `text`, `uri`, `mime`, `payload`…), `writable`. |
| `nfc.write({records})` | Writes `{text = …}`, `{uri = …}`, `{app = "package"}` or `{mime = "type", data = …}` records to the next tag. |
| `bluetooth.exchange` | Classic Bluetooth serial, from level 12. |

`bluetooth.gatt` steps: `{read = {service, characteristic}}`, `{write = {service, characteristic, hex \| text, response}}`,
`{subscribe = {…}}`, `{unsubscribe = {…}}`, `{readDescriptor = {…, descriptor}}`, `{writeDescriptor = {…, hex}}`,
`{mtu = 247}`, `{rssi = true}`, `{wait = ms}`. Ids can be short (`"180d"`) or full.

```lua
-- A heart-rate strap: subscribe, listen for ten seconds.
local r = bluetooth.gatt({address = strap, steps = {
  {subscribe = {service = "180d", characteristic = "2a37"}}, {wait = 10000}}})
for _, n in ipairs(r.notifications) do log.info(n.hex) end
```

### The network (the "network" access)

| Function | What it does |
|---|---|
| `net.tcp({host, port, tls, steps})` | Steps `{send = "hex"}`, `{sendText = "…"}`, `{wait = ms}`; returns what came back as `hex` and `text`. |
| `net.udp({host, port, send, broadcast, group, wait})` | One packet out (to an address, everyone with `broadcast = true`, or a multicast `group`), and the `replies`. |
| `net.websocket({url, headers, steps})` | Steps `{send = "text"}`, `{sendHex = "…"}`, `{wait = ms}`; returns the `messages` that arrived. |
| `net.discover({type, seconds})` | Services on the Wi-Fi, like `"_googlecast._tcp"`: `name`, `host`, `port`, `attributes`. |

On Android 17 and later, reaching devices on the home network needs the Local network permission. Setup asks for it
when your add-on uses `net`.

## Access and safety

Autom8 guards anything sensitive behind access the person grants: notifications, the network, screen control and so
on. Autom8 reads your code, works out which access its functions require, and asks the person for exactly that when
they switch the add-on on:

> **Turn on My add-on?** It will be allowed to use: Screen control.

An add-on that decides while running what to call (an assistant picking a tool, say) can't be read that way. It
lists the extra access in `addon.json`, by the names Autom8 uses: `"access": ["ai", "speech", "launch"]`. The person is
shown these too.

- An add-on never gets access the person didn't allow.
- An automation that calls your functions runs them with *its own* access, not the add-on's.
- An add-on arrives switched off, and after an update it is switched off again, so the person approves it afresh.
- The exported file never contains access grants, API keys, stored data or the person's settings.

Before installing, people are told that an add-on is someone else's code. Write a `description` that says plainly
what yours does.

## Testing on a phone

```sh
./autom8-addon push my-addon
```

This packs the add-on and copies it to the phone's Downloads over adb. Then open **Files → Downloads** on the phone,
tap the file and choose **Autom8**. Installing again over the top replaces the add-on (same `id`) and switches it off.

Without adb, send yourself the `.autom8` file any way you like and tap it.

When something goes wrong:

- **A script failed**: Activity → Runs shows the run under the script's name, with the error and line.
- **`start` failed**: it is in Activity → Runs as "*Name* · start".
- **A place shows nothing**: the function failed, took too long, or returned a kind the place doesn't take. Call the
  function from a test automation (`log.info(my_addon.insights({days = 7}))`) to see what it returns.

## Limits

- **An add-on can do what Autom8 can do.** It combines Autom8's functions; it can't add a new Android ability. If you
  need one, ask for it to be added to Autom8.
- A script or function runs for 10 minutes at most, a place function for 4 seconds.
- A run can make 1,000 calls to Autom8's functions and use about 16 MB of memory.
- `main.lua` and each script can be 200 KB.

## Compatibility

Autom8 and add-ons are updated separately, so both directions are promised.

**An add-on keeps working on newer Autom8.** Nothing an add-on uses is removed, renamed or changed in meaning: places,
element kinds and their fields, actions, the functions on your add-on's name (`settings`, `data`, `show`, `api`), and
Autom8's own functions and what they return. Things are only added.

**A newer add-on does not break older Autom8.** Autom8 skips what it doesn't know: a field in `addon.json`, a place,
an element kind, a field of an element, an `opens_on` moment. The rest of the add-on works.

**The add-on level.** Everything added for add-ons raises one number, the add-on level. This document describes
level 13.

| Level | Autom8 | Added |
|---|---|---|
| 1 | 0.4.3 | Places, pages, elements and actions, storage, settings, `show`, `access`, `opens_on`. |
| 3 | 0.5.0 | Floating pages (`float`, `bubble`, `input.continue`, `spoken`), `secret` settings. |
| 4 | 0.6.0 | Live voice on floating pages (`live`). Settings: `colour`, `choice`, sliders (`min`, `max`, `step`, `unit`), `group`, `help`. Overlays: `handler`, `width` and `height`, and the page's `hole`, `resize`, `region`, `focus`, `outside`, `haptic`. `apps.icon`, `media.art`, `media.open`. |
| 5 | 0.10.0 | `health.today`, `health.week` and `health.summary` (Health Connect, needs the Health data access). Page icons `package`, `tag`, `chat`, `bluetooth`, `key`, `call`, `walk`. `howto`. |
| 6 | 0.10.4 | `watch.play`: buzz and sound anything on the watch from a score (see [Buzzes and sounds on the watch](#buzzes-and-sounds-on-the-watch)). `watch.tapTime` takes scores too, and sound files as `{clip = assets.Name}`. |
| 7 | 0.10.6 | Sound: `sound.listen` (doppler, band and tone detectors), `sound.pause`, `sound.resume`, `sound.stop`, `sound.state`, `sound.play`, `sound.stopPlaying` and the `sound.heard` trigger (see [Sound](#sound-listening-and-playing)). The Microphone access. Page icon `sensors`. |
| 8 | 0.10.7 | `echo` detector and `sweep` (distance to moving things), `feed` on `sound.listen`, `live.send`, and the `html` page element. |
| 9 | 0.10.8 | Live pages on the watch (`opens_on` `watch`, `live.watch`, `live.watchInstructions`), `live.awake`. `direction` and `closest` on the `echo` detector (an `angle` for each target, from two microphones), and its `hearing`, `profile`, `peak`, `needs` readings. Echoes are measured more reliably. |
| 10 | 0.10.8 | The `card` element; `via` in live tool calls. `automations.get` and `automations.compose` (write a new automation with AI, or change one as asked), with the Create and change automations access (`automations`). A `stop` function that runs when the add-on is switched off. Functions starting with `_` can be called by its own pages but aren't offered to automations. `grab` on `html`. `gestures.list`, `save`, `delete`, `config` and `configure` (changing them needs the `gestures` access). |
| 11 | 0.10.9 | `media.changed` and `notification.removed` triggers, `media.seek`, and live details on notifications: `category`, `clock`, `progress`, `color`, `subText` (read from the app's own drawing when it draws its own). |
| 12 | 0.10.10 | `bluetooth.devices`, `audio.output`, `bluetooth.exchange`, the `bluetooth.battery` trigger, and `kind` on Bluetooth connections. |
| 13 | 0.10.11 | [Reaching anything on the phone](#reaching-anything-on-the-phone): `android.*` (intents, results, services, broadcasts, shared data, settings, apps, permissions) with the `android.broadcast`, `setting.changed` and `content.changed` triggers; `bluetooth.scan` and `bluetooth.gatt`; `usb.*`; `nfc.read` and `nfc.write`; `net.*`; `app.info`, `app.has`, `app.functions`. The Other apps and Android (`android`) and Devices (`devices`) access. |
| 14 | 0.10.13 | Settings can use `showIf` and `advanced`. More live details on notifications (`bigText`, `bigTitle`, `lines`, `texts`, `shortText`, `live`, `marks`, `style`, `when`); a notification whose words change counts again even while its clock or bar is unchanged. `remote` on `media.nowPlaying` and `media.changed` (true when the sound plays on another device, such as Spotify Connect or casting). `storage.set(key, value, days)` forgets the value that many days later. The screen agent replays a task by itself once it has gone the same way twice (`replay`, `settleAfter` on `agent.run`). `automations.later{at or minutes, input, key, automation}` starts an automation once at a later time, up to 8 days ahead (the run sees `event.later` and `event.input`; the same `key` replaces an earlier plan). `automations.self()` is the running automation as a reference, exact even when another automation has the same name (pass it to `automations.start` or an add-on's button). Names of automations are now kept unique: a new or renamed one with a taken name is saved as "Name 2", and each `automations.Name` reference keeps pointing at the same automation. Undo is offered after an automatic run changes volume, sound mode, Do not disturb, the torch or a system setting. Home screens: pages with `"home": true`, the `apps`, `clock` and `place` elements, the `launch` action and `apps.installed()`. |
| 15 | 0.10.14 | The [`desktop` element](#a-whole-home-screen-desktop): a full home screen with pages, dock, drawer, folders, Android widgets, app shortcuts, automations, gestures and an edit mode, with the add-on's other elements as its cards; `icons = false` for names only, `icon_style`, `folder_style`, `panel_align`, `background`, `dock_columns`; `align` on `text`; more on `clock`. |
| 2 | 0.4.4 | `requires.addons`, `addons.get` and `addons.list`, events (`emit`, `listens`). Storage and `emit` are refused to code outside the add-on. |

- `"requires": {"api": 2}` in `addon.json` says the add-on is no use below that level. An older Autom8 then refuses
  it and tells the person to update the app. Leave it at the lowest level your add-on really needs.
- `my_addon.api` is the level of the Autom8 it is running on, so one add-on can use newer things where they exist:
  `if my_addon.api >= 2 then … end`.

**Files.** `schema` changes only when an add-on file has to be packed differently; Autom8 keeps reading every schema
it has ever read (it still reads the files Autom8 0.4.2 exported).

**Stored data.** What an add-on keeps in storage and settings survives an update of the add-on (same `id`). Keep
reading what your older versions wrote.
