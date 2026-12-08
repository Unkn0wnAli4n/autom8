-- Autom8 built-in library: geminiapp.*
-- Asks the Gemini app on this phone (your Google account, no API costs) and reads its answer back, by operating the
-- app on the hidden background screen. Questions use a temporary chat, so nothing is added to your Gemini history.
-- Gemini stays open on the hidden screen for 2 minutes after a question, so follow-ups are quicker.
-- Slower than the API (it types into the app and waits for it) and it can break if Google changes the app's layout.
--   local answer = geminiapp.ask({prompt = "Summarise this: …"})
local geminiapp = {}

local PACKAGE = "com.google.android.apps.bard"

local function find(screen, pred) for _, el in ipairs(screen.elements) do if pred(el) then return el end end end

local T0 = 0
local function mark(what) log.debug(`geminiapp +{time.now() - T0} ms {what}`) end
local function look(max) local ok, sc = pcall(ui.elements, {max = max or 150}); return ok and sc or {elements = {}} end

--- Polls (every 0.15 s) until pred finds an element; returns it and the screen.
local function waitFor(pred, seconds)
  local deadline = time.now() + (seconds or 5) * 1000
  repeat
    local s = look()
    local el = find(s, pred)
    if el then return el, s end
    wait(0.15)
  until time.now() > deadline
  return nil, look()
end

local function text(t) return function(el) return el.text == t end end

--- Opens Gemini on the hidden screen (kept open between questions). With continue, an open temporary chat is kept;
--- otherwise a fresh one is started. Returns true when it continued an existing chat.
local function open(continue)
  if not pcall(ui.background, {keep = true}) then error("Using the Gemini app needs the hidden screen: set up Shizuku in Autom8 (Settings → Shizuku)", 3) end
  local s = look()
  local fresh = not find(s, function(el) return el.edit end)
  if fresh then
    apps.launch(apps.resolve(PACKAGE).app)
    mark("launched")
    local box; box, s = waitFor(function(el) return el.edit end, 10)
    mark("Gemini showing")
    if not box then error("The Gemini app didn't open", 3) end
  end
  -- Still open on the hidden screen (only Autom8 uses it) with answers showing: that's our temporary chat.
  if continue and not fresh and find(s, function(el) return el.text == "Good response" or el.text == "Copy" end) then return true end
  local close = find(s, text("Close temporary chat"))
  -- Start a fresh temporary chat: leave the current one, then open a new temporary chat.
  if close then ui.tapElement({id = close.id}); _, s = waitFor(text("New temporary chat"), 2); mark("left the old chat") end
  local temp = find(s, text("New temporary chat"))
  if not temp then
    local newChat = find(s, text("New chat"))
    if newChat then ui.tapElement({id = newChat.id}) end
    temp, s = waitFor(text("New temporary chat"), 3)
  end
  if temp then ui.tapElement({id = temp.id}); waitFor(text("Close temporary chat"), 3) end
  return false
end

--- Opens Gemini on the hidden screen in a new temporary chat, ready for the next ask (saves its start-up time).
function geminiapp.warm() T0 = time.now(); open(false); mark("warm") end

--- Answer text on screen: below the question's bubble (if visible) and above the response buttons / text box.
--- Returns the parts in reading order and whether the question is on screen (i.e. we've reached the answer's start).
local function answerOn(screen, prompt)
  local start, stop = nil, nil
  local short = string.sub(prompt, 1, 40)
  for _, el in ipairs(screen.elements) do
    if el.type == "TextView" and string.find(el.text or "", short, 1, true) then start = (el.bounds and el.bounds[4]) or el.y end
  end
  for _, el in ipairs(screen.elements) do
    if (el.text == "Good response" or el.text == "Copy") and not stop and (not start or (el.y or 0) > start) then stop = el.y end
  end
  for _, el in ipairs(screen.elements) do if el.edit and (not stop or el.y < stop) then stop = el.y - 60 end end
  local chrome = {["Ask Gemini"] = 1, ["Ask Gemini · Microphone"] = 1, ["Add attachments"] = 1, ["Microphone"] = 1, ["Send"] = 1, ["Open Gemini Live"] = 1, ["Gemini Auto"] = 1,
    ["Open sidebar"] = 1, ["New chat"] = 1, ["Close temporary chat"] = 1, ["New temporary chat"] = 1, ["Upgrade"] = 1, ["Stop response"] = 1, ["Expand"] = 1, ["Collapse"] = 1,
    ["JSON"] = 1, ["json"] = 1, ["Good response"] = 1, ["Bad response"] = 1, ["Redo options"] = 1, ["Copy"] = 1, ["More options"] = 1, ["Listen"] = 1, ["Copy code"] = 1,
    ["Response complete"] = 1, ["Show drafts"] = 1}
  local parts = {}
  for _, el in ipairs(screen.elements) do
    local top = (el.bounds and el.bounds[2]) or el.y or 0
    if el.type ~= "Button" and el.type ~= "ImageButton" and el.type ~= "RecyclerView" and not el.edit and el.text and el.text ~= "" and not chrome[el.text]
       and (not start or top >= start - 5) and (not stop or (el.y or 0) < stop) and not string.find(el.text, short, 1, true)
       and not string.find(el.text, "Gemini is AI and can make mistakes", 1, true) then
      table.insert(parts, el.text)
    end
  end
  return parts, start ~= nil
end

--- Asks the Gemini app. opts: prompt (required), timeout (seconds, default 60), continue = "follow-up text" (sent
--- instead of prompt when Gemini still has this conversation's temporary chat open). Returns the answer text (and
--- true as a second value when it continued the chat).

function geminiapp.ask(opts)
  T0 = time.now()
  if type(opts) == "string" then opts = {prompt = opts} end
  assert(type(opts) == "table" and type(opts.prompt) == "string" and opts.prompt ~= "", "geminiapp.ask needs prompt = \"…\"")
  local continued = open(type(opts.continue) == "string" and opts.continue ~= "")
  local prompt = continued and opts.continue or opts.prompt
  mark(continued and "continuing the chat" or "open, in a new temporary chat")
  local s = look()
  local box = find(s, function(el) return el.edit end) or error("Couldn't find Gemini's text box", 2)
  ui.type({id = box.id, text = prompt})
  local send = waitFor(text("Send"), 3) or error("Couldn't find Gemini's send button", 2)
  ui.tapElement({id = send.id})
  mark("sent")
  local deadline = time.now() + (opts.timeout or 60) * 1000
  local screen
  local function read() local ok, sc = pcall(ui.elements, {max = 300, full = true}); return ok and sc or {elements = {}} end
  -- Done when the answer's buttons show below our question (earlier answers in the chat have them too), or when it
  -- stopped generating and the question has scrolled away.
  local short = string.sub(prompt, 1, 40)
  local started, done = false, false
  repeat
    wait(0.3)
    screen = read()
    local q
    for _, el in ipairs(screen.elements) do if el.type == "TextView" and string.find(el.text or "", short, 1, true) then q = (el.bounds and el.bounds[4]) or el.y end end
    if find(screen, text("Stop response")) then started = true
    else
      -- ("Response complete" is announced before the text shows, so wait for the answer's buttons.)
      local fin = find(screen, function(el) return el.text == "Good response" and (not q or (el.y or 0) > q) end)
      done = fin ~= nil and (q ~= nil or started)
    end
  until done or time.now() > deadline
  if not done then error("The Gemini app didn't answer in time", 2) end
  mark("Gemini finished answering")
  -- Code blocks in the answer start collapsed: open them so their text can be read. (Our own question has an Expand
  -- button too; leave that one alone, it would fill the screen.)
  local function questionBottom(sc)
    local q
    for _, el in ipairs(sc.elements) do if el.type == "TextView" and string.find(el.text or "", short, 1, true) then q = (el.bounds and el.bounds[4]) or el.y end end
    return q
  end
  for _ = 1, 3 do
    local q = questionBottom(screen)
    local ex = find(screen, function(el) return el.text == "Expand" and (not q or (el.y or 0) > q) end)
    if not ex then break end
    ui.tapElement({id = ex.id}); wait(0.4)
    screen = read()
  end
  -- Collect the answer: jump to the end of the chat, then read upwards until the question shows.
  local w, h = screen.width or 1080, screen.height or 2340
  for _ = 1, 3 do
    local down = find(screen, function(el) return el.text == "Scroll to bottom" end)
    if down then ui.tapElement({id = down.id}) else pcall(ui.swipe, {x1 = w // 2, y1 = math.floor(h * 0.7), x2 = w // 2, y2 = math.floor(h * 0.25), ms = 200}) end
    wait(0.3); screen = read()
    if not find(screen, function(el) return el.text == "Scroll to bottom" end) then break end
  end
  local seen, out = {}, {}
  for attempt = 1, 12 do
    local parts, atStart = answerOn(screen, prompt)
    if #parts == 0 and #out == 0 and attempt <= 8 then wait(0.3); screen = read(); goto continue end
    -- Reading upwards: what's new on this screen comes before what we already have.
    local fresh = {}
    for _, p in ipairs(parts) do if not seen[p] then seen[p] = true; table.insert(fresh, p) end end
    for i = #fresh, 1, -1 do table.insert(out, 1, fresh[i]) end
    if atStart then break end
    pcall(ui.swipe, {x1 = w // 2, y1 = math.floor(h * 0.3), x2 = w // 2, y2 = math.floor(h * 0.7), ms = 250})
    wait(0.35)
    screen = read()
    ::continue::
  end
  mark("answer read")
  local answer = table.concat(out, "\n"):gsub("^%s+", ""):gsub("%s+$", "")
  if answer == "" then
    local d = {}
    for _, el in ipairs(screen.elements or {}) do table.insert(d, string.format("%s y=%s b=%s %s", el.type, tostring(el.y), el.bounds and table.concat(el.bounds, ",") or "-", string.sub((el.text or ""):gsub("\n", " "), 1, 40))) end
    error("Couldn't read Gemini's answer. Screen: " .. table.concat(d, " | "), 2)
  end
  return answer, continued
end

return geminiapp
