-- Only the environment below is visible to scripts. Host, source and hooks remain lexical.
local host, config, source, event, libraries, debugMode = __host, __config, __source, __event, __libraries, __debugMode
local symbolByPath, symbolInfo = {}, {}
local env = {assert=assert, error=error, ipairs=ipairs, next=next, pairs=pairs,
  pcall=pcall, xpcall=xpcall, select=select, tonumber=tonumber, tostring=tostring,
  type=type, math=math, table=table, string={}, utf8=utf8, _VERSION=_VERSION}
for k,v in pairs(string) do env.string[k]=v end
local rep=string.rep
env.string.rep=function(s,n,sep)
  assert(type(s)=='string' and type(n)=='number' and n>=0 and (#s+#(sep or ''))*n<=1048576, 'String exceeds 1 MB')
  return rep(s,n,sep)
end
local function namespace(path)
  local t=env
  for name in path:gmatch('[^.]+') do
    if t[name]==nil then t[name]={} end
    t=t[name]
  end
  return t
end
for _,s in ipairs(config.symbols) do
  local value=setmetatable({}, {__index={id=s.canonical, name=s.path, available=s.available},
    __newindex=function() error('Symbolic values are immutable') end,
    __tostring=function() return s.path end, __metatable=false})
  symbolInfo[value]=s
  symbolByPath[s.path]=value
  local parent,leaf=s.path:match('^(.*)%.([^.]+)$')
  namespace(parent)[leaf]=value
  for _,alias in ipairs(s.aliases) do
    local p,n=alias:match('^(.*)%.([^.]+)$');namespace(p)[n]=value;symbolByPath[alias]=value
  end
end
local function copy(v, seen, depth)
  depth=depth or 0;assert(depth<24,'Data nesting exceeds 24 levels')
  if symbolInfo[v] then return {__symbol=symbolInfo[v].path} end
  if type(v)=='table' then
    seen=seen or {};assert(not seen[v],'Cyclic tables cannot cross the SDK boundary');seen[v]=true
    local r,count={},0
    for k,x in pairs(v) do
      count=count+1;assert(count<=4096,'Table exceeds 4096 entries')
      assert(type(k)=='string' or type(k)=='number','Table keys must be strings or numbers')
      r[k]=copy(x,seen,depth+1)
    end
    seen[v]=nil;return r
  end
  assert(type(v)=='nil' or type(v)=='number' or type(v)=='boolean' or type(v)=='string','Only JSON-compatible data can cross the SDK boundary')
  if type(v)=='string' then assert(#v<=1048576,'Value exceeds 1 MB') end
  return v
end
local function restore(v)
  if type(v)~='table' then return v end
  if v.__symbol then assert(symbolByPath[v.__symbol],'Unknown returned symbol');return symbolByPath[v.__symbol] end
  for k,x in pairs(v) do v[k]=restore(x) end
  return v
end
event=restore(event)
env.event=event
local callCount=0
local function invoke(name,args)
  callCount=callCount+1;assert(callCount<=1000,'SDK call limit reached')
  local r=host(name,copy(args))
  if r.error then error(r.error,3) end
  return restore(r.value)
end
local capsByPath={}
for _,c in ipairs(config.capabilities) do capsByPath[c.path]=c end
-- __sdk("phone.call", {to = …}): call any SDK function by name with named arguments (used by agent tools).
-- Access rules are the same as calling it directly: the host checks this automation's grants.
env.__sdk=function(path,args,ctx)
  local c=capsByPath[path];assert(c and path~='events.on','Unknown function: '..tostring(path))
  -- Chosen by the AI: the host checks it against the task (see safety/Guard.kt).
  if type(ctx)=='table' and ctx.ai then invoke('__ai',{task=tostring(ctx.task or '')}) end
  local f=env;for part in path:gmatch('[^.]+') do f=f[part] end
  args=args or {}
  if c.positional then local list={};for i,p in ipairs(c.parameters) do list[i]=args[p.name] end;return f(table.unpack(list,1,#c.parameters)) end
  return f(args)
end
for _,c in ipairs(config.capabilities) do
  if c.path~='events.on' then
    local parent,leaf=c.path:match('^(.*)%.([^.]+)$')
    namespace(parent)[leaf]=function(...)
      local args
      if c.positional then
        args={};local input={...}
        -- Called like f({key = "a", amount = 1}) instead of f("a", 1): a single table whose keys are all parameter names.
        local named=false
        local first=input[1]
        if select('#',...)==1 and type(first)=='table' and not symbolInfo[first] and c.parameters[1] and c.parameters[1].type~='any' and c.parameters[1].type~='table' and next(first)~=nil then
          named=true
          for k in pairs(first) do local known=false;for _,p in ipairs(c.parameters) do if p.name==k then known=true end end;if not known then named=false end end
        end
        if named then for k,x in pairs(first) do args[k]=x end
        else
          for i,p in ipairs(c.parameters) do args[p.name]=input[i] end
          assert(select('#',...)<=#c.parameters,'Too many arguments')
        end
      else
        local n=select('#',...)
        local first=...
        if n<=1 and (first==nil or (type(first)=='table' and not symbolInfo[first])) then
          args={};if first then for k,x in pairs(first) do args[k]=x end end
        else
          -- Called like f(a, b) instead of f({name = a, …}): take the values in the order of the function's parameters.
          assert(n<=#c.parameters,c.path..' takes one table of named values, e.g. '..c.path..'({'..(c.parameters[1] and c.parameters[1].name or 'name')..' = …})')
          args={};local input={...}
          for i=1,n do args[c.parameters[i].name]=input[i] end
        end
      end
      -- Forgiving values: text parameters accept anything (numbers, booleans and tables become their text, see show
      -- below); on/off words and 1/0 work for true/false; number words ("50") work for numbers.
      for _,p in ipairs(c.parameters) do
        local v=args[p.name]
        if v~=nil and not symbolInfo[v] then
          if p.type=='string' and type(v)~='string' then args[p.name]=env.__show(v)
          elseif p.type=='boolean' and type(v)~='boolean' then
            local t=type(v)=='string' and v:lower() or v
            if t=='on' or t=='true' or t=='yes' or t=='enabled' or t==1 then args[p.name]=true
            elseif t=='off' or t=='false' or t=='no' or t=='disabled' or t==0 then args[p.name]=false end
          elseif p.type=='number' and type(v)=='string' and tonumber(v) then args[p.name]=tonumber(v) end
        end
      end
      -- Not a tail call: keeps error level 3 pointing at the line in the user's script.
      local result=invoke(c.path,args)
      return result
    end
  end
end
env.events.on=function(kind,callback)
  assert(symbolInfo[kind] and symbolInfo[kind].path:match('^events%.types%.[^.]+$'),'Expected events.types symbolic value')
  assert(type(callback)=='function','Expected event callback')
  if symbolInfo[kind].canonical==event.type.id then callback(event) end
end
-- ---- Autom8 additions (Roblox/Luau-inspired), defined before the namespaces are sealed ----
local jsonEncode=namespace('json').encode
local function show(v)
  if type(v)=='table' and not symbolInfo[v] then
    local mt=getmetatable(v);if type(mt)=='table' and mt.__tostring then return tostring(v) end
    local ok,text=pcall(jsonEncode,v);if ok then return text end
  end
  return tostring(v)
end
env.__show=show
-- "text" .. anything: tables, nil and booleans join as their text instead of raising an error
do local smt=getmetatable('');smt.__concat=function(a,b) return show(a)..show(b) end end
-- time.date() reads as text: "Thursday 13 November 2026, 23:09" (fields stay as they were)
do
  local tns=namespace('time');local date=tns.date
  if date then
    local days={'Monday','Tuesday','Wednesday','Thursday','Friday','Saturday','Sunday'}
    local months={'January','February','March','April','May','June','July','August','September','October','November','December'}
    local dmt={__tostring=function(d) return string.format('%s %d %s %d, %02d:%02d',days[d.weekday] or '',d.day,months[d.month] or '',d.year,d.hour,d.minute) end}
    dmt.__concat=function(a,b) return show(a)..show(b) end
    tns.date=function(...) local d=date(...);if type(d)=='table' then setmetatable(d,dmt) end;return d end
  end
end
-- math.random(1.5, 10) etc.: decimals are rounded down instead of raising an error
do local random=math.random;math.random=function(lo,hi)
  if lo~=nil and math.type(lo)=='float' then lo=math.floor(lo) end
  if hi~=nil and math.type(hi)=='float' then hi=math.floor(hi) end
  if lo==nil then return random() elseif hi==nil then return random(lo) end;return random(lo,hi) end end
local function joined(sep,...) local n=select('#',...);local t={};for i=1,n do t[i]=show((select(i,...))) end;return table.concat(t,sep) end
-- `text {value}` strings compile to __interp(...)
env.__interp=function(...) return joined('',...) end
-- log.* and print take any number of values, separated by spaces
for _,level in ipairs({'info','debug','warn','error'}) do
  local f=namespace('log')[level]
  if f then namespace('log')[level]=function(...) if select('#',...)<=1 then local v=...;if type(v)=='number' or type(v)=='boolean' then return f(tostring(v)) end;return f(v) end;return f(joined(' ',...)) end end
end
env.print=function(...) return namespace('log').info(joined(' ',...)) end
-- wait(seconds): pause this run (task.wait is the same)
local sleep=namespace('time').sleep
env.wait=function(seconds) seconds=seconds or 0.03;local t0=namespace('time').now();sleep(seconds);return (namespace('time').now()-t0)/1000 end
env.task={wait=env.wait}
-- typeof: like type, but registered values report "Symbol"
env.typeof=function(v) if symbolInfo[v] then return 'Symbol' end;return type(v) end
-- math extras
math.round=function(x,places) local m=10^(places or 0);local r=x>=0 and math.floor(x*m+0.5) or -math.floor(-x*m+0.5);if not places or places<=0 then return math.tointeger(r) or r end;return r/m end
math.clamp=function(x,lo,hi) assert(lo<=hi,'clamp: min is larger than max');return math.max(lo,math.min(hi,x)) end
math.sign=function(x) return x>0 and 1 or (x<0 and -1 or 0) end
math.lerp=function(a,b,t) return a+(b-a)*t end
math.map=function(x,inMin,inMax,outMin,outMax) return outMin+(x-inMin)*(outMax-outMin)/(inMax-inMin) end
-- string extras (also available as methods: s:split(","))
local function plainFind(s,p,init) return string.find(s,p,init,true) end
local extras={
  split=function(s,sep) sep=sep or ',';local out={};if sep=='' then for ch in s:gmatch(utf8.charpattern) do out[#out+1]=ch end;return out end
    local i=1;while true do local a,b=plainFind(s,sep,i);if not a then out[#out+1]=s:sub(i);break end;out[#out+1]=s:sub(i,a-1);i=b+1 end;return out end,
  trim=function(s) return (s:gsub('^%s+',''):gsub('%s+$','')) end,
  startsWith=function(s,p) return s:sub(1,#p)==p end,
  endsWith=function(s,p) return p=='' or s:sub(-#p)==p end,
  contains=function(s,p) return plainFind(s,p,1)~=nil end,
  replace=function(s,old,new) assert(old~='','replace: nothing to replace');local out,i={},1;while true do local a,b=plainFind(s,old,i);if not a then out[#out+1]=s:sub(i);break end;out[#out+1]=s:sub(i,a-1);out[#out+1]=new;i=b+1 end;return table.concat(out) end,
  join=function(list,sep) local t={};for i,v in ipairs(list) do t[i]=show(v) end;return table.concat(t,sep or '') end,
  capitalize=function(s) return (s:gsub('^%l',string.upper)) end,
  padStart=function(s,n,ch) ch=ch or ' ';return string.rep(ch,math.max(0,n-#s))..s end,
  padEnd=function(s,n,ch) ch=ch or ' ';return s..string.rep(ch,math.max(0,n-#s)) end,
}
for k,v in pairs(extras) do string[k]=v;env.string[k]=v end
-- table extras
table.find=function(t,value,init) for i=init or 1,#t do if t[i]==value then return i end end;return nil end
table.clear=function(t) for k in pairs(t) do t[k]=nil end end
table.clone=function(t) local c={};for k,v in pairs(t) do c[k]=v end;return c end
table.create=function(n,value) local t={};for i=1,n do t[i]=value end;return t end
table.count=function(t) local n=0;for _ in pairs(t) do n=n+1 end;return n end
table.keys=function(t) local out={};for k in pairs(t) do out[#out+1]=k end;return out end
-- bit32 (Roblox-compatible); Lua's own & | ~ << >> also work
local M32=0xFFFFFFFF
local function u32(x) return math.tointeger(x) & M32 end
env.bit32={
  band=function(...) local r=M32;for i=1,select('#',...) do r=r & u32((select(i,...))) end;return r end,
  bor=function(...) local r=0;for i=1,select('#',...) do r=r | u32((select(i,...))) end;return r end,
  bxor=function(...) local r=0;for i=1,select('#',...) do r=r ~ u32((select(i,...))) end;return r end,
  bnot=function(x) return (~u32(x)) & M32 end,
  lshift=function(x,n) return (u32(x) << n) & M32 end,
  rshift=function(x,n) return u32(x) >> n end,
  arshift=function(x,n) x=u32(x);if x & 0x80000000 ~= 0 then return ((x >> n) | ~(M32 >> n)) & M32 end;return x >> n end,
  btest=function(...) return env.bit32.band(...)~=0 end,
  extract=function(x,field,width) width=width or 1;return (u32(x) >> field) & ((1 << width)-1) end,
  replace=function(x,v,field,width) width=width or 1;local mask=((1 << width)-1) << field;return (u32(x) & ~mask | (u32(v) << field) & mask) & M32 end,
  countlz=function(x) x=u32(x);if x==0 then return 32 end;local n=0;while x & 0x80000000==0 do x=x << 1;n=n+1 end;return n end,
}
-- randomness: random.int(1, 6), random.chance(0.3), random.choice(list)… and seeded Random.new(seed)
math.randomseed()
env.random={
  int=function(lo,hi) if hi==nil then lo,hi=1,lo end;return math.random(math.tointeger(lo),math.tointeger(hi)) end,
  number=function(lo,hi) lo=lo or 0;hi=hi or 1;return lo+(hi-lo)*math.random() end,
  chance=function(p) return math.random()<p end,
  choice=function(list) assert(#list>0,'random.choice: the list is empty');return list[math.random(#list)] end,
  shuffle=function(list) for i=#list,2,-1 do local j=math.random(i);list[i],list[j]=list[j],list[i] end;return list end,
  sample=function(list,n) local c=table.clone(list);env.random.shuffle(c);local out={};for i=1,math.min(n,#c) do out[i]=c[i] end;return out end,
  seed=function(n) math.randomseed(n) end,
}
-- Random.new(seed): an independent, repeatable generator (xorshift), like Roblox's Random
env.Random={new=function(seed)
  local s=math.tointeger(seed or math.random(1,0x7FFFFFFF)) & 0xFFFFFFFF;if s==0 then s=0x9E3779B9 end
  local function nextU() s=s ~ (s << 13) & M32;s=s ~ (s >> 17);s=s ~ (s << 5) & M32;return s end
  local r={}
  function r:NextNumber(lo,hi) lo=lo or 0;hi=hi or 1;return lo+(hi-lo)*(nextU()/4294967296) end
  function r:NextInteger(lo,hi) return lo+math.floor((nextU()/4294967296)*(hi-lo+1)) end
  function r:Shuffle(list) for i=#list,2,-1 do local j=self:NextInteger(1,i);list[i],list[j]=list[j],list[i] end;return list end
  return r
end}
-- The screen agent's controls and guardrails (see system/AgentControls.kt and safety/Guard.kt).
env.__agent=function(args) return invoke('__agent',args or {}) end
-- Built-in Lua libraries (assets/lib/*.lua) replace their registered stubs, e.g. agent.run.
for name,code in pairs(libraries or {}) do
  local chunk,err=load(code,'@'..name,'t',env);assert(chunk,err)
  local lib=chunk()
  for k,v in pairs(lib) do namespace(name)[k]=v end
end
-- Namespace proxies reject misspelled enums instead of silently yielding nil defaults.
local function seal(t, path)
  local backing={}
  for k,v in pairs(t) do
    if type(v)=='table' and not symbolInfo[v] then backing[k]=seal(v,path..'.'..k) else backing[k]=v end
  end
  return setmetatable({}, {__index=function(_,k)
    if backing[k]==nil then error('Unknown registered API or symbolic value: '..path..'.'..tostring(k),2) end
    return backing[k]
  end,__newindex=function() error('Registered namespaces are immutable',2) end,
  __pairs=function() return next,backing,nil end,__metatable=false})
end
local roots={}
for _,s in ipairs(config.symbols) do roots[s.path:match('^[^.]+')]=true end
for _,c in ipairs(config.capabilities) do roots[c.path:match('^[^.]+')]=true end
for root in pairs(roots) do env[root]=seal(env[root],root) end
env._G=env
-- Modules are local Lua source stored separately; no filesystem or binary loaders.
local loaded={}
env.require=function(name)
  assert(type(name)=='string' and name:match('^[%w_.-]+$'),'Invalid module name')
  if loaded[name]~=nil then return loaded[name] end
  local code=invoke('__module',{name=name});assert(type(code)=='string','Module not found: '..name)
  loaded[name]=true
  local chunk,err=load(code,'@module/'..name,'t',env);assert(chunk,err)
  local result=chunk();if result~=nil then loaded[name]=result end;return loaded[name]
end
-- Add-ons people made: each is a namespace (ring.show) whose Lua loads the first time it is used. Its functions run
-- in this same environment, so they have this automation's access and no more.
for _,ns in ipairs(config.addons or {}) do
  if env[ns]==nil then
    local lib
    local store={
      get=function(key) return invoke('__addon_data',{name=ns,op='get',key=key}) end,
      set=function(key,value) invoke('__addon_data',{name=ns,op='set',key=key,value=value}) end,
      remove=function(key) invoke('__addon_data',{name=ns,op='remove',key=key}) end,
      keys=function() return invoke('__addon_data',{name=ns,op='keys'}) or {} end}
    local function emit(name,data) return invoke('__addon_emit',{name=ns,event=name,data=data}) end
    -- What only the add-on's own code gets on its name: its storage and sending its events.
    local function private(k)
      if k=='data' then return store end
      if k=='emit' then return emit end
    end
    local own
    local function library()
      if lib==nil then
        local code=invoke('__addon',{name=ns});assert(type(code)=='string','Add-on not found: '..ns)
        -- The add-on's code sees its own name with storage and emit on it; everything else is the caller's environment.
        local c,e=load(code,'@addon/'..ns,'t',setmetatable({[ns]=own},{__index=env,__newindex=env,__metatable=false}));assert(c,e)
        lib=c();assert(type(lib)=='table','The '..ns..' add-on must end with: return M (its table of functions)')
      end
      return lib
    end
    local function proxy(mine) return setmetatable({}, {__index=function(_,k)
      -- ns.settings: what the person using the add-on has set, read fresh each time.
      if k=='settings' then return invoke('__addon_settings',{name=ns,own=mine}) or {} end
      -- ns.api: the add-on framework level of this app. ns.show: open one of its pages.
      if k=='api' then return config.addonApi end
      if k=='show' then return function(page,args) invoke('__addon_show',{name=ns,page=page,args=args or {}}) end end
      if k=='data' or k=='emit' then
        if mine then return private(k) end
        error('Only the '..ns..' add-on\'s own code can use '..ns..'.'..k..'. Call one of its functions instead.',2)
      end
      local v=library()[k]
      if v==nil then error('Unknown function: '..ns..'.'..tostring(k),2) end
      return v
    end,__newindex=function() error('Add-on namespaces are immutable',2) end,__metatable=false}) end
    own=proxy(true)
    -- An automation that is part of the add-on (what it does by itself, its runners) is its own code too.
    env[ns]=config.addonOwner==ns and own or proxy(false)
  end
end
local chunk,err=load(source,'@automation','t',env)
assert(chunk,err)
local gc=collectgarbage
local function check()
  local r=host('__check',{})
  if r.error then error(r.error,0) end
  if gc('count')>16384 then error('Lua memory budget exceeded (16 MB soft limit)',0) end
end
if debugMode then
  -- Step-through debugging: pause before each line of the script (not library code) and show its variables.
  local stepping = true
  local getinfo, getlocal = debug.getinfo, debug.getlocal
  env.breakpoint = function() stepping = true end
  debug.sethook(function(ev, line)
    if ev == 'count' then return check() end
    if not stepping then return end
    local info = getinfo(2, 'S')
    if not info or info.source ~= '@automation' then return end
    local vars, i = {}, 1
    while true do
      local n, v = getlocal(2, i)
      if not n then break end
      if n:sub(1, 1) ~= '(' then vars[n] = (show(v) or 'nil'):sub(1, 300) end
      i = i + 1
    end
    local r = host('__debug', {line = line, locals = vars})
    if r.error then error(r.error, 0) end
    stepping = r.value ~= 'continue'
  end, 'l', 2000)
else
  env.breakpoint = function() end
  debug.sethook(check,'',2000)
end
-- What the script returns is its result (shown in Activity, and read out when Gemini runs it).
local returned=table.pack(chunk())
debug.sethook()
if returned.n>0 and returned[1]~=nil then host('__result',{value=show(returned[1])}) end
