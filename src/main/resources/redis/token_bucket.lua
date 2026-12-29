-- Token bucket. Redis runs a script from start to finish without running any other
-- command in between, so two requests arriving together cannot both take the last token.
--
-- KEYS[1]  the bucket of one project
-- ARGV[1]  capacity: how many tokens a full bucket holds (the burst)
-- ARGV[2]  how many milliseconds it takes to refill one token
--
-- Returns {allowed, retry_after_ms}: allowed is 1 or 0; retry_after_ms is how long
-- until one token is available (0 when the request was allowed).

local capacity = tonumber(ARGV[1])
local refill_ms = tonumber(ARGV[2])

-- The clock of the Redis server, so that every gateway instance agrees on the time.
local time = redis.call('TIME')
local now_ms = time[1] * 1000 + math.floor(time[2] / 1000)

local bucket = redis.call('HMGET', KEYS[1], 'tokens', 'updated_ms')
local tokens = tonumber(bucket[1])
local updated_ms = tonumber(bucket[2])
if tokens == nil or updated_ms == nil then
    -- No bucket yet, or it expired: start full.
    tokens = capacity
    updated_ms = now_ms
end

-- Add what has refilled since the last request, up to a full bucket.
local elapsed_ms = math.max(0, now_ms - updated_ms)
tokens = math.min(capacity, tokens + elapsed_ms / refill_ms)

local allowed = 0
local retry_after_ms = 0
if tokens >= 1 then
    tokens = tokens - 1
    allowed = 1
else
    retry_after_ms = math.ceil((1 - tokens) * refill_ms)
end

redis.call('HSET', KEYS[1], 'tokens', tostring(tokens), 'updated_ms', now_ms)
-- An untouched bucket is full again after this long, so it can be forgotten.
redis.call('PEXPIRE', KEYS[1], math.ceil(capacity * refill_ms))

return { allowed, retry_after_ms }
