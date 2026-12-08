-- Autom8 built-in library: clock.*
-- Reads and switches the alarms you already have in Samsung Clock (Android has no API for other apps' alarms, so this
-- works through the Clock app's screen, on the hidden background screen when Shizuku is set up).
--   clock.alarms({group = "Work"})           → { {time = "05:15", hour = 5, minute = 15, on = false, when = "Sat, 14 Nov", label = ...}, ... }
--   clock.groups()                           → { {name = "Work", on = 0, off = 68}, ... }
--   clock.setGroup({name = "Work", on = true}) → turns every alarm in the group on (or off) with its "Turn all" button
--   clock.setAlarm({time = "05:15", on = true, group = "Work"}) → switches one alarm
--   clock.setAlarms({times = {"05:15", "06:00"}, on = true, group = "Work", others = false, keep = {"07:30"}}) → several at once
-- Needs Screen control access. New alarms: alarms.set. The next alarm that will ring: alarms.next().
local clock = {}

local function lower(s) return string.lower(tostring(s or "")) end

--- Opens Samsung Clock on its Alarm tab (hidden screen if available) and returns a fresh look at it.
local function openAlarms(background)
  local app = apps.resolve("Clock").app
  local hidden = background ~= false and pcall(ui.background, {app = app})
  if not hidden then apps.launch(app) end
  wait(2)
  -- Back out of a group or an alarm's editor to the main Alarm tab.
  for _ = 1, 3 do
    local up
    for _, el in ipairs(ui.elements({max = 250}).elements) do if el.text == "Navigate up" or el.text == "Cancel" then up = el end end
    if not up then break end
    ui.tapElement({id = up.id}); wait(1)
  end
  local ok = pcall(function()
    local s = ui.elements({max = 250})
    for _, el in ipairs(s.elements) do
      if el.type == "LinearLayout" and el.text == "Alarm" and not el.selected then ui.tapElement({id = el.id}); wait(1.2) end
    end
  end)
  return ui.elements({max = 250})
end

--- Groups on the Alarm tab: "Work,0,On68,Off · Turn all off …"
local function readGroups(screen)
  local out = {}
  for _, el in ipairs(screen.elements) do
    local name, on, off = string.match(el.text or "", "^(.-),(%d+),On(%d+),Off")
    if name and el.type ~= "GridView" and not out[name] then out[name] = {name = name, on = tonumber(on), off = tonumber(off), id = el.id, y = el.y} end
  end
  local list = {}
  for _, g in pairs(out) do table.insert(list, g) end
  table.sort(list, function(a, b) return a.y < b.y end)
  return list
end

local function findGroup(screen, name)
  for _, g in ipairs(readGroups(screen)) do if lower(g.name) == lower(name) then return g end end
  return nil
end

--- Opens a group's alarm list (or stays on the main list when group is nil).
local function enterGroup(screen, name)
  if not name then return screen end
  local g = findGroup(screen, name)
  if not g then error(`No alarm group called "{name}" in Clock`, 3) end
  ui.tapElement({id = g.id}); wait(1.3)
  return ui.elements({max = 250})
end

--- Alarm rows on the current screen: the row ("05:15 , Saturday, 14 November, …") and its switch.
local function rowsOn(screen)
  local rows = {}
  for _, el in ipairs(screen.elements) do
    if el.type == "Switch" and el.checked ~= nil then
      -- The row with the same height on screen holds the time.
      local row
      for _, r in ipairs(screen.elements) do if r ~= el and r.type ~= "Switch" and math.abs((r.y or 0) - (el.y or 0)) < 40 and string.find(r.text or "", "Double tap to edit", 1, true) then row = r end end
      local text = row and row.text or el.text or ""
      local time = string.match(text, "· (%d%d?:%d%d) ·") or string.match(text, "^(%d%d?:%d%d)")
      if not time then local h = string.match(text, "^(%d%d?) ,"); if h then time = h .. ":00" end end
      if time then
        local h, m = string.match(time, "(%d+):(%d+)")
        local parts = {}
        for p in string.gmatch(text, "[^·]+") do table.insert(parts, (p:gsub("^%s+", ""):gsub("%s+$", ""))) end
        table.insert(rows, {time = string.format("%02d:%02d", tonumber(h), tonumber(m)), hour = tonumber(h), minute = tonumber(m), on = el.checked == true,
          when = parts[3], label = (parts[4] and string.find(parts[4], "%a%a") and not string.find(parts[4], "^%d") and not string.find(parts[4], "Double tap", 1, true)) and parts[4] or nil, switch = el.id, y = el.y})
      end
    end
  end
  return rows
end

--- Every alarm in the list (scrolling through it). Returns rows in order.
--- Scrolls the alarm list down by most of a screen.
local function scrollDown(screen)
  local w, h = screen.width or 1080, screen.height or 2340
  if not pcall(ui.swipe, {x1 = w // 2, y1 = math.floor(h * 0.78), x2 = w // 2, y2 = math.floor(h * 0.32), ms = 350}) then pcall(ui.scroll, {direction = "down"}) end
  wait(0.8)
end

local function allRows(screen, max)
  local seen, list = {}, {}
  local stale = 0
  for _ = 1, max or 40 do
    local added = 0
    for _, r in ipairs(rowsOn(screen)) do
      local key = r.time .. "|" .. tostring(r.when)
      if not seen[key] then seen[key] = true; added = added + 1; r.switch = nil; r.y = nil; table.insert(list, r) end
    end
    if added == 0 then stale = stale + 1; if stale >= 2 then break end else stale = 0 end
    scrollDown(screen)
    screen = ui.elements({max = 250})
  end
  return list
end

--- Your alarm groups: {name, on, off}.
function clock.groups(opts)
  opts = opts or {}
  local list = readGroups(openAlarms(opts.background))
  for _, g in ipairs(list) do g.id = nil; g.y = nil end
  return list
end

--- Alarms (all on the main list, or in one group): {time, hour, minute, on, when, label}.
function clock.alarms(opts)
  opts = opts or {}
  return allRows(enterGroup(openAlarms(opts.background), opts.group), opts.pages)
end

--- Turns every alarm in a group on or off with the group's "Turn all on/off" button.
function clock.setGroup(opts)
  assert(type(opts) == "table" and opts.name, "clock.setGroup needs name = \"Work\" and on = true/false")
  local want = opts.on ~= false
  local inside = enterGroup(openAlarms(opts.background), opts.name)
  for _ = 1, 3 do
    local rows = rowsOn(inside)
    local allMatch = #rows > 0
    for _, r in ipairs(rows) do if r.on ~= want then allMatch = false end end
    if allMatch then return {name = opts.name, on = want, changed = false} end
    -- The button says what it will do: "Turn all on" or "Turn all off".
    local button
    for _, el in ipairs(inside.elements) do if string.find(lower(el.text), "turn all", 1, true) then button = el end end
    if not button then error("Couldn't find the group's Turn all button", 2) end
    local turnsOn = string.find(lower(button.text), "turn all on", 1, true) ~= nil
    ui.tapElement({id = button.id}); wait(1)
    inside = ui.elements({max = 250})
    if turnsOn == want then
      local rows2 = rowsOn(inside); local ok = #rows2 > 0
      for _, r in ipairs(rows2) do if r.on ~= want then ok = false end end
      if ok then return {name = opts.name, on = want, changed = true} end
    end
  end
  return {name = opts.name, on = want, changed = true, unverified = true}
end

local function matches(r, time)
  local h, m = string.match(tostring(time), "(%d+):?(%d*)")
  return h and r.hour == tonumber(h) and r.minute == (tonumber(m) or 0)
end

--- Switches alarms by time. times = {"05:15", "6:00"}; others = true/false also switches every other alarm in the list,
--- except the times in keep = {...}, which are left as they are.
function clock.setAlarms(opts)
  assert(type(opts) == "table" and (opts.times or opts.time), "clock.setAlarms needs times = {\"05:15\"} and on = true/false")
  local times = opts.times or {opts.time}
  local want = opts.on ~= false
  local screen = enterGroup(openAlarms(opts.background), opts.group)
  local changed, found, seen = {}, {}, {}
  local stale = 0
  for _ = 1, opts.pages or 40 do
    local any = false
    for _, r in ipairs(rowsOn(screen)) do
      local key = r.time .. "|" .. tostring(r.when)
      if not seen[key] then
        seen[key] = true; any = true
        local hit, kept = false, false
        for _, t in ipairs(times) do if matches(r, t) then hit = true end end
        for _, t in ipairs(opts.keep or {}) do if matches(r, t) then kept = true end end
        local target
        if hit then target = want elseif type(opts.others) == "boolean" and not kept then target = opts.others end
        if hit then table.insert(found, r.time) end
        if target ~= nil and r.on ~= target then ui.tapElement({id = r.switch}); wait(0.4); table.insert(changed, r.time .. (target and " on" or " off")) end
      end
    end
    if not any then stale = stale + 1; if stale >= 2 then break end else stale = 0 end
    scrollDown(screen)
    screen = ui.elements({max = 250})
  end
  return {changed = changed, found = found, missing = (function() local m = {}; for _, t in ipairs(times) do local ok = false; for _, f in ipairs(found) do if matches({hour = tonumber(string.match(f, "^(%d+)")), minute = tonumber(string.match(f, ":(%d+)$"))}, t) then ok = true end end; if not ok then table.insert(m, t) end end; return m end)()}
end

--- One alarm on or off by time.
function clock.setAlarm(opts)
  assert(type(opts) == "table" and opts.time, "clock.setAlarm needs time = \"05:15\" and on = true/false")
  return clock.setAlarms({times = {opts.time}, on = opts.on, group = opts.group, background = opts.background})
end

return clock
