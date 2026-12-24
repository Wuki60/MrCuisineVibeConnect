package app.toque.core

import app.toque.core.machine.MachineLoop
import app.toque.core.machine.Transport
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Releasing the port takes too long: the caller is refused, so nobody resumes the port later. The loop must
 * open the link again by itself once the late release is over, unless another caller was given the port.
 */
class MachineLoopSuspendTest {
    private class Link(private val mayClose: CountDownLatch) : Transport {
        override val name = "link"
        @Volatile var closed = false
        private val done = CountDownLatch(1)
        override fun open() {}
        override fun write(frame: ByteArray) {}
        override fun read(buffer: ByteArray): Int {
            done.await()
            return -1
        }
        override fun close() {
            mayClose.await()
            closed = true
            done.countDown()
        }
    }

    private fun waitFor(condition: () -> Boolean): Boolean {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < until) Thread.sleep(5)
        return condition()
    }

    @Test
    fun aReleaseThatTimesOutDoesNotLeaveThePortSuspended() {
        val mayClose = CountDownLatch(1)
        val links = CopyOnWriteArrayList<Link>()
        val loop = MachineLoop(transportFactory = { Link(mayClose).also { links += it } }, periodMs = 1)
        try {
            loop.start()
            assertTrue(waitFor { links.size == 1 })
            assertThrows(TimeoutException::class.java) { loop.suspendPort() }
            mayClose.countDown()
            assertTrue("link not opened again", waitFor { links.size == 2 })
            assertFalse(loop.suspended)
        } finally {
            mayClose.countDown()
            loop.shutdown()
        }
    }

    @Test
    fun aReleaseThatTimesOutKeepsThePortOfTheNextCaller() {
        val mayClose = CountDownLatch(1)
        val links = CopyOnWriteArrayList<Link>()
        val loop = MachineLoop(transportFactory = { Link(mayClose).also { links += it } }, periodMs = 1)
        val callers = Executors.newFixedThreadPool(2)
        try {
            loop.start()
            assertTrue(waitFor { links.size == 1 })
            val first = callers.submit(Callable { loop.suspendPort() })
            Thread.sleep(1_500)
            val second = callers.submit(Callable { loop.suspendPort() })
            val refused = assertThrows(ExecutionException::class.java) { first.get(5, TimeUnit.SECONDS) }
            assertTrue(refused.cause is TimeoutException)
            mayClose.countDown()
            assertTrue(second.get(5, TimeUnit.SECONDS))
            loop.call { } // whatever was queued before has run
            assertTrue(loop.suspended)
            assertTrue("a link is open", links.all { it.closed })
        } finally {
            mayClose.countDown()
            callers.shutdownNow()
            loop.shutdown()
        }
    }
}
