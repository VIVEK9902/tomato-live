-- Atomic rider location update using Redis TIME as the single authoritative server clock.
-- KEYS[1] = GEO index (tomato:riders:geo)
-- KEYS[2] = last-seen sorted set (tomato:riders:last_seen)
-- KEYS[3] = per-rider location snapshot hash (tomato:rider:{id}:location)
-- ARGV[1] = rider UUID string
-- ARGV[2] = longitude (Redis GEOADD requires longitude FIRST)
-- ARGV[3] = latitude
-- ARGV[4] = snapshot TTL in seconds

local lat = tonumber(ARGV[3])
local lng = tonumber(ARGV[2])
if not lat or not lng or lat < -85.05112878 or lat > 85.05112878 or lng < -180 or lng > 180 then
    return redis.error_reply('INVALID_LOCATION')
end

local t = redis.call('TIME')
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

-- Never regress a strictly newer accepted observation.
local prev_raw = redis.call('ZSCORE', KEYS[2], ARGV[1])
if prev_raw ~= false and tonumber(prev_raw) > now_ms then
    return tonumber(prev_raw)
end

redis.call('GEOADD', KEYS[1], ARGV[2], ARGV[3], ARGV[1])
redis.call('ZADD', KEYS[2], now_ms, ARGV[1])
redis.call('HSET', KEYS[3], 'lat', ARGV[3], 'lng', ARGV[2], 'updated_at_ms', tostring(now_ms))
redis.call('EXPIRE', KEYS[3], tonumber(ARGV[4]))

return now_ms
