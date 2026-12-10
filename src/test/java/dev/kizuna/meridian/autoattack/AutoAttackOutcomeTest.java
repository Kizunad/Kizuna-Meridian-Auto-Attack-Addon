package dev.kizuna.meridian.autoattack;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** 答复包的结果序号来回一致，不认识的序号按「没有」处理（客户端只挥拳）。 */
public final class AutoAttackOutcomeTest {
    @Test
    public void outcomeRoundTripsAndUnknownMeansNone() {
        // 每个结果按序号来回不变；越界序号落到 NONE。
        for (AutoAttackOutcome outcome : AutoAttackOutcome.values()) {
            assertEquals(outcome, AutoAttackPayloads.Result.of(1, outcome, "").decoded());
        }
        assertEquals(AutoAttackOutcome.NONE, new AutoAttackPayloads.Result(1, 99, "").decoded());
        assertEquals(AutoAttackOutcome.NONE, new AutoAttackPayloads.Result(1, -1, "").decoded());
    }
}
