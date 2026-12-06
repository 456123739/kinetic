package com.kinetic.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 令牌桶的语义：额度用尽时必须返回 false。
 *
 * <p>这条之所以重要：{@code ServerDrivenPlayerPropertiesTracker.broadcastPending}
 * 曾经"先清 pending 再 request()"，被拒绝时整条状态更新被静默丢弃。
 * 本测试证明拒绝是**可达到的**，因此那个丢弃路径真实存在（修复见该类注释）。
 */
class TokenBucketTest {

    @Test
    void exhaustedBucketRefuses() {
        TokenBucket bucket = new TokenBucket(2, 1.0F); // 容量 2，每秒 1 个
        assertTrue(bucket.request(), "第 1 次应通过");
        assertTrue(bucket.request(), "第 2 次应通过");
        assertFalse(bucket.request(), "额度用尽后必须拒绝——否则丢弃路径不成立");
    }
}
