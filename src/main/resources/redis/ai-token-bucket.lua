-- 每个令牌用 60000 个单位表示，每毫秒补充每分钟的令牌数，保留小数进度。
local unit = 60000
local clock = redis.call('TIME')
local now = tonumber(clock[1]) * 1000 + math.floor(tonumber(clock[2]) / 1000)

-- 只计算当前余额和等待秒数，两个桶都通过后才写入。
local function inspect(key, capacity, rate)
    local state = redis.call('HMGET', key, 'units', 'updatedAt')
    local maximum = capacity * unit
    local balance = maximum
    if state[1] then
        local elapsed = math.max(0, now - tonumber(state[2]))
        balance = math.min(maximum, tonumber(state[1]) + elapsed * rate)
    end
    local wait = math.ceil(math.max(0, unit - balance) / (rate * 1000))
    return balance, wait
end

local user, userWait = inspect(KEYS[1], tonumber(ARGV[1]), tonumber(ARGV[2]))
local global, globalWait = inspect(KEYS[2], tonumber(ARGV[3]), tonumber(ARGV[4]))
local wait = math.max(userWait, globalWait)
if wait > 0 then return wait end

-- 同一脚本内各扣一个令牌，闲置两分钟自动回收。
local function consume(key, balance)
    redis.call('HSET', key, 'units', balance - unit, 'updatedAt', now)
    redis.call('EXPIRE', key, 120)
end

consume(KEYS[1], user)
consume(KEYS[2], global)
return 0
