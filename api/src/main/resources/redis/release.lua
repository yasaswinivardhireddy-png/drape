-- Returns an order's reserved units to stock (payment failed or the reservation expired). Idempotent:
-- once the reservation hash is gone there is nothing left to return.
-- KEYS[1] = reservation hash, KEYS[2] = expiry zset; ARGV[1] = order id
local held = redis.call('HGETALL', KEYS[1])
for i = 1, #held, 2 do
  redis.call('INCRBY', held[i], held[i + 1])
end
redis.call('DEL', KEYS[1])
redis.call('ZREM', KEYS[2], ARGV[1])
return #held / 2