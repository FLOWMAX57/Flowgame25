package com.flowgame.netbooster;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** إحصائيات من قياسات حقيقية: الزمن والتذبذب والفقدان. */
final class NetStats {
    private int sent;
    private int lost;
    private int count;
    private long sum;
    private int min = Integer.MAX_VALUE;
    private int max;
    private int last = -1;
    private long jitterSum;
    private int jitterCount;
    private final List<Integer> recent = new ArrayList<>();

    /** ms أقل من صفر يعني الرد ضاع. */
    synchronized void add(int ms) {
        sent++;
        if (ms < 0) {
            lost++;
            last = -1;
            return;
        }
        count++;
        sum += ms;
        min = Math.min(min, ms);
        max = Math.max(max, ms);
        if (last >= 0) {
            jitterSum += Math.abs(ms - last);
            jitterCount++;
        }
        last = ms;
        recent.add(ms);
        if (recent.size() > 200) recent.remove(0);
    }

    synchronized int sent() { return sent; }
    synchronized int answered() { return count; }
    synchronized int average() { return count == 0 ? -1 : (int) (sum / count); }
    synchronized int min() { return count == 0 ? -1 : min; }
    synchronized int max() { return count == 0 ? -1 : max; }
    synchronized int jitter() { return jitterCount == 0 ? -1 : (int) (jitterSum / jitterCount); }
    synchronized int lossPercent() { return sent == 0 ? -1 : Math.round(lost * 100f / sent); }

    synchronized int median() {
        if (recent.isEmpty()) return -1;
        List<Integer> copy = new ArrayList<>(recent);
        Collections.sort(copy);
        return copy.get(copy.size() / 2);
    }

    synchronized String summary() {
        if (sent == 0) return "ما في قياسات لسه";
        if (count == 0) return "ما وصل أي رد (" + sent + " محاولة)";
        return "الاستجابة: " + median() + " ms (أقل " + min + " • أعلى " + max + ")\n"
                + "التذبذب Jitter: " + (jitter() < 0 ? "—" : jitter() + " ms") + "\n"
                + "الفقدان: " + lossPercent() + "% من " + sent + " محاولة";
    }
}
