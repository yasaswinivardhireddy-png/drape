-- Caches a product page unless a newer version of the style has already been announced.
-- KEYS[1] = pdp:<id>, KEYS[2] = pdp:minver:<id>
-- ARGV[1] = json, ARGV[2] = version of json, ARGV[3] = ttl in milliseconds
local minVersion = tonumber(redis.call('GET', KEYS[2]) or '0')
if tonumber(ARGV[2]) < minVersion then
  return 0
end
redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[3])
return 1