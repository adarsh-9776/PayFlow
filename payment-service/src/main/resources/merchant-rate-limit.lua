-- One window per merchant, starting with the first accepted request.
local key = KEYS[1]
local limit = tonumber(ARGV[1])
local window = tonumber(ARGV[2])
local ttl = redis.call('PTTL', key)

if ttl == -2 then
    redis.call('SET', key, 1, 'PX', window)
    return {1, limit - 1, window}
end

-- Repair a counter that lost its expiry without resetting its usage.
if ttl == -1 then
    redis.call('PEXPIRE', key, window)
    ttl = window
end

local raw = redis.call('GET', key)
if not string.match(raw, '^[1-9]%d*$') or tonumber(raw) > 2147483647 then
    return redis.error_reply('Invalid rate counter')
end
local used = tonumber(raw)
if used >= limit then
    return {0, 0, ttl}
end

used = redis.call('INCR', key)
return {1, limit - used, ttl}
