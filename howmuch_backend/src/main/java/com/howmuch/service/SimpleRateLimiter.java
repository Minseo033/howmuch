package com.howmuch.service;

import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 초간단 인메모리 레이트리밋 (슬라이딩 윈도우 근사).
 * 유저별로 윈도우(기본 1시간) 내 최대 요청 횟수를 제한합니다.
 * Render 단일 인스턴스 기준이며, 인스턴스 재시작 시 카운터는 초기화됩니다.
 */
@Component
public class SimpleRateLimiter {

    private static class WindowCounter {
        volatile long windowStartMillis;
        final AtomicInteger count = new AtomicInteger(0);
    }

    private final Map<String, WindowCounter> counters = new ConcurrentHashMap<>();

    /**
     * 요청 1회를 기록하고 허용 여부를 반환합니다.
     *
     * @param key           유저 식별자 (uid 등)
     * @param maxRequests   윈도우 내 최대 허용 횟수
     * @param windowMillis  윈도우 길이 (밀리초)
     * @return true면 허용, false면 한도 초과
     */
    public boolean tryAcquire(String key, int maxRequests, long windowMillis) {
        long now = System.currentTimeMillis();
        WindowCounter counter = counters.computeIfAbsent(key, k -> {
            WindowCounter c = new WindowCounter();
            c.windowStartMillis = now;
            return c;
        });

        synchronized (counter) {
            if (now - counter.windowStartMillis >= windowMillis) {
                counter.windowStartMillis = now;
                counter.count.set(0);
            }
            return counter.count.incrementAndGet() <= maxRequests;
        }
    }

    /**
     * 현재 키가 윈도우 내 한도에 도달했는지 카운터를 증가시키지 않고 확인합니다.
     * 인증 브루트포스 방어처럼 검증 전에 잠금 여부를 먼저 확인할 때 사용합니다.
     */
    public boolean isLimited(String key, int maxRequests, long windowMillis) {
        WindowCounter counter = counters.get(key);
        if (counter == null) return false;
        long now = System.currentTimeMillis();
        synchronized (counter) {
            if (now - counter.windowStartMillis >= windowMillis) {
                return false;
            }
            return counter.count.get() >= maxRequests;
        }
    }

    /** 메모리 누수 방지: 비활성 키 정리 (요청이 끊긴 유저의 카운터 제거) */
    public void evictIdle(long idleMillis) {
        long now = System.currentTimeMillis();
        counters.entrySet().removeIf(e -> now - e.getValue().windowStartMillis > idleMillis);
    }

    /** 요청 키가 계속 늘어날 수 있는 공개 API의 카운터를 주기적으로 정리합니다. */
    @Scheduled(fixedDelayString = "${rate-limit.eviction.delay-ms:3600000}")
    public void evictExpiredCounters() {
        evictIdle(7L * 24 * 60 * 60 * 1000);
    }
}
