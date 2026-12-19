package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 左滑回复位移纯函数单测（SwipeToReply.kt）：Element X 结构——触发距离内
 * 1:1 跟手，过后 1/3 阻尼，上限钳制；松手触发只看是否达到触发距离。
 */
class SwipeToReplyTest {

    private val trigger = 200f
    private val max = 300f

    @Test
    fun damped_followsFingerOneToOne_belowTrigger() {
        assertEquals(-100f, dampedSwipeOffset(0f, -100f, trigger, max), 0.001f)
        assertEquals(-199f, dampedSwipeOffset(-100f, -99f, trigger, max), 0.001f)
    }

    @Test
    fun damped_thirdAfterTrigger() {
        // -200 触发点后再拖 -90：只进 30。
        assertEquals(-230f, dampedSwipeOffset(-200f, -90f, trigger, max), 0.001f)
    }

    @Test
    fun damped_clampsAtMax() {
        assertEquals(-300f, dampedSwipeOffset(-290f, -100f, trigger, max), 0.001f)
        assertEquals(-300f, dampedSwipeOffset(0f, -10_000f, trigger, max), 0.001f)
    }

    @Test
    fun damped_beyondTrigger_neverMovesBack() {
        // 已在触发距离外再往左拖：位移只增不减（1/3 计入），不回弹。
        assertEquals(-260f, dampedSwipeOffset(-250f, -30f, trigger, max), 0.001f)
        val after = dampedSwipeOffset(-250f, -30f, trigger, max)
        assertTrue(after < -250f)
    }

    @Test
    fun damped_rightDragOnlyReturns_neverPositive() {
        assertEquals(-70f, dampedSwipeOffset(-100f, 30f, trigger, max), 0.001f)
        assertEquals(0f, dampedSwipeOffset(-10f, 30f, trigger, max), 0.001f)
        assertEquals(0f, dampedSwipeOffset(0f, 50f, trigger, max), 0.001f)
    }

    @Test
    fun shouldTrigger_atAndBeyondTrigger() {
        assertTrue(swipeShouldTrigger(-200f, trigger))
        assertTrue(swipeShouldTrigger(-250f, trigger))
        assertFalse(swipeShouldTrigger(-199f, trigger))
        assertFalse(swipeShouldTrigger(0f, trigger))
    }
}
