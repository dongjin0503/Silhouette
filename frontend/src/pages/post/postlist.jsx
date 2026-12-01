import { useState, useEffect } from 'react';
import { useNavigate } from 'react-router-dom';
import styles from './postlist.module.css';
import Client from '../../api/client';
import useAuthStore from '../../stores/useAuthStore';
import toast from '../../utils/toast';
import FaqList from './faqlist';   // FAQ 목록
import QnaList from './qnalist';   // ✅ Q&A 목록
/* =========================================================
   실루엣 게시판 목록 컴포넌트 (PostList) - 담당: 권형석
   - B001 자유게시판 리스트 (/post/free)
   - 익명게시판 리스트 (/post/anon)
   - B002 공지사항 리스트 (/post/notice) 서버 연동, 글쓰기는 관리자만
   - FAQ 리스트 (/post/faq) faqlist.jsx로 분리
   - Q&A 리스트 (/post/qna) ✅ qnalist.jsx로 분리
   - 검색: 제목+내용(기본) / 제목 / 내용 / 작성자(자유게시판만)
           띄어쓴 단어가 모두 들어간 글 (AND)
   ========================================================= */

const PAGE_SIZE = 10;
const PAGE_GROUP = 10;
const MAX_KEYWORD = 50;
const DEFAULT_SEARCH = { type: 'titleContent', keyword: '' };

// 자유게시판 카테고리 탭
const FREE_CATEGORIES = ['전체', '자유', '연애고민', '데이트후기'];

// 화면의 게시판 이름 → 서버에 보낼 BOARD_TYPE 값
const BOARD_TYPE_MAP = { free: 'FREE', anon: 'ANON' };

const formatDate = (value) => {
    if (!value) return '';
    if (Array.isArray(value)) {
        const [y, m, d, hh = 0, mm = 0] = value;
        const p = (n) => String(n).padStart(2, '0');
        return `${y}-${p(m)}-${p(d)} ${p(hh)}:${p(mm)}`;
    }
    return String(value).replace('T', ' ').slice(0, 16);
};

function PostList({ boardType = 'free' }) {
    const navigate = useNavigate();
    const { token } = useAuthStore();

    const isPostBoard = boardType === 'free' || boardType === 'anon';
    const isAnon = boardType === 'anon';
    const isNotice = boardType === 'notice';
    const isListBoard = isPostBoard || isNotice;

    const [posts, setposts] = useState([]);
    const [subCategory, setSubCategory] = useState('전체');

    const [currentPage, setCurrentPage] = useState(1);
    const [totalPages, setTotalPages] = useState(1);
    const [totalCount, setTotalCount] = useState(0);

    const [searchType, setSearchType] = useState(DEFAULT_SEARCH.type);
    const [searchKeyword, setSearchKeyword] = useState('');
    const [search, setSearch] = useState(DEFAULT_SEARCH);

    const [isAdmin, setIsAdmin] = useState(false);

    useEffect(() => {
        if (!token) {
            setIsAdmin(false);
            return;
        }
        Client.get('/api/members/me/role')
            .then((res) => setIsAdmin(Boolean(res.data.admin)))
            .catch(() => setIsAdmin(false));
    }, [token]);

    useEffect(() => {
        setposts([]);
        setSubCategory('전체');
        setCurrentPage(1);
        setSearchType(DEFAULT_SEARCH.type);
        setSearchKeyword('');
        setSearch(DEFAULT_SEARCH);
    }, [boardType]);

    useEffect(() => {
        if (!isListBoard) return;   // FAQ · Q&A는 각자 화면에서 불러옴
        let cancelled = false;

        const url = isNotice ? '/api/notices' : '/api/posts';
        const params = { page: currentPage, size: PAGE_SIZE };

        if (isPostBoard) {
            params.boardType = BOARD_TYPE_MAP[boardType];
            if (!isAnon && subCategory !== '전체') params.category = subCategory;
        }
        if (search.keyword) {
            params.searchType = search.type;
            params.keyword = search.keyword;
        }

        Client.get(url, { params })
            .then((res) => {
                if (cancelled) return;
                setposts(res.data.list ?? []);
                setTotalCount(res.data.totalCount ?? 0);
                setTotalPages(Math.max(1, res.data.totalPages ?? 1));
            })
            .catch((err) => {
                if (cancelled) return;
                console.error(err);
                if (err.response?.status === 400) alert('검색 조건을 다시 확인해 주세요.');
            });

        return () => { cancelled = true; };
    }, [boardType, isListBoard, isPostBoard, isNotice, isAnon, subCategory, currentPage, search]);

    const displayNo = (index) => totalCount - (currentPage - 1) * PAGE_SIZE - index;

    const startPage = Math.floor((currentPage - 1) / PAGE_GROUP) * PAGE_GROUP + 1;
    const endPage = Math.min(startPage + PAGE_GROUP - 1, totalPages);
    const pageNumbers = [];
    for (let n = startPage; n <= endPage; n++) pageNumbers.push(n);

    const goPage = (num) => {
        if (num < 1 || num > totalPages || num === currentPage) return;
        setCurrentPage(num);
        window.scrollTo({ top: 0, behavior: 'smooth' });
    };

    const handleSearch = () => {
        setSearch({ type: searchType, keyword: searchKeyword.trim() });
        setCurrentPage(1);
    };

    const clearSearch = () => {
        setSearchType(DEFAULT_SEARCH.type);
        setSearchKeyword('');
        setSearch(DEFAULT_SEARCH);
        setCurrentPage(1);
    };

    // 새글 작성 이동 (FAQ · Q&A는 각자 화면에 버튼이 있음)
    const handleGoWrite = () => {
        if (isNotice) navigate('/post/notice/write');
        else if (isAnon) navigate('/post/anon/write');
        else navigate('/post/free/write');
    };

    const showWriteBtn = isNotice ? isAdmin : true;

    const goDetail = (item) => {
        if (isNotice) {
            navigate(`/post/notice/${item.noticeSeq}`);
            return;
        }
        if (!token) {
            toast.warning('로그인이 필요한 서비스입니다.');
            navigate('/login');
            return;
        }
        navigate(`/post/detail/${item.postSeq}`);
    };

    const showCategoryCol = isPostBoard && !isAnon;
    const showRecommendCol = isPostBoard;
    const columnCount = 4 + (showCategoryCol ? 1 : 0) + (showRecommendCol ? 1 : 0) + 1;

    // FAQ · Q&A는 전용 화면 (모든 useState·useEffect 아래에 있어야 함)
    if (boardType === 'faq') return <FaqList />;
    if (boardType === 'qna') return <QnaList />;   // ✅

    return (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 20 }}>
            {/* 상단 액션 바 */}
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 12 }}>
                {boardType === 'free' ? (
                    <div className={styles.subCategoryBar}>
                        {FREE_CATEGORIES.map((cat) => (
                            <button
                                key={cat}
                                type="button"
                                className={`${styles.categoryChip} ${subCategory === cat ? styles.categoryChipActive : ''}`}
                                onClick={() => { setSubCategory(cat); setCurrentPage(1); }}
                            >
                                {cat}
                            </button>
                        ))}
                    </div>
                ) : (
                    <div style={{ fontSize: '0.92rem', color: 'var(--text-sub)' }}>
                        {isAnon && '🎭 익명 게시판입니다. 글 작성자와 댓글 작성자 모두 익명으로 표시됩니다.'}
                        {isNotice && '📢 실루엣 공식 공지사항 및 업데이트 소식 목록입니다.'}
                    </div>
                )}

                {showWriteBtn && (
                    <button type="button" className={styles.writeBtn} onClick={handleGoWrite}>
                        <i className="fa-solid fa-pen-nib"></i>
                        {isNotice ? '공지사항 새글 작성' : isAnon ? '익명으로 글쓰기' : '새글 작성하기'}
                    </button>
                )}
            </div>

            {/* 검색 바 (자유 · 익명 · 공지) */}
            <div className={styles.searchSection}>
                <div className={styles.searchInputs}>
                    <select
                        className={styles.selectBox}
                        value={searchType}
                        onChange={(e) => setSearchType(e.target.value)}
                    >
                        <option value="titleContent">제목+내용</option>
                        <option value="title">제목</option>
                        <option value="content">내용</option>
                        {boardType === 'free' && <option value="author">작성자</option>}
                    </select>
                    <input
                        type="text"
                        className={styles.searchInput}
                        placeholder="검색어를 입력해 주세요 (띄어쓰기로 여러 단어 검색)"
                        value={searchKeyword}
                        maxLength={MAX_KEYWORD}
                        onChange={(e) => setSearchKeyword(e.target.value)}
                        onKeyDown={(e) => e.key === 'Enter' && !e.nativeEvent.isComposing && handleSearch()}
                    />
                    <button type="button" className={styles.searchBtn} onClick={handleSearch}>
                        <i className="fa-solid fa-magnifying-glass"></i> 검색
                    </button>
                    {search.keyword && (
                        <button type="button" className={styles.searchBtn} onClick={clearSearch}>
                            초기화
                        </button>
                    )}
                </div>
                <div className={styles.totalCount}>
                    {search.keyword
                        ? <>"<strong>{search.keyword}</strong>" 검색 결과 <strong>{totalCount}</strong>개</>
                        : <>총 <strong>{totalCount}</strong>개의 게시글</>}
                </div>
            </div>

            {/* 자유 · 익명 · 공지 목록 */}
            <div className={styles.tableContainer}>
                <table className={styles.postTable}>
                    <thead>
                        <tr>
                            <th style={{ width: '80px', textAlign: 'center' }}>번호</th>
                            {showCategoryCol && <th style={{ width: '100px' }}>카테고리</th>}
                            <th>제목</th>
                            <th style={{ width: '130px' }}>작성자</th>
                            <th style={{ width: '140px' }}>작성일시</th>
                            <th style={{ width: '80px', textAlign: 'center' }}>조회</th>
                            {showRecommendCol && <th style={{ width: '80px', textAlign: 'center' }}>추천</th>}
                        </tr>
                    </thead>
                    <tbody>
                        {posts.length > 0 ? (
                            posts.map((post, index) => {
                                const pinned = isNotice && post.isPinned === 'Y';
                                return (
                                    <tr
                                        key={isNotice ? `n-${post.noticeSeq}` : post.postSeq}
                                        className={styles.postRow}
                                        onClick={() => goDetail(post)}
                                        style={pinned ? { background: 'rgba(168, 85, 247, 0.08)' } : undefined}
                                    >
                                        <td style={{ textAlign: 'center' }}>
                                            {pinned ? '📌' : displayNo(index)}
                                        </td>
                                        {showCategoryCol && (
                                            <td>
                                                <span className={styles.categoryBadge}>{post.category}</span>
                                            </td>
                                        )}
                                        <td>
                                            <div className={styles.postTitle}>
                                                {pinned && <span className={styles.categoryBadge}>공지</span>}
                                                <span style={pinned ? { fontWeight: 700 } : undefined}>{post.title}</span>
                                                {post.commentCount > 0 && (
                                                    <span className={styles.commentCount}>[{post.commentCount}]</span>
                                                )}
                                            </div>
                                        </td>
                                        <td>
                                            {isAnon ? '🎭 익명'
                                                : isNotice ? (post.writerName || '운영자')
                                                : post.writerName}
                                        </td>
                                        <td style={{ fontSize: '0.82rem', color: 'var(--text-dim)' }}>{formatDate(post.createdAt)}</td>
                                        <td style={{ textAlign: 'center' }}>{post.viewCount}</td>
                                        {showRecommendCol && (
                                            <td style={{ textAlign: 'center', color: '#f472b6', fontWeight: 600 }}>{post.recommendCount}</td>
                                        )}
                                    </tr>
                                );
                            })
                        ) : (
                            <tr>
                                <td colSpan={columnCount}>
                                    <div className={styles.emptyState}>
                                        <i className="fa-regular fa-folder-open"></i>
                                        <span>
                                            {search.keyword
                                                ? `"${search.keyword}" 검색 결과가 없습니다.`
                                                : isNotice ? '등록된 공지사항이 없습니다.' : '등록된 게시글이 없습니다.'}
                                        </span>
                                    </div>
                                </td>
                            </tr>
                        )}
                    </tbody>
                </table>
            </div>

            {/* 페이지 네비게이트 */}
            {totalPages > 1 && (
                <div className={styles.pagination}>
                    <button type="button" className={styles.pageBtn}
                        disabled={currentPage === 1} onClick={() => goPage(1)}>
                        처음
                    </button>
                    <button type="button" className={styles.pageBtn}
                        disabled={currentPage === 1} onClick={() => goPage(currentPage - 1)}>
                        이전
                    </button>
                    {pageNumbers.map((num) => (
                        <button
                            key={num}
                            type="button"
                            className={`${styles.pageBtn} ${currentPage === num ? styles.pageBtnActive : ''}`}
                            onClick={() => goPage(num)}
                        >
                            {num}
                        </button>
                    ))}
                    <button type="button" className={styles.pageBtn}
                        disabled={currentPage === totalPages} onClick={() => goPage(currentPage + 1)}>
                        다음
                    </button>
                    <button type="button" className={styles.pageBtn}
                        disabled={currentPage === totalPages} onClick={() => goPage(totalPages)}>
                        끝
                    </button>
                </div>
            )}
        </div>
    );
}

export default PostList;