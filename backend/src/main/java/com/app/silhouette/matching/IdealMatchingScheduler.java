package com.app.silhouette.matching;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// 이상형 매칭 스케줄러
//  - 5초마다 대기자 전체를 한 번에 짝지음 (fixedDelay: 앞 실행이 끝난 뒤 5초 → 실행이 겹치지 않음)
//  - 10초마다 창을 닫고 나간 대기자를 대기열에서 정리
// 서버가 1대라는 전제 (블라인드 대기열도 서버 메모리에 있음)
// 서버를 여러 대로 늘리면 ShedLock 같은 분산 잠금으로 matchWaiting이 한 대에서만 돌게 해야 함
@Component
public class IdealMatchingScheduler {

    private final IdealMatchingService service;

    public IdealMatchingScheduler(IdealMatchingService service) {
        this.service = service;
    }

    @Scheduled(fixedDelay = 5_000)
    public void matchWaiting() {
        service.matchWaiting();
    }

    @Scheduled(fixedDelay = 10_000)
    public void removeStaleWaiting() {
        service.removeStaleWaiting();
    }
}
