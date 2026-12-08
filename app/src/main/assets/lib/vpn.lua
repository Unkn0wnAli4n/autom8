-- Autom8 built-in library: vpn.connect / vpn.disconnect / vpn.toggle / vpn.waitFor
-- WireGuard, Tailscale and OpenVPN for Android take direct commands (vpn.send). Any other VPN app (Proton, Nord,
-- Surfshark, Mullvad, ExpressVPN, your work VPN…) is switched through its own screen by the screen agent.
--   vpn.connect({app = apps.WireGuard, profile = "home"})
--   if native.status().connected then vpn.disconnect() end
local native = vpn   -- the registered vpn.* (status, send, supported) this library adds to
local lib = {}

local function name(app)
  if type(app) == "string" then local ok, r = pcall(apps.resolve, app); if ok and r then return r.name, r.app end; return app, nil end
  if app ~= nil then return "The VPN app", app end
  return nil, nil
end

--- Waits until the VPN is up (connected = true, default) or down. Returns true if it happened in time.
function lib.waitFor(opts)
  opts = opts or {}
  local want = opts.connected ~= false
  local deadline = time.now() + (opts.seconds or 30) * 1000
  repeat
    if native.status().connected == want then return true end
    wait(0.5)
  until time.now() > deadline
  return native.status().connected == want
end

local function switch(opts, up)
  opts = opts or {}
  local label, app = name(opts.app)
  if native.status().connected == up then return native.status() end
  if not app and not label then
    if up then error("vpn.connect needs app = apps.YourVpn", 3) end
    error("Which VPN app? vpn.disconnect({app = apps.YourVpn}) (Android doesn't say which app owns the VPN)", 3)
  end
  if native.supported(app or label) then
    native.send({app = app or label, on = up, profile = opts.profile})
  else
    -- Through the app's own screen.
    local what = up and ("Connect the VPN" .. (opts.profile and (" using " .. opts.profile) or "") .. ", then stop as soon as it shows connected.")
      or "Disconnect the VPN (turn it off), then stop as soon as it shows disconnected."
    agent.run({task = what .. " If Android asks to allow a VPN connection, allow it.", open = app, background = opts.background ~= false, maxSteps = 12, help = false})
  end
  if not lib.waitFor({connected = up, seconds = opts.seconds or 30}) then
    error((label or "The VPN") .. (up and " didn't connect" or " didn't disconnect") .. " in time", 3)
  end
  return native.status()
end

--- Connects a VPN app and waits until it's up. opts: app, profile, seconds, background.
function lib.connect(opts) return switch(opts, true) end

--- Disconnects and waits until the VPN is down. opts: app, profile, seconds.
function lib.disconnect(opts) return switch(opts, false) end

--- Connects if down, disconnects if up.
function lib.toggle(opts) return switch(opts, not native.status().connected) end

return lib
