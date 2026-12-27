-- Race-safe conditional cleanup for a single potentially stale rider.
-- Computes elapsed time atomically using Redis TIME so a concurrent fresh ping is never removed.
-- KEYS[1] = GEO index (tomato:riders:geo)
-- KEYS[2] = last-seen sorted set (tomato:riders:last_seen)
-- KEYS[3] = per-rider location snapshot hash (tomato:rider:{id}:location)
-- ARGV[1] = rider UUID string
-- ARGV[2] = offline threshold in milliseconds

local t = redis.call('TIME')
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local threshold_ms = tonumber(ARGV[2])

local last_seen_raw = redis.call('ZSCORE', KEYS[2], ARGV[1])
if last_seen_raw == false then
    redis.call('ZREM', KEYS[1], ARGV[1])
    redis.call('DEL', KEYS[3])
    return 1
end

local last_seen_ms = tonumber(last_seen_raw)
if (now_ms - last_seen_ms) >= threshold_ms then
    redis.call('ZREM', KEYS[1], ARGV[1])
    redis.call('ZREM', KEYS[2], ARGV[1])
    redis.call('DEL', KEYS[3])
    return 1
end

return 0
