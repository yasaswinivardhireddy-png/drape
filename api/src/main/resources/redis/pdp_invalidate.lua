-- Invalidates a product page for a catalog change at ARGV[1] (version) and remembers the version, so a
-- reader that loaded an older version before the change cannot put it back into the cache.
-- KEYS[1] = pdp:<id>, KEYS[2] = pdp:minver:<id>
-- ARGV[1] = version, ARGV[2] = how long to remember the version, in milliseconds
local current = tonumber(redis.call('GET', KEYS[2]) or '0')
if tonumber(ARGV[1]) > current then
  redis.call('SET', KEYS[2], ARGV[1], 'PX', ARGV[2])
end
return redis.call('DEL', KEYS[1])