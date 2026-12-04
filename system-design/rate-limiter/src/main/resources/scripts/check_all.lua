-- check_all.lua: every limit for one request, checked and charged as one unit.
-- This is the script from article 271 with two additions, marked (+): a third kind of limit, the
-- sliding window counter from article 269, and each limit's remaining quota in the reply.
-- KEYS[i]: one key per limit, all with the same hash tag, e.g. rl:{acct_2209}:...
-- ARGV[i]: "gcra,<interval_ms>,<burst>" or "window,<limit>,<ttl_s>" or (+) "sliding,<limit>,<window_ms>"
-- Reply: {0, i, wait_ms} when limit i refuses (nothing was charged);
--        {1, 0, 0, a1, w1, a2, w2, ...} when all pass: (+) a = requests still available under
--        limit i, w = ms until that limit is back to full (bucket) or its window ends.
local t = redis.call('TIME')                         -- Redis's clock, not the callers'
local now = t[1] * 1000 + math.floor(t[2] / 1000)    -- milliseconds

-- (+) A sliding window counter keeps one hash per limit: window number n, its count, the previous count.
local function sliding(key, w)
  local h = redis.call('HMGET', key, 'n', 'cur', 'prev')
  local n, e = math.floor(now / w), now % w           -- e: ms elapsed in the current window
  local cur, prev = tonumber(h[2]) or 0, tonumber(h[3]) or 0
  if tonumber(h[1]) ~= n then                         -- a new window began: shift the counts
    prev = (tonumber(h[1]) == n - 1) and cur or 0
    cur = 0
  end
  return n, e, cur, prev, prev * (w - e) / w + cur   -- the last value is the estimate
end

local plan = {}
for i, key in ipairs(KEYS) do                        -- phase 1: check, write nothing
  local kind, a, b = string.match(ARGV[i], '(%a+),(%d+),(%d+)')
  a, b = tonumber(a), tonumber(b)
  if kind == 'sliding' then                          -- (+) a = limit, b = window W in ms
    local n, e, cur, prev, est = sliding(key, b)
    if est + 1 > a then                              -- wait until the estimate leaves room for one
      if cur + 1 <= a then return {0, i, math.ceil(b - b * (a - 1 - cur) / prev) - e} end
      return {0, i, b - e + math.ceil(b - b * (a - 1) / cur)}
    end
    plan[i] = {kind, n, cur + 1, prev, math.floor(a - est - 1), b - e, b}
  else
    local v = tonumber(redis.call('GET', key) or 0)
    if kind == 'gcra' then                           -- a = interval T, b = burst
      local tat = math.max(v, now) + a
      if tat - now > b * a then return {0, i, tat - b * a - now} end
      plan[i] = {kind, tat, a, b}
    else                                             -- a = limit, b = window TTL
      if v + 1 > a then return {0, i, redis.call('PTTL', key)} end
      plan[i] = {kind, b, a}
    end
  end
end
local reply = {1, 0, 0}
for i, key in ipairs(KEYS) do                        -- phase 2: all passed, charge all
  local p = plan[i]
  local kind, x = p[1], p[2]
  if kind == 'gcra' then
    redis.call('SET', key, string.format('%.0f', x), 'PX', string.format('%.0f', x - now))
    reply[#reply + 1] = math.floor((now + p[4] * p[3] - x) / p[3])   -- (+) whole tokens left
    reply[#reply + 1] = x - now
  elseif kind == 'window' then
    local count = redis.call('INCR', key); redis.call('EXPIRE', key, x, 'NX')
    reply[#reply + 1] = p[3] - count                                -- (+)
    reply[#reply + 1] = redis.call('PTTL', key)
  else                                               -- (+) sliding: store the shifted counts
    redis.call('HSET', key, 'n', string.format('%.0f', x), 'cur', p[3], 'prev', p[4])
    redis.call('PEXPIRE', key, p[6] + p[7])              -- kept until the next window ends
    reply[#reply + 1] = p[5]
    reply[#reply + 1] = p[6]
  end
end
return reply
