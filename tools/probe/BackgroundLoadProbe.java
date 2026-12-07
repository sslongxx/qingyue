package com.QingYue.viewer.probe;

import com.QingYue.viewer.BackgroundLoad;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 后台加载模板的回归（v2.8.2）。
 *
 * BackgroundLoad 把 docx / pptx / epub 三处「开线程解析 → 回主线程」收成一处，
 * 并新加了一条守卫：页面已销毁时丢弃回调。这个探针钉住三条路径：
 *  1. 解析成功 → ok 收到结果，且回调确实发生在 Poster 指定的线程上；
 *  2. 解析抛异常 → fail 收到同一个异常对象，ok 不被调用；
 *  3. 解析期间页面销毁（Alive 返回 false）→ ok / fail 都不被调用。
 *
 * Poster 用「直接执行」代替 runOnUiThread，Alive 用一个可翻转的开关，所以整个探针
 * 在纯 JVM 上就能跑完，不需要 Activity。
 *
 * 用法： bash tools/run_probe.sh com.QingYue.viewer.probe.BackgroundLoadProbe
 */
public final class BackgroundLoadProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    /** 同步执行 Poster：回调在哪条线程 post 就在哪条线程跑，方便比对线程名。 */
    private static final BackgroundLoad.Poster DIRECT = new BackgroundLoad.Poster() {
        @Override
        public void post(Runnable r) {
            r.run();
        }
    };

    /** 等待后台线程结束，最多 5 秒，超时按失败处理。 */
    private static boolean await(CountDownLatch latch) {
        try {
            return latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    public static void main(String[] args) throws Exception {
        // ---- 1. 成功路径 ----
        final CountDownLatch okLatch = new CountDownLatch(1);
        final AtomicReference<String> okValue = new AtomicReference<String>();
        final AtomicInteger okCalls = new AtomicInteger();
        final AtomicInteger failCalls = new AtomicInteger();
        final String jobThreadName = "probe-ok-thread";
        final AtomicReference<String> seenJobThread = new AtomicReference<String>();

        BackgroundLoad.load(jobThreadName, new BackgroundLoad.Job<String>() {
            @Override
            public String run() {
                seenJobThread.set(Thread.currentThread().getName());
                return "模型";
            }
        }, new BackgroundLoad.Done<String>() {
            @Override
            public void run(String v) {
                okValue.set(v);
                okCalls.incrementAndGet();
                okLatch.countDown();
            }
        }, new BackgroundLoad.Done<Exception>() {
            @Override
            public void run(Exception e) {
                failCalls.incrementAndGet();
                okLatch.countDown();
            }
        }, DIRECT, new BackgroundLoad.Alive() {
            @Override
            public boolean get() {
                return true;
            }
        });

        check("成功：回调在 5 秒内到达", await(okLatch), null);
        check("成功：ok 收到解析结果", "模型".equals(okValue.get()), String.valueOf(okValue.get()));
        check("成功：ok 恰好调用 1 次", okCalls.get() == 1, "calls=" + okCalls.get());
        check("成功：fail 不被调用", failCalls.get() == 0, "calls=" + failCalls.get());
        check("成功：job 跑在指定名字的线程上",
                jobThreadName.equals(seenJobThread.get()), String.valueOf(seenJobThread.get()));

        // ---- 2. 失败路径 ----
        final CountDownLatch failLatch = new CountDownLatch(1);
        final AtomicReference<Throwable> seenError = new AtomicReference<Throwable>();
        final AtomicInteger okCalls2 = new AtomicInteger();
        final RuntimeException boom = new RuntimeException("故意解析失败");

        BackgroundLoad.load("probe-fail-thread", new BackgroundLoad.Job<String>() {
            @Override
            public String run() {
                throw boom;
            }
        }, new BackgroundLoad.Done<String>() {
            @Override
            public void run(String v) {
                okCalls2.incrementAndGet();
                failLatch.countDown();
            }
        }, new BackgroundLoad.Done<Exception>() {
            @Override
            public void run(Exception e) {
                seenError.set(e);
                failLatch.countDown();
            }
        }, DIRECT, new BackgroundLoad.Alive() {
            @Override
            public boolean get() {
                return true;
            }
        });

        check("失败：回调在 5 秒内到达", await(failLatch), null);
        check("失败：fail 收到的是同一个异常对象", seenError.get() == boom, String.valueOf(seenError.get()));
        check("失败：ok 不被调用", okCalls2.get() == 0, "calls=" + okCalls2.get());

        // ---- 3. 页面已销毁 ----
        final CountDownLatch deadLatch = new CountDownLatch(1);
        final AtomicInteger deadCalls = new AtomicInteger();

        BackgroundLoad.load("probe-dead-thread", new BackgroundLoad.Job<String>() {
            @Override
            public String run() {
                return "没人要的结果";
            }
        }, new BackgroundLoad.Done<String>() {
            @Override
            public void run(String v) {
                deadCalls.incrementAndGet();
                deadLatch.countDown();
            }
        }, new BackgroundLoad.Done<Exception>() {
            @Override
            public void run(Exception e) {
                deadCalls.incrementAndGet();
                deadLatch.countDown();
            }
        }, DIRECT, new BackgroundLoad.Alive() {
            @Override
            public boolean get() {
                return false;       // 页面已退出
            }
        });

        // Poster 是同步的，load 返回时后台线程可能还没跑完；这里等到线程结束再看计数
        Thread.sleep(300);
        check("页面销毁：ok / fail 都不触发", deadCalls.get() == 0, "calls=" + deadCalls.get());

        // ---- 4. job 返回 null 不算失败 ----
        final CountDownLatch nullLatch = new CountDownLatch(1);
        final AtomicInteger nullOk = new AtomicInteger();
        final AtomicInteger nullFail = new AtomicInteger();
        BackgroundLoad.load("probe-null-thread", new BackgroundLoad.Job<String>() {
            @Override
            public String run() {
                return null;
            }
        }, new BackgroundLoad.Done<String>() {
            @Override
            public void run(String v) {
                nullOk.incrementAndGet();
                nullLatch.countDown();
            }
        }, new BackgroundLoad.Done<Exception>() {
            @Override
            public void run(Exception e) {
                nullFail.incrementAndGet();
                nullLatch.countDown();
            }
        }, DIRECT, new BackgroundLoad.Alive() {
            @Override
            public boolean get() {
                return true;
            }
        });
        check("返回 null：仍走 ok 分支", await(nullLatch) && nullOk.get() == 1 && nullFail.get() == 0,
                "ok=" + nullOk.get() + " fail=" + nullFail.get());

        System.out.println();
        if (failed == 0) {
            System.out.println("BACKGROUND_LOAD_PROBE_RESULT=OK");
            System.exit(0);
        }
        System.out.println("BACKGROUND_LOAD_PROBE_RESULT=FAILED(" + failed + ")");
        System.exit(2);
    }
}
