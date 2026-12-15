package com.ticketing.adapter.redis;

import com.ticketing.core.domain.Sales.Lease;
import com.ticketing.core.port.QueuePort;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class RedisQueueAdapter implements QueuePort {
    private static final DefaultRedisScript<List> QUEUE = new DefaultRedisScript<>("""
        if redis.call('EXISTS', KEYS[1]) == 0 then return {'DOWN'} end
        local action, user, token = ARGV[1], ARGV[2], ARGV[3]
        local time = redis.call('TIME')
        local now = tonumber(time[1])*1000 + math.floor(tonumber(time[2])/1000)
        if action == 'ADMIT' then
          local bucket = time[1]
          if redis.call('HGET', KEYS[7], 'second') ~= bucket then
            redis.call('HSET', KEYS[7], 'second', bucket, 'used', 0)
          end
          local remaining = 20 - tonumber(redis.call('HGET', KEYS[7], 'used'))
          if remaining <= 0 then return {'OK'} end
          local users = redis.call('ZRANGE', KEYS[3], 0, remaining-1)
          for i, buyer in ipairs(users) do
            redis.call('HSET', KEYS[4], buyer, ARGV[i+1])
            redis.call('HSET', KEYS[5], buyer, now+30000)
            redis.call('ZREM', KEYS[3], buyer)
          end
          redis.call('HINCRBY', KEYS[7], 'used', #users)
          return {'OK'}
        end
        local lease = redis.call('HGET', KEYS[4], user)
        local expiry = tonumber(redis.call('HGET', KEYS[5], user) or '0')
        if action == 'VALID' then
          if lease and lease == token and now < expiry then return {'OK'} end
          return {'INVALID'}
        end
        if lease and now < expiry then
          return {'ADMITTED', redis.call('HGET', KEYS[6], user), lease, tostring(expiry)}
        end
        local rank = redis.call('ZRANK', KEYS[3], user)
        if not rank and action == 'JOIN' then
          local position = redis.call('INCR', KEYS[2])
          redis.call('HSET', KEYS[6], user, position)
          redis.call('ZADD', KEYS[3], position, user)
          redis.call('HDEL', KEYS[4], user)
          redis.call('HDEL', KEYS[5], user)
          rank = redis.call('ZRANK', KEYS[3], user)
        end
        if rank then return {'WAITING', tostring(rank+1)} end
        if lease then return {'EXPIRED'} end
        return {'NOT_JOINED'}
        """, List.class);

    private final StringRedisTemplate redis;

    public RedisQueueAdapter(StringRedisTemplate redis) { this.redis = redis; }

    private List<String> keys(UUID event, long epoch) {
        String prefix = "sales:{" + event + "}:" + epoch + ":";
        return List.of("ready", "sequence", "waiting", "token", "expiry", "position", "budget")
            .stream().map(key -> prefix + key).toList();
    }

    @Override public void initialize(UUID event, long epoch) {
        try { redis.opsForValue().set(keys(event, epoch).get(0), "1"); }
        catch (DataAccessException e) { throw new Unavailable(e); }
    }

    @Override public Lease join(UUID event, long epoch, UUID user) { return lease(event, epoch, "JOIN", user); }
    @Override public Lease status(UUID event, long epoch, UUID user) { return lease(event, epoch, "STATUS", user); }

    private Lease lease(UUID event, long epoch, String action, UUID user) {
        List<?> result = execute(event, epoch, action, user.toString());
        String state = result.get(0).toString();
        return switch (state) {
            case "ADMITTED" -> new Lease(0L, state, result.get(2).toString(),
                Instant.ofEpochMilli(Long.parseLong(result.get(3).toString())));
            case "WAITING" -> new Lease(Long.valueOf(result.get(1).toString()), state, null, null);
            default -> new Lease(null, state, null, null);
        };
    }

    @Override public boolean valid(UUID event, long epoch, UUID user, String token) {
        return execute(event, epoch, "VALID", user.toString(), token == null ? "" : token).get(0).equals("OK");
    }

    @Override public void admit(UUID event, long epoch) {
        String[] args = new String[21];
        args[0] = "ADMIT";
        for (int i = 1; i < args.length; i++) args[i] = UUID.randomUUID().toString();
        execute(event, epoch, args);
    }

    private List<?> execute(UUID event, long epoch, String... args) {
        try {
            List<?> result = redis.execute(QUEUE, keys(event, epoch), (Object[]) args);
            if (result == null || result.isEmpty() || result.get(0).equals("DOWN")) throw new Unavailable(null);
            return result;
        } catch (DataAccessException e) {
            throw new Unavailable(e);
        }
    }
}
