-- Makes a reservation permanent (the order is paid): the units stay out of stock, the hold is dropped.
-- KEYS[1] = reservation hash, KEYS[2] = expiry zset; ARGV[1] = order id
local existed = redis.call('DEL', KEYS[1])
redis.call('ZREM', KEYS[2], ARGV[1])
return existed