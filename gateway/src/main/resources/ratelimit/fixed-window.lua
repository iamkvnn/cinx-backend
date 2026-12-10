-- Fixed-window counter: KEYS[1] is the counter, ARGV[1] the window in milliseconds. Returns the count so far.
local used = redis.call('INCR', KEYS[1])
if used == 1 then
    redis.call('PEXPIRE', KEYS[1], ARGV[1])
end
return used
