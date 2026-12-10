package dev.kizuna.meridian.autoattack;

/** 服务端对一次自动攻击请求的答复。 */
public enum AutoAttackOutcome {
    /** 挑出一式并照常请求施放；能不能放出来照旧由施放状态和动作栏告诉玩家。 */
    CAST,
    /** 没有够得着、能出的式（或目标不合规）：客户端照原版左键挥一下，不扣任何功法消耗。 */
    NONE,
    /** 正在放一式而且没有能接上的：什么也不做，等这一式走完。 */
    BUSY,
    /** 服务器关了自动攻击。 */
    DISABLED
}
