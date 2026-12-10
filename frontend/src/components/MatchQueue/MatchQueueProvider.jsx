import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import { Client as StompClient } from '@stomp/stompjs';
import Client from '../../api/client';
import { wsUrl } from '../../api/ws';
import {
  cancelIdealMatch,
  getIdealMatchStatus,
  startIdealMatch
} from '../../api/matching';
import useAuthStore from '../../stores/useAuthStore';
import toast from '../../utils/toast';
import MatchQueueOverlay from '../../pages/home/components/MatchQueueOverlay';
import { MatchQueueContext } from './matchQueueContext';

/* =========================================================
   전역 블라인드 · 이상형 매칭 대기열 Provider
   - Layout에서 감싸 모든 페이지에서 매칭 대기 및 실시간 매칭 수신을 유지
   - "둘러보며 대기하기"로 최소화한 뒤 다른 페이지로 이동해도 버튼 유지 + 매칭 계속 진행
   ========================================================= */
export default function MatchQueueProvider({ children }) {
  const { token, id } = useAuthStore();
  const navi = useNavigate();
  const naviRef = useRef(navi);
  const location = useLocation();

  useEffect(() => {
    naviRef.current = navi;
  }, [navi]);

  const [stompClient, setStompClient] = useState(null);
  const [isBlindMatching, setIsBlindMatching] = useState(false);
  const [isIdealMatching, setIsIdealMatching] = useState(false);
  const [isMinimized, setIsMinimized] = useState(false);
  const [matchSeconds, setMatchSeconds] = useState(0);

  const [waitingBlindUsers, setWaitingBlindUsers] = useState(1004);
  const [waitingIdealUsers, setWaitingIdealUsers] = useState(556);

  const isBlindWaitingRef = useRef(false);
  const isIdealWaitingRef = useRef(false);

  const isMatchingNow = isBlindMatching || isIdealMatching;

  // 로그아웃 시 매칭 상태 초기화
  useEffect(() => {
    if (!token) {
      isBlindWaitingRef.current = false;
      isIdealWaitingRef.current = false;
      setIsBlindMatching(false);
      setIsIdealMatching(false);
      setIsMinimized(false);
      setMatchSeconds(0);
    }
  }, [token]);

  // 실시간 매칭 경과 시간 타이머
  useEffect(() => {
    if (!isMatchingNow) return undefined;
    const timer = setInterval(() => setMatchSeconds((prev) => prev + 1), 1000);
    return () => {
      clearInterval(timer);
      setMatchSeconds(0);
    };
  }, [isMatchingNow]);

  // 실시간 접속 대기 인원 변동 시뮬레이션
  useEffect(() => {
    const interval = setInterval(() => {
      setWaitingBlindUsers((prev) => prev + Math.floor(Math.random() * 5) - 2);
      setWaitingIdealUsers((prev) => prev + Math.floor(Math.random() * 3) - 1);
    }, 3500);
    return () => clearInterval(interval);
  }, []);

  // 매칭권 없을 때 구매 안내
  const askBuyTicket = useCallback(
    (message) => {
      window.dispatchEvent(new Event('silhouette-ticket-updated'));
      if (window.confirm(`${message}\n\n매칭권 구매 페이지로 이동할까요?`)) {
        navi('/ticket');
      }
    },
    [navi]
  );

  // 이상형 매칭 성공 처리
  const handleIdealMatched = useCallback(
    (result) => {
      isIdealWaitingRef.current = false;
      setIsIdealMatching(false);
      setIsMinimized(false);
      window.dispatchEvent(new Event('silhouette-rooms-updated'));
      navi(`/chatting/${result.chatRoomSeq}`);
    },
    [navi]
  );

  // 이상형 매칭 시작
  const startIdealMatchQueue = useCallback(async () => {
    try {
      const { data } = await startIdealMatch();

      if (data.status === 'MATCHED') {
        handleIdealMatched(data);
      } else {
        isIdealWaitingRef.current = true;
        setIsMinimized(false);
        setIsIdealMatching(true);
      }
    } catch (error) {
      const data = error.response?.data;
      const message =
        typeof data === 'string'
          ? data
          : data?.message || '매칭 신청 중 오류가 발생했어요.';
      toast.error(message);

      if (error.response?.status === 402) {
        askBuyTicket(message);
      }
    }
  }, [handleIdealMatched, askBuyTicket]);

  // 이상형 매칭 취소
  const cancelIdealMatchQueue = useCallback(async () => {
    try {
      await cancelIdealMatch();
      isIdealWaitingRef.current = false;
      setIsIdealMatching(false);
      setIsMinimized(false);
    } catch (error) {
      if (error.response?.status === 409) {
        try {
          const { data } = await getIdealMatchStatus();
          if (data.status === 'MATCHED') {
            handleIdealMatched(data);
            return;
          }
        } catch {
          // 공통 처리
        }
      }
      isIdealWaitingRef.current = false;
      setIsIdealMatching(false);
      setIsMinimized(false);
      toast.error(error.response?.data || '취소 중 오류가 발생했어요.');
    }
  }, [handleIdealMatched]);

  // 이상형 대기 종료 (매칭권 없음 / 연결 끊김으로 취소됨)
  const stopIdealWaiting = useCallback(() => {
    isIdealWaitingRef.current = false;
    setIsIdealMatching(false);
    setIsMinimized(false);
  }, []);

  // 상태 확인 결과 처리 (WebSocket 알림을 받았을 때 + 20초 주기 확인)
  // 반환값: 대기가 끝났으면 true
  const applyIdealStatus = useCallback(
    (data) => {
      if (data.status === 'MATCHED') {
        handleIdealMatched(data);
        return true;
      }
      if (data.status === 'NO_TICKET') {
        stopIdealWaiting();
        askBuyTicket('매칭권이 없어 매칭 대기가 종료됐어요.');
        return true;
      }
      if (data.status === 'IDLE') {
        stopIdealWaiting();
        window.dispatchEvent(new Event('silhouette-ticket-updated'));
        toast.warning('연결이 오래 끊겨 매칭 대기가 취소됐어요. 다시 신청해 주세요.');
        return true;
      }
      return false;
    },
    [handleIdealMatched, stopIdealWaiting, askBuyTicket]
  );

  // 이상형 매칭 결과 알림 (/sub/user/{id}/match, matchType: 'IDEAL')
  // 서버가 5초마다 대기자 전체를 한 번에 짝짓고, 성사되면 바로 알려줌
  // MATCHED면 상태 확인을 한 번 호출해 결과를 받아감 (서버 대기열 정리 + 채팅방 번호 확인)
  const handleIdealPush = useCallback(
    async (response) => {
      if (!isIdealWaitingRef.current) return;

      if (response.status === 'NO_TICKET') {
        applyIdealStatus({ status: 'NO_TICKET' });
        return;
      }
      if (response.status !== 'MATCHED') return;

      try {
        const { data } = await getIdealMatchStatus();
        if (applyIdealStatus(data)) return;
      } catch {
        // 상태 확인이 실패해도 채팅방은 이미 만들어져 있으므로 알림의 방 번호로 이동
      }
      handleIdealMatched({ chatRoomSeq: response.chatRoomSeq });
    },
    [applyIdealStatus, handleIdealMatched]
  );

  // STOMP 구독 콜백은 연결할 때 한 번만 만들어지므로 최신 처리 함수를 ref로 넘김
  const handleIdealPushRef = useRef(handleIdealPush);
  useEffect(() => {
    handleIdealPushRef.current = handleIdealPush;
  }, [handleIdealPush]);

  // 이상형 매칭 20초 주기 상태 확인 (모든 페이지에서 유지)
  // - 매칭 결과는 WebSocket으로 받으므로, 이 확인은 알림을 놓쳤을 때의 대비용
  // - 서버에는 "아직 화면을 보고 있음" 신호도 됨 (90초 동안 없으면 나간 대기자로 정리)
  // - 서버는 대기열 행 1개만 조회함 (예전 3초 폴링은 매번 후보 조회 쿼리를 실행했음)
  useEffect(() => {
    if (!isIdealMatching) return undefined;

    let stopped = false;

    const timer = setInterval(async () => {
      try {
        const { data } = await getIdealMatchStatus();
        if (stopped || !isIdealWaitingRef.current) return;

        if (applyIdealStatus(data)) {
          stopped = true;
          clearInterval(timer);
        }
      } catch {
        // 일시적 오류는 다음 주기에 재확인
      }
    }, 20000);

    return () => {
      stopped = true;
      clearInterval(timer);
    };
  }, [isIdealMatching, applyIdealStatus]);

  // 브라우저 창을 닫거나 새로고침하면 이상형 대기열 정리
  useEffect(() => {
    if (!isIdealMatching) return undefined;

    const cancelOnUnload = () => {
      fetch(`${Client.defaults.baseURL}/matching/ideal/cancel`, {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${sessionStorage.getItem('token')}`
        },
        keepalive: true
      });
    };

    window.addEventListener('beforeunload', cancelOnUnload);
    return () => window.removeEventListener('beforeunload', cancelOnUnload);
  }, [isIdealMatching]);

  // 블라인드 · 이상형 매칭 결과 STOMP 연결 (모든 페이지에서 유지)
  useEffect(() => {
    if (!token) return undefined;

    const brokerURL = wsUrl('/blind');

    const client = new StompClient({
      brokerURL,
      connectHeaders: {
        Authorization: `Bearer ${token}`
      },
      reconnectDelay: 5000,
      onConnect: () => {
        if (id) {
          client.subscribe(`/sub/user/${id}/match`, (message) => {
            try {
              const response = JSON.parse(message.body);

              // 이상형 매칭 알림은 따로 처리 (블라인드 알림과 같은 주소를 씀)
              if (response.matchType === 'IDEAL') {
                handleIdealPushRef.current(response);
                return;
              }

              if (response.status === 'MATCHED' && response.roomSeq) {
                isBlindWaitingRef.current = false;
                setIsBlindMatching(false);
                setIsMinimized(false);
                window.dispatchEvent(new Event('silhouette-rooms-updated'));
                naviRef.current(`/chat/${response.roomSeq}`);
              } else if (response.status === 'MAINTENANCE') {
                isBlindWaitingRef.current = false;
                setIsBlindMatching(false);
                setIsMinimized(false);
                toast.error(response.message || '현재 블라인드 매칭 시스템 점검 중입니다.');
              } else if (response.status === 'BUSY') {
                isBlindWaitingRef.current = false;
                setIsBlindMatching(false);
                setIsMinimized(false);
                toast.warning(response.message || '이상형 매칭이 진행 중이에요. 이상형 매칭을 먼저 취소해 주세요.');
              } else if (response.status === 'NO_TICKET') {
                isBlindWaitingRef.current = false;
                setIsBlindMatching(false);
                setIsMinimized(false);
                const msg = response.message || '오늘 무료 매칭을 모두 사용했습니다. 이용권을 구매해 주세요.';
                toast.error(msg);
                window.dispatchEvent(new CustomEvent('silhouette-blind-no-ticket', { detail: { message: msg } }));
              }
            } catch (err) {
              console.error('블라인드 매칭 응답 파싱 에러:', err);
            }
          });

          if (isBlindWaitingRef.current) {
            client.publish({
              destination: '/pub/match/join',
              body: '{}'
            });
          }
        }
      },
      onStompError: (frame) => {
        console.error('블라인드 매칭 STOMP 오류:', frame.headers['message'], frame.body);
      },
      onWebSocketError: (error) => {
        console.error('블라인드 매칭 WebSocket 오류:', error);
      }
    });

    client.activate();
    setStompClient(client);

    return () => {
      client.deactivate();
      setStompClient(null);
    };
  }, [token, id]);

  // 블라인드 매칭 시작
  const startBlindMatch = useCallback(() => {
    isBlindWaitingRef.current = true;
    setIsMinimized(false);
    setIsBlindMatching(true);

    if (stompClient && stompClient.connected) {
      stompClient.publish({
        destination: '/pub/match/join',
        body: '{}'
      });
    } else {
      console.warn('STOMP 소켓이 아직 연결되지 않았습니다. 연결 후 자동으로 매칭을 요청합니다.');
    }
  }, [stompClient]);

  // 블라인드 매칭 취소
  const cancelBlindMatch = useCallback(() => {
    isBlindWaitingRef.current = false;
    setIsBlindMatching(false);
    setIsMinimized(false);

    if (stompClient && stompClient.connected) {
      stompClient.publish({
        destination: '/pub/match/cancel',
        body: '{}'
      });
    }
  }, [stompClient]);

  const value = useMemo(
    () => ({
      isBlindMatching,
      isIdealMatching,
      isMatchingNow,
      matchSeconds,
      isMinimized,
      setIsMinimized,
      waitingBlindUsers,
      waitingIdealUsers,
      startBlindMatch,
      cancelBlindMatch,
      startIdealMatchQueue,
      cancelIdealMatchQueue
    }),
    [
      isBlindMatching,
      isIdealMatching,
      isMatchingNow,
      matchSeconds,
      isMinimized,
      waitingBlindUsers,
      waitingIdealUsers,
      startBlindMatch,
      cancelBlindMatch,
      startIdealMatchQueue,
      cancelIdealMatchQueue
    ]
  );

  const isAuthPage = location.pathname === '/login' || location.pathname === '/signup';
  const isChatRoomPage = /^\/(chatting|chat)\//.test(location.pathname);
  const isHomePage = location.pathname === '/' || location.pathname === '/home';

  // FloatingDock 노출 상태에 따라 플로팅 알약 위치 모드 결정
  // - home: 데스크톱에서 AI 추천 버튼만 있음 (AI 추천 위로) / 모바일(<=1024px)은 친구·채팅 버튼 위로
  // - other: 친구·채팅 + AI 추천 둘 다 있음 (친구·채팅 버튼 위로)
  // - none: 채팅방 등 FloatingDock이 없는 화면 (우하단 기본 위치)
  const dockMode = isChatRoomPage ? 'none' : isHomePage ? 'home' : 'other';

  return (
    <MatchQueueContext.Provider value={value}>
      {children}

      {token && !isAuthPage && isMatchingNow && (
        <MatchQueueOverlay
          isBlindMatching={isBlindMatching}
          isIdealMatching={isIdealMatching}
          matchSeconds={matchSeconds}
          waitingBlindUsers={waitingBlindUsers}
          waitingIdealUsers={waitingIdealUsers}
          isMinimized={isMinimized}
          onChangeMinimized={setIsMinimized}
          dockMode={dockMode}
          onCancel={isIdealMatching ? cancelIdealMatchQueue : cancelBlindMatch}
        />
      )}
    </MatchQueueContext.Provider>
  );
}
