package com.QingYue.viewer;

/**
 * 「后台线程解析 → 回主线程刷界面」的模板（v2.8.2 从 ReaderActivity 抽出来）。
 *
 * docx / pptx / epub 三种格式打开时都要走同一套：开一个线程解析，成功后把结果
 * 交给主线程显示，失败后把异常信息交给主线程提示。以前三处各抄了一遍（线程名、
 * try/catch、runOnUiThread 全是复制粘贴），改一处漏两处。这里收口成一处，并补上
 * 以前缺的一条守卫：
 *
 * 解析期间用户可能已经退出页面。Activity 销毁后 runOnUiThread 里的 Runnable 照样
 * 会执行，拿着已经没用的 View 对象继续 setDocument / setText —— 不一定崩，但是
 * 在给一个再也看不见的界面做排版，白费功夫还占内存。所以回调前先问一下
 * {@link Alive}，页面没了就安静地丢掉结果。
 *
 * 这个类不依赖任何 android.*：主线程投递（{@link Poster}）和存活判断都由调用方注入。
 * Activity 传 runOnUiThread + isFinishing/isDestroyed；JVM 探针传「直接执行」+「恒为 true」
 * 就能把成功 / 失败 / 页面已销毁 三条路径全部钉住。
 */
public final class BackgroundLoad {

    /** 后台线程里跑的解析工作，允许抛异常。 */
    public interface Job<T> {
        T run() throws Exception;
    }

    /** 主线程回调：成功时带解析结果，失败时带异常。 */
    public interface Done<T> {
        void run(T value);
    }

    /** 把 Runnable 投递到调用方指定的线程（Activity 用 runOnUiThread）。 */
    public interface Poster {
        void post(Runnable r);
    }

    /** 回调前问一句「接收方还活着吗」，false 则丢弃本次结果。 */
    public interface Alive {
        boolean get();
    }

    private BackgroundLoad() {
    }

    /**
     * 开一个名为 threadName 的线程执行 job；结束后无论成败，都经 poster 回到调用方线程，
     * 并在 alive 为 false 时丢弃结果。
     *
     * 用一个元素的数组把结果带进匿名内部类（Java 8 匿名类只能捕获 final 变量）。
     * error 和 result 互斥：有 error 时 result 为 null，不会误把失败当成「解析出 null」。
     */
    public static <T> void load(String threadName, final Job<T> job, final Done<T> ok,
                         final Done<Exception> fail, final Poster poster, final Alive alive) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                final Object[] result = new Object[1];
                final Exception[] error = new Exception[1];
                try {
                    result[0] = job.run();
                } catch (Exception e) {
                    error[0] = e;
                }
                poster.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!alive.get()) return;        // 页面已销毁：结果作废
                        if (error[0] != null) {
                            fail.run(error[0]);
                        } else {
                            @SuppressWarnings("unchecked")
                            T value = (T) result[0];
                            ok.run(value);
                        }
                    }
                });
            }
        }, threadName);
        t.start();
    }
}
