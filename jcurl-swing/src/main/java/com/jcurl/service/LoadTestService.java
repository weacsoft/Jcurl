package com.jcurl.service;

import com.jcurl.model.LoadTestConfig;
import com.jcurl.model.LoadTestResult;
import com.jcurl.model.LoadTestResult.MetricPoint;
import com.jcurl.model.RequestNode;
import com.jcurl.model.dto.RequestConfig;
import com.jcurl.model.dto.ResponseData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 性能测试执行引擎。
 * <p>
 * 支持负载模型: fixed(已实现); rampup / spike / peak 已在配置与对话框中定义, 尚未实现。
 * 使用线程池模拟虚拟用户(VUs), 每个 VU 循环执行请求序列。
 */
public class LoadTestService {
    private static final Logger log = LoggerFactory.getLogger(LoadTestService.class);

    /** 暂停等待的单个片段上限 (毫秒): 保证暂停期间不空转, 又能及时响应 stop 与测试到期 */
    private static final long PAUSE_POLL_MS = 250;
    /** 请求间隔的可中断分段上限 (毫秒): 停止时最长等待一个分段即退出 */
    private static final long SLEEP_CHUNK_MS = 250;

    /** HTTP 引擎供应商: 引擎延迟构造 (首次取用时才触发 OkHttp 类加载), 避免拖慢启动 */
    private final java.util.function.Supplier<HttpEngineService> httpEngineSupplier;
    private final VariableResolver variableResolver;

    /** execute() 互斥锁: 保证同一时刻只有一个测试在运行 (停止后新测试必须等旧测试真正收尾) */
    private final Object executeLock = new Object();
    private volatile boolean running = false;
    /** 暂停/停止的等待通知锁: resume()/stop() 均 notifyAll, VU 线程 wait 等待, 避免轮询自旋 */
    private final Object pauseLock = new Object();
    private volatile boolean paused = false;

    public LoadTestService(java.util.function.Supplier<HttpEngineService> httpEngineSupplier,
                           VariableResolver variableResolver) {
        this.httpEngineSupplier = httpEngineSupplier;
        this.variableResolver = variableResolver;
    }

    /**
     * 执行性能测试。
     *
     * @param config 测试配置
     * @param listener 实时监控回调 (每秒调用一次), 可为 null
     * @return 测试结果; 若已有测试在运行 (含上一次停止后尚未收尾), 返回 null
     */
    public LoadTestResult execute(LoadTestConfig config, LoadTestListener listener) {
        synchronized (executeLock) {
            if (running) {
                log.warn("已有性能测试在运行, 拒绝重入");
                return null;
            }
            running = true;
            paused = false;
            try {
                return runTest(config, listener);
            } finally {
                running = false;
                // 唤醒可能仍在暂停等待中的 VU 线程
                synchronized (pauseLock) {
                    pauseLock.notifyAll();
                }
            }
        }
    }

    private LoadTestResult runTest(LoadTestConfig config, LoadTestListener listener) {
        LoadTestResult result = new LoadTestResult();

        final long startTime = System.currentTimeMillis();
        final long endTime = startTime + config.getDuration() * 1000L;

        int vuCount = config.getVirtualUsers();
        ExecutorService executor = Executors.newFixedThreadPool(vuCount);
        CountDownLatch latch = new CountDownLatch(vuCount);

        // 每个请求的统计
        final AtomicLong totalReq = new AtomicLong(0);
        final AtomicLong successReq = new AtomicLong(0);
        final AtomicLong failedReq = new AtomicLong(0);
        final AtomicLong totalTime = new AtomicLong(0);

        // 启动 VU 线程
        for (int i = 0; i < vuCount; i++) {
            final int vuIndex = i;
            executor.submit(() -> {
                try {
                    while (running && System.currentTimeMillis() < endTime) {
                        if (paused) {
                            waitForResume(endTime);
                            continue;
                        }
                        // 执行请求序列
                        for (RequestNode reqNode : config.getRequests()) {
                            if (!running || System.currentTimeMillis() >= endTime) break;
                            try {
                                RequestConfig reqConfig = RequestConfig.from(reqNode);
                                // 变量替换: URL / params / headers
                                reqConfig.setUrl(variableResolver.resolve(reqConfig.getUrl()));
                                reqConfig.setParams(variableResolver.resolveKeyValues(reqConfig.getParams()));
                                reqConfig.setHeaders(variableResolver.resolveKeyValues(reqConfig.getHeaders()));

                                ResponseData response = httpEngineSupplier.get().execute(reqConfig);

                                long elapsed = response.getResponseTime();
                                totalReq.incrementAndGet();
                                totalTime.addAndGet(elapsed);

                                if (response.isSuccess()) {
                                    successReq.incrementAndGet();
                                } else {
                                    failedReq.incrementAndGet();
                                }

                                // 直方图与最小/最大在同一把锁内更新, 保证插值上界一致;
                                // 首个样本时以该值初始化最小值 (minResponseTime 无样本时为 0)
                                synchronized (result) {
                                    result.recordResponseTime(elapsed);
                                    if (result.getMinResponseTime() == 0 || elapsed < result.getMinResponseTime()) {
                                        result.setMinResponseTime(elapsed);
                                    }
                                    if (elapsed > result.getMaxResponseTime()) {
                                        result.setMaxResponseTime(elapsed);
                                    }
                                }

                                if (config.getRequestInterval() > 0) {
                                    interruptibleSleep(config.getRequestInterval(), endTime);
                                }
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                return; // 收到中断 (停止/关闭), 立即退出该 VU
                            } catch (Exception e) {
                                failedReq.incrementAndGet();
                                totalReq.incrementAndGet();
                                log.debug("VU {} 请求失败: {}", vuIndex, e.getMessage());
                            }
                        }
                    }
                } finally {
                    latch.countDown();
                }
            });
        }

        // 监控线程: 每秒采集指标
        Thread monitorThread = new Thread(() -> {
            long lastTotalReq = 0;
            while (running && System.currentTimeMillis() < endTime) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    break;
                }
                long now = System.currentTimeMillis();
                long currentTotal = totalReq.get();
                long intervalReqs = currentTotal - lastTotalReq;
                double throughput = intervalReqs; // req/s (1秒间隔)

                long currentTotalTime = totalTime.get();
                double avgRt = currentTotal > 0 ? (double) currentTotalTime / currentTotal : 0;
                double errRate = currentTotal > 0 ? (double) failedReq.get() / currentTotal * 100 : 0;

                MetricPoint point = new MetricPoint(now - startTime, vuCount, avgRt, errRate, throughput);
                result.getTimeline().add(point);

                if (listener != null) {
                    listener.onMetric(point);
                }

                lastTotalReq = currentTotal;
            }
        });
        monitorThread.setDaemon(true);
        monitorThread.start();

        // 等待所有 VU 完成
        try {
            latch.await();
        } catch (InterruptedException e) {
            log.warn("测试被中断");
        }

        executor.shutdownNow();

        long actualEndTime = System.currentTimeMillis();
        result.setTestDuration(actualEndTime - startTime);
        result.setTotalRequests(totalReq.get());
        result.setSuccessRequests(successReq.get());
        result.setFailedRequests(failedReq.get());
        result.setTotalResponseTime(totalTime.get());

        // 无成功样本时最小值保持 0 (LoadTestResult 以 0 表示尚无样本)

        // 检查通过条件
        checkPassCriteria(result, config);

        if (listener != null) {
            listener.onComplete(result);
        }

        return result;
    }

    /**
     * 暂停等待: 以 wait/notifyAll 挂起, 不消耗 CPU;
     * 被 resume()/stop() 唤醒后返回, 由外层循环重新判断状态;
     * 每段等待后检查测试时长, 暂停跨越 endTime 后恢复即退出。
     *
     * @param endTime 当前测试的结束时间戳 (毫秒)
     */
    private void waitForResume(long endTime) {
        synchronized (pauseLock) {
            while (paused && running && System.currentTimeMillis() < endTime) {
                try {
                    pauseLock.wait(PAUSE_POLL_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /**
     * 可中断的分段休眠: 休眠至 min(now+totalMs, endTime), 但单段不超过
     * {@link #SLEEP_CHUNK_MS}, 使停止后最长等待一个分段即退出。
     *
     * @throws InterruptedException 收到中断 (线程被 shutdownNow) 时抛出, 由调用方退出 VU
     */
    private void interruptibleSleep(long totalMs, long endTime) throws InterruptedException {
        long deadline = Math.min(System.currentTimeMillis() + totalMs, endTime);
        long remaining = deadline - System.currentTimeMillis();
        while (remaining > 0) {
            long chunk = Math.min(SLEEP_CHUNK_MS, remaining);
            Thread.sleep(chunk);
            remaining = deadline - System.currentTimeMillis();
        }
    }

    private void checkPassCriteria(LoadTestResult result, LoadTestConfig config) {
        if (config.getMaxAvgResponseTime() > 0) {
            if (result.getAverageResponseTime() > config.getMaxAvgResponseTime()) {
                result.setPassed(false);
                result.setFailureReason("平均响应时间 " + String.format("%.1f", result.getAverageResponseTime()) +
                    "ms 超过上限 " + config.getMaxAvgResponseTime() + "ms");
                return;
            }
        }
        if (config.getMaxErrorRate() > 0) {
            if (result.getErrorRate() > config.getMaxErrorRate()) {
                result.setPassed(false);
                result.setFailureReason("错误率 " + String.format("%.1f", result.getErrorRate()) +
                    "% 超过上限 " + config.getMaxErrorRate() + "%");
            }
        }
    }

    /**
     * 停止测试: 置停止标志并唤醒所有暂停等待, 使 VU 线程尽快退出;
     * 正在执行的 HTTP 请求无法中途取消, 会在当前请求完成后退出。
     * 新测试在旧测试完全收尾前由 execute() 的互斥锁拒绝, 不会并发。
     */
    public void stop() {
        running = false;
        paused = false;
        synchronized (pauseLock) {
            pauseLock.notifyAll();
        }
    }

    public void pause() {
        paused = true;
    }

    public void resume() {
        paused = false;
        synchronized (pauseLock) {
            pauseLock.notifyAll();
        }
    }

    public boolean isRunning() {
        return running;
    }

    /**
     * 测试监听器接口。
     */
    public interface LoadTestListener {
        void onMetric(MetricPoint point);
        void onComplete(LoadTestResult result);
    }
}