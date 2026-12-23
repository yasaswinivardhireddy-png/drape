-- Reserves stock for every line of a cart, or for none of them.
-- KEYS[1] = reservation hash for the order, KEYS[2] = expiry zset, KEYS[3..n] = stock counters
-- ARGV[1] = order id, ARGV[2] = expiry deadline (epoch ms), ARGV[3..n] = quantity for KEYS[i]
-- Returns 1 if reserved, 2 if this order already holds the reservation (a retry),
-- or -i if line i (1-based) does not have enough stock (nothing is reserved in that case).
if redis.call('EXISTS', KEYS[1]) == 1 then
  return 2
end
local lines = #KEYS - 2
for i = 1, lines do
  local available = tonumber(redis.call('GET', KEYS[i + 2]) or '-1')
  if available < tonumber(ARGV[i + 2]) then
    return -i
  end
end
for i = 1, lines do
  redis.call('DECRBY', KEYS[i + 2], ARGV[i + 2])
  redis.call('HSET', KEYS[1], KEYS[i + 2], ARGV[i + 2])
end
redis.call('ZADD', KEYS[2], ARGV[2], ARGV[1])
return 1