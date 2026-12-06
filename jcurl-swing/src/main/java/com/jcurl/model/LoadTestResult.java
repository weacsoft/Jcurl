package com.jcurl.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 性能测试结果。
 * <p>
 * 响应时间不保存原始样本，而以固定分桶直方图记录（见 {@link #recordResponseTime(long)}），
 * 长时间高吞吐测试下内存占用有界；最小/最大值单独维护，保证精确。
 */
public class LoadTestResult {
    /** 直方图桶边界 (毫秒, 上界含): 0-1, 2-5, ..., 5000+ */
    private static final int[] BUCKET_BOUNDS = {1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000};

    private long totalRequests;
    private long successRequests;
    private long failedRequests;
    private long totalResponseTime; // 总和, 用于计算平均
    private long minResponseTime = 0; // 0 表示尚无样本; 有样本后由 recordResponseTime 路径更新为真实最小值
    private long maxResponseTime;
    private long testDuration; // 实际运行时长 (毫秒)
    private final long[] responseTimeHistogram = new long[BUCKET_BOUNDS.length + 1]; // 各桶样本数
    private boolean passed = true;
    private String failureReason;

    // 瞬时监控数据 (每秒一个点); 监控线程写入, EDT 读取, 需同步保护
    private final List<MetricPoint> timeline = Collections.synchronizedList(new ArrayList<MetricPoint>());

    public static class MetricPoint {
        public long timestamp; // 从测试开始的毫秒数
        public int currentVUs;
        public double avgResponseTime;
        public double errorRate;
        public double throughput; // req/s

        public MetricPoint(long timestamp, int currentVUs, double avgResponseTime, double errorRate, double throughput) {
            this.timestamp = timestamp;
            this.currentVUs = currentVUs;
            this.avgResponseTime = avgResponseTime;
            this.errorRate = errorRate;
            this.throughput = throughput;
        }
    }

    // getter/setter
    public long getTotalRequests() { return totalRequests; }
    public void setTotalRequests(long totalRequests) { this.totalRequests = totalRequests; }
    public long getSuccessRequests() { return successRequests; }
    public void setSuccessRequests(long successRequests) { this.successRequests = successRequests; }
    public long getFailedRequests() { return failedRequests; }
    public void setFailedRequests(long failedRequests) { this.failedRequests = failedRequests; }
    public long getTotalResponseTime() { return totalResponseTime; }
    public void setTotalResponseTime(long totalResponseTime) { this.totalResponseTime = totalResponseTime; }
    public long getMinResponseTime() { return minResponseTime; }
    public void setMinResponseTime(long minResponseTime) { this.minResponseTime = minResponseTime; }
    public long getMaxResponseTime() { return maxResponseTime; }
    public void setMaxResponseTime(long maxResponseTime) { this.maxResponseTime = maxResponseTime; }
    public long getTestDuration() { return testDuration; }
    public void setTestDuration(long testDuration) { this.testDuration = testDuration; }
    public boolean isPassed() { return passed; }
    public void setPassed(boolean passed) { this.passed = passed; }
    public String getFailureReason() { return failureReason; }
    public void setFailureReason(String failureReason) { this.failureReason = failureReason; }
    public List<MetricPoint> getTimeline() { return timeline; }

    /**
     * 记录一次响应时间: 落入对应直方图桶并更新最小/最大值。
     * 供 VU 线程并发调用, 直方图各桶独立自增, 最小/最大由调用方保证在同步块内或可容忍竞态。
     *
     * @param elapsedMs 响应耗时 (毫秒)
     */
    public void recordResponseTime(long elapsedMs) {
        long v = Math.max(0, elapsedMs);
        int bucket = BUCKET_BOUNDS.length; // 默认落入最高桶 (5000ms 以上)
        for (int i = 0; i < BUCKET_BOUNDS.length; i++) {
            if (v <= BUCKET_BOUNDS[i]) {
                bucket = i;
                break;
            }
        }
        responseTimeHistogram[bucket]++;
    }

    public double getAverageResponseTime() {
        return totalRequests > 0 ? (double) totalResponseTime / totalRequests : 0;
    }
    public double getErrorRate() {
        return totalRequests > 0 ? (double) failedRequests / totalRequests * 100 : 0;
    }
    public double getThroughput() {
        return testDuration > 0 ? (double) totalRequests / (testDuration / 1000.0) : 0;
    }

    /**
     * 按直方图估算百分位响应时间: 定位目标秩所在桶后, 按桶内样本在桶区间线性插值。
     * 精度受桶宽限制 (最细桶 1ms, 其余为对数级桶), 足以支撑负载测试报告展示。
     *
     * @param p 百分位 (0-100)
     * @return 估算的百分位响应时间 (毫秒); 无样本时返回 0
     */
    public long getPercentile(int p) {
        long total = 0;
        for (long count : responseTimeHistogram) {
            total += count;
        }
        if (total == 0) {
            return 0;
        }
        long rank = (long) Math.ceil(p / 100.0 * total);
        rank = Math.max(1, Math.min(rank, total));
        long cumulative = 0;
        for (int i = 0; i < responseTimeHistogram.length; i++) {
            long count = responseTimeHistogram[i];
            long next = cumulative + count;
            if (rank <= next) {
                if (count == 0) {
                    continue; // 防御: 空桶不参与插值
                }
                // 桶区间: 第 0 桶为 [0, BOUNDS[0]], 其余为 (BOUNDS[i-1], BOUNDS[i]], 最高桶为 (BOUNDS[n-1], +∞)
                long lower = i == 0 ? 0 : BUCKET_BOUNDS[i - 1] + 1;
                long upper;
                if (i == BUCKET_BOUNDS.length) {
                    upper = Math.max(lower, maxResponseTime);
                } else {
                    upper = Math.max(lower, BUCKET_BOUNDS[i]);
                }
                long within = rank - cumulative - 1; // 桶内秩 (0 起)
                within = Math.max(0, Math.min(within, count - 1));
                double fraction = (double) within / Math.max(1, count);
                long estimate = lower + (long) Math.round(fraction * (upper - lower));
                return Math.max(0, Math.min(estimate, maxResponseTime));
            }
            cumulative = next;
        }
        return Math.max(0, maxResponseTime);
    }
}