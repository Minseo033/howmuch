package com.howmuch.controller;

import com.howmuch.service.FirebaseService;
import com.howmuch.service.PublicDataService;
import com.howmuch.service.ReportImageStorage;
import com.howmuch.service.ReceiptOcrEvidenceException;
import com.howmuch.service.ReceiptVerificationNotFoundException;
import com.howmuch.service.SimpleRateLimiter;
import com.howmuch.service.SessionTokenService;
import com.howmuch.service.AccountWithdrawalService;
import com.howmuch.config.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

/**
 * 어드민 제보 처리 API (웹 어드민 페이지 web/admin.html 전용).
 * GET  /api/admin/reports?status=PENDING|APPROVED|REJECTED|ALL : 제보 목록 (기본 PENDING)
 * POST /api/admin/reports/{id}/approve                         : 제보 승인
 * POST /api/admin/reports/{id}/reject                          : 제보 반려 (body: {"reason": "..."} 필수)
 * DELETE /api/admin/reports/{id}                               : 제보와 첨부 사진 삭제
 *
 * 인증: X-Admin-Key 헤더를 admin.key(환경변수 ADMIN_KEY)와 대조.
 * 앱 세션(카카오 로그인)과 무관한 어드민 전용 비밀번호. 미설정 시 모든 어드민 API는 403.
 */
@Slf4j
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final FirebaseService firebaseService;
    private final ReportImageStorage reportImageStorage;
    private final PublicDataService publicDataService;
    private final SimpleRateLimiter rateLimiter;
    private final SessionTokenService sessionTokenService;
    private final ClientIpResolver clientIpResolver;
    private final AccountWithdrawalService accountWithdrawalService;

    @Autowired
    public AdminController(FirebaseService firebaseService, ReportImageStorage reportImageStorage,
                           PublicDataService publicDataService, SimpleRateLimiter rateLimiter,
                           SessionTokenService sessionTokenService, ClientIpResolver clientIpResolver,
                           AccountWithdrawalService accountWithdrawalService) {
        this.firebaseService = firebaseService;
        this.reportImageStorage = reportImageStorage;
        this.publicDataService = publicDataService;
        this.rateLimiter = rateLimiter;
        this.sessionTokenService = sessionTokenService;
        this.clientIpResolver = clientIpResolver;
        this.accountWithdrawalService = accountWithdrawalService;
    }

    public AdminController(FirebaseService firebaseService, ReportImageStorage reportImageStorage,
                           PublicDataService publicDataService, SimpleRateLimiter rateLimiter,
                           SessionTokenService sessionTokenService, ClientIpResolver clientIpResolver) {
        this(firebaseService, reportImageStorage, publicDataService, rateLimiter,
                sessionTokenService, clientIpResolver, null);
    }

    public AdminController(FirebaseService firebaseService, ReportImageStorage reportImageStorage,
                           PublicDataService publicDataService, SimpleRateLimiter rateLimiter,
                           SessionTokenService sessionTokenService) {
        this(firebaseService, reportImageStorage, publicDataService, rateLimiter,
                sessionTokenService, new ClientIpResolver("127.0.0.1/32,::1/128"));
    }

    AdminController(FirebaseService firebaseService, ReportImageStorage reportImageStorage,
                    PublicDataService publicDataService, SimpleRateLimiter rateLimiter) {
        this(firebaseService, reportImageStorage, publicDataService, rateLimiter, null);
    }

    @Value("${admin.key:}")
    private String adminKey;

    @Value("${admin.auth.max-failures-per-5-min:10}")
    private int maxAdminAuthFailures = 10;

    /** 어드민 접근 제어 공통 처리. 통과 시 null, 아니면 그대로 반환할 에러 응답 */
    private ResponseEntity<?> guard(HttpServletRequest request) {
        if (adminKey == null || adminKey.isBlank()) {
            return ResponseEntity.status(403).body(Map.of(
                    "success", false,
                    "message", "서버에 ADMIN_KEY가 설정되지 않았습니다."
            ));
        }
        String address = clientAddress(request);
        String rateLimitKey = "admin-auth:" + address;
        if (rateLimiter.isLimited(rateLimitKey, maxAdminAuthFailures, 5 * 60_000L)) {
            return ResponseEntity.status(429).body(Map.of(
                    "success", false,
                    "message", "어드민 로그인 시도가 너무 많습니다. 잠시 후 다시 시도해주세요."));
        }
        String provided = request.getHeader("X-Admin-Key");
        if (provided == null || !constantTimeEquals(provided, adminKey)) {
            if (!rateLimiter.tryAcquire(
                    rateLimitKey,
                    maxAdminAuthFailures,
                    5 * 60_000L)) {
                return ResponseEntity.status(429).body(Map.of(
                        "success", false,
                        "message", "어드민 로그인 시도가 너무 많습니다. 잠시 후 다시 시도해주세요."));
            }
            log.warn("[AdminController] 잘못된 어드민 키 접근 차단");
            return ResponseEntity.status(401).body(Map.of(
                    "success", false,
                    "message", "어드민 키가 올바르지 않습니다."
            ));
        }
        return null;
    }

    private String clientAddress(HttpServletRequest request) {
        return clientIpResolver.resolve(request);
    }

    /** 타이밍 공격 방지용 상수 시간 비교 */
    private boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8));
    }

    /** 제보 목록 조회 (GET /api/admin/reports?status=PENDING) */
    @GetMapping("/reports")
    public ResponseEntity<?> getReports(@RequestParam(defaultValue = "PENDING") String status,
                                        HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        ResponseEntity<?> invalidStatus = validateStatus(status);
        if (invalidStatus != null) return invalidStatus;

        try {
            String filter = "ALL".equalsIgnoreCase(status) ? null : status.toUpperCase();
            List<Map<String, Object>> reports = firebaseService.getAllReports(filter);
            return ResponseEntity.ok(reports);
        } catch (Exception e) {
            log.error("[AdminController] 제보 목록 조회 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "제보 목록 조회 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."
            ));
        }
    }

    /** Reclassify an existing report while preserving its moderation history. */
    @PostMapping("/reports/{id}/industry")
    public ResponseEntity<?> updateReportIndustry(@PathVariable String id,
            @RequestBody(required = false) Map<String, String> body,
            HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        ResponseEntity<?> invalidId = validateDocumentId(id);
        if (invalidId != null) return invalidId;
        String industry = body == null ? null : body.get("industry");
        if (industry == null || industry.isBlank() || industry.length() > 100) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "올바른 업종을 입력해주세요."));
        }
        try {
            firebaseService.updateReportIndustryAsAdmin(id, industry.trim());
            return ResponseEntity.ok(Map.of("success", true, "id", id, "industry", industry.trim()));
        } catch (java.util.NoSuchElementException e) {
            return ResponseEntity.status(404).body(Map.of("success", false, "message", "제보를 찾을 수 없습니다."));
        } catch (Exception e) {
            log.error("[AdminController] 제보 업종 수정 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of("success", false, "message", "업종을 수정하지 못했습니다."));
        }
    }

    /** 영수증 인증 목록 조회 (GET /api/admin/receipts?status=PENDING) */
    @GetMapping("/receipts")
    public ResponseEntity<?> getReceiptVerifications(
            @RequestParam(defaultValue = "PENDING") String status,
            HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        ResponseEntity<?> invalidStatus = validateStatus(status);
        if (invalidStatus != null) return invalidStatus;
        try {
            String filter = "ALL".equalsIgnoreCase(status) ? null : status.toUpperCase();
            return ResponseEntity.ok(firebaseService.getReceiptVerifications(filter));
        } catch (Exception e) {
            log.error("[AdminController] 영수증 인증 목록 조회 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false, "message", "영수증 인증 목록을 불러오지 못했습니다."));
        }
    }

    /** 영수증 인증 승인 및 방문 기록 생성 */
    public ResponseEntity<?> approveReceipt(
            String id, HttpServletRequest httpRequest) {
        return approveReceipt(id, null, httpRequest);
    }

    @PostMapping("/receipts/{id}/approve")
    public ResponseEntity<?> approveReceipt(
            @PathVariable String id,
            @RequestBody(required = false) Map<String, ?> body,
            HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        ResponseEntity<?> invalidId = validateDocumentId(id);
        if (invalidId != null) return invalidId;
        final Long expectedVersion;
        try {
            expectedVersion = parseOptionalVersion(body == null ? null : body.get("submissionVersion"));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false, "message", e.getMessage()));
        }
        try {
            String expectedCreatedAt = body != null && body.get("createdAt") instanceof String s && !s.isBlank()
                    ? s.trim() : null;
            if (expectedVersion == null && expectedCreatedAt == null) {
                return ResponseEntity.ok(firebaseService.approveReceiptVerification(id, "ADMIN"));
            }
            return ResponseEntity.ok(firebaseService.approveReceiptVerification(
                    id, "ADMIN", expectedVersion, expectedCreatedAt));
        } catch (ReceiptVerificationNotFoundException e) {
            return ResponseEntity.status(404).body(Map.of(
                    "success", false, "message", e.getMessage()));
        } catch (ReceiptOcrEvidenceException e) {
            return ResponseEntity.unprocessableEntity().body(Map.of(
                    "success", false, "message", e.getMessage()));
        } catch (com.howmuch.service.DuplicateVisitException e) {
            // 같은 날 같은 매장의 방문이 이미 있으면 승인하지 않고 반려 사유와 함께 알립니다.
            return ResponseEntity.status(409).body(Map.of(
                    "success", false, "message", e.getMessage() + " 중복 방문으로 반려해주세요.",
                    "reason", "DUPLICATE_VISIT"));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(409).body(Map.of(
                    "success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("[AdminController] 영수증 인증 승인 중 오류 발생: id={}", id, e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false, "message", "영수증 인증 승인에 실패했습니다."));
        }
    }

    /** 영수증 인증 반려 */
    @PostMapping("/receipts/{id}/reject")
    public ResponseEntity<?> rejectReceipt(
            @PathVariable String id,
            @RequestBody(required = false) Map<String, ?> body,
            HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        ResponseEntity<?> invalidId = validateDocumentId(id);
        if (invalidId != null) return invalidId;
        String reason = body != null && body.get("reason") != null ? body.get("reason").toString() : null;
        if (reason == null || reason.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false, "message", "반려 사유(reason)는 필수입니다."));
        }
        if (reason.trim().length() > 500) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false, "message", "반려 사유는 500자 이내로 입력해주세요."));
        }
        final Long expectedVersion;
        try {
            expectedVersion = parseOptionalVersion(body == null ? null : body.get("submissionVersion"));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false, "message", e.getMessage()));
        }
        try {
            String expectedCreatedAt = body != null && body.get("createdAt") instanceof String s && !s.isBlank()
                    ? s.trim() : null;
            if (expectedVersion == null && expectedCreatedAt == null) {
                firebaseService.rejectReceiptVerification(id, reason.trim(), "ADMIN");
            } else {
                firebaseService.rejectReceiptVerification(
                        id, reason.trim(), "ADMIN", expectedVersion, expectedCreatedAt);
            }
            return ResponseEntity.ok(Map.of("success", true, "id", id, "status", "REJECTED"));
        } catch (ReceiptVerificationNotFoundException e) {
            return ResponseEntity.status(404).body(Map.of(
                    "success", false, "message", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(409).body(Map.of(
                    "success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("[AdminController] 영수증 인증 반려 중 오류 발생: id={}", id, e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false, "message", "영수증 인증 반려에 실패했습니다."));
        }
    }

    /** 대시보드 개요 지표 (GET /api/admin/overview) */
    @GetMapping("/overview")
    public ResponseEntity<?> getOverview(HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;

        try {
            return ResponseEntity.ok(firebaseService.getAdminOverview());
        } catch (Exception e) {
            log.error("[AdminController] 개요 지표 조회 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "개요 지표 조회 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."
            ));
        }
    }

    /** Cloudinary 사용량 (GET /api/admin/storage/report-images/usage) */
    @GetMapping("/storage/report-images/usage")
    public ResponseEntity<?> getReportImageStorageUsage(HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;

        try {
            return ResponseEntity.ok(reportImageStorage.getUsage());
        } catch (IllegalStateException e) {
            return ResponseEntity.status(503).body(Map.of(
                    "success", false,
                    "message", "Cloudinary 저장소가 설정되지 않았습니다."));
        } catch (Exception e) {
            log.error("[AdminController] Cloudinary 사용량 조회 중 오류 발생: ", e);
            return ResponseEntity.status(502).body(Map.of(
                    "success", false,
                    "message", "Cloudinary 사용량을 확인하지 못했습니다."));
        }
    }

    /** 공공데이터 캐시 스냅샷 (GET /api/admin/stores/snapshot, Firestore 읽기 0) */
    @GetMapping("/stores/snapshot")
    public ResponseEntity<?> getStoresSnapshot(HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        return ResponseEntity.ok(firebaseService.getGovStoresSnapshot());
    }

    /** 공공데이터 수동 동기화 (POST /api/admin/public-data/sync) */
    @PostMapping("/public-data/sync")
    public ResponseEntity<?> syncPublicData(HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;

        try {
            if (!publicDataService.syncAllPublicDataInBackground()) {
                return ResponseEntity.status(409).body(Map.of(
                        "success", false,
                        "message", "공공데이터 동기화가 이미 진행 중입니다."));
            }
            return ResponseEntity.accepted().body(Map.of(
                    "success", true,
                    "message", "공공데이터 동기화를 시작했습니다."));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(503).body(Map.of(
                    "success", false,
                    "message", "공공데이터 API 키가 설정되지 않았습니다."));
        }
    }

    /** 회원 목록 조회 (GET /api/admin/users) */
    @GetMapping("/users")
    public ResponseEntity<?> getUsers(HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;

        try {
            return ResponseEntity.ok(firebaseService.getAllUsers());
        } catch (Exception e) {
            log.error("[AdminController] 회원 목록 조회 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "회원 목록 조회 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."
            ));
        }
    }

    /** 회원 활동 상세 (GET /api/admin/users/{uid}/activity) — 제보/리뷰/방문/찜 개수 */
    @GetMapping("/users/{uid}/activity")
    public ResponseEntity<?> getUserActivity(@PathVariable String uid,
                                             HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        ResponseEntity<?> invalidId = validateDocumentId(uid);
        if (invalidId != null) return invalidId;

        try {
            return ResponseEntity.ok(firebaseService.getUserActivity(uid));
        } catch (Exception e) {
            log.error("[AdminController] 회원 활동 조회 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "회원 활동 조회 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."
            ));
        }
    }

    /** 회원 삭제/강제 탈퇴 (DELETE /api/admin/users/{uid}) — users + 제보/리뷰/방문/찜 전부 삭제 */
    @org.springframework.web.bind.annotation.DeleteMapping("/users/{uid}")
    public ResponseEntity<?> deleteUser(@PathVariable String uid,
                                        HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        ResponseEntity<?> invalidId = validateDocumentId(uid);
        if (invalidId != null) return invalidId;

        try {
            if (accountWithdrawalService != null) {
                var job = accountWithdrawalService.submitAdminWithdrawal(uid);
                log.warn("[AdminController] 회원 강제 탈퇴 작업 등록 완료: state={}", job.state());
                return ResponseEntity.status(job.completed() ? 200 : 202).body(job.response());
            }
            // Persist the shared cutoff before deletion. Reversing this order would let a
            // still-running token through another instance if the revocation write failed.
            if (sessionTokenService != null) {
                sessionTokenService.invalidateAllForUid(uid);
            }
            Map<String, Object> result = firebaseService.deleteUser(uid);
            log.warn("[AdminController] 회원 강제 탈퇴 완료");
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            log.error("[AdminController] 회원 삭제 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "회원 삭제 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."
            ));
        }
    }

    /** 리뷰 목록 조회 (GET /api/admin/reviews) — 최신순 전체 */
    @GetMapping("/reviews")
    public ResponseEntity<?> getReviews(HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;

        try {
            return ResponseEntity.ok(firebaseService.getAllReviews());
        } catch (Exception e) {
            log.error("[AdminController] 리뷰 목록 조회 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "리뷰 목록 조회 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."
            ));
        }
    }

    /** 리뷰 삭제 (DELETE /api/admin/reviews/{id}) */
    @org.springframework.web.bind.annotation.DeleteMapping("/reviews/{id}")
    public ResponseEntity<?> deleteReview(@PathVariable String id,
                                          HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        ResponseEntity<?> invalidId = validateDocumentId(id);
        if (invalidId != null) return invalidId;

        try {
            firebaseService.deleteReview(id);
            log.warn("[AdminController] 리뷰 삭제 - id: {}", id);
            return ResponseEntity.ok(Map.of("success", true, "id", id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("[AdminController] 리뷰 삭제 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "리뷰 삭제 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."
            ));
        }
    }

    /** 제보 승인 (POST /api/admin/reports/{id}/approve) */
    @PostMapping("/reports/{id}/approve")
    public ResponseEntity<?> approveReport(@PathVariable String id,
                                           @RequestBody(required = false) com.howmuch.dto.ReportApprovalRequest approval,
                                           HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        ResponseEntity<?> invalidId = validateDocumentId(id);
        if (invalidId != null) return invalidId;

        try {
            if (approval == null) firebaseService.approveReport(id);
            else firebaseService.approveReport(id, approval);
            log.info("[AdminController] 제보 승인 - id: {}", id);
            return ResponseEntity.ok(Map.of("success", true, "id", id, "status", "APPROVED"));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(409).body(Map.of("success", false, "message", e.getMessage()));
        } catch (java.util.NoSuchElementException e) {
            return ResponseEntity.status(404).body(Map.of("success", false, "message", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("[AdminController] 제보 승인 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "제보 승인 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."
            ));
        }
    }

    /** 제보 반려 (POST /api/admin/reports/{id}/reject, body: {"reason": "..."}) */
    @PostMapping("/reports/{id}/reject")
    public ResponseEntity<?> rejectReport(@PathVariable String id,
                                          @RequestBody(required = false) Map<String, String> body,
                                          HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        ResponseEntity<?> invalidId = validateDocumentId(id);
        if (invalidId != null) return invalidId;

        String reason = body != null ? body.get("reason") : null;
        if (reason == null || reason.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", "반려 사유(reason)는 필수입니다."
            ));
        }
        if (reason.trim().length() > 500) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false, "message", "반려 사유는 500자 이내로 입력해주세요."));
        }

        try {
            firebaseService.rejectReport(id, reason.trim());
            log.info("[AdminController] 제보 반려 - id: {}", id);
            return ResponseEntity.ok(Map.of("success", true, "id", id, "status", "REJECTED"));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(409).body(Map.of("success", false, "message", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("[AdminController] 제보 반려 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "제보 반려 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."
            ));
        }
    }

    /** 제보 삭제 (DELETE /api/admin/reports/{id}) - 첨부 사진까지 함께 삭제 */
    @DeleteMapping("/reports/{id}")
    public ResponseEntity<?> deleteReport(@PathVariable String id,
                                          HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        ResponseEntity<?> invalidId = validateDocumentId(id);
        if (invalidId != null) return invalidId;

        try {
            Map<String, Object> result = firebaseService.deleteReportAsAdmin(id);
            log.warn("[AdminController] 제보 삭제 - id: {}, 삭제 사진: {}",
                    id, result.get("deletedImages"));
            return ResponseEntity.ok(result);
        } catch (java.util.NoSuchElementException | IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of(
                    "success", false, "message", e.getMessage()));
        } catch (IllegalStateException e) {
            log.warn("[AdminController] 제보 사진 저장소가 설정되지 않아 삭제를 중단했습니다. id={}", id);
            return ResponseEntity.status(503).body(Map.of(
                    "success", false,
                    "message", "사진 저장소를 준비 중입니다. 잠시 후 다시 시도해주세요."));
        } catch (Exception e) {
            log.error("[AdminController] 제보 삭제 중 오류 발생: id={}", id, e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "제보 삭제 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."));
        }
    }

    /** 문의 목록 조회 (GET /api/admin/inquiries) — 최신순 전체 */
    @GetMapping("/inquiries")
    public ResponseEntity<?> getInquiries(HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;

        try {
            return ResponseEntity.ok(firebaseService.getAllInquiries());
        } catch (Exception e) {
            log.error("[AdminController] 문의 목록 조회 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "문의 목록 조회 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."
            ));
        }
    }

    /** 문의 삭제 (DELETE /api/admin/inquiries/{id}) — 첨부 이미지와 답변 알림까지 함께 삭제 */
    @DeleteMapping("/inquiries/{id}")
    public ResponseEntity<?> deleteInquiry(@PathVariable String id,
                                           HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        ResponseEntity<?> invalidId = validateDocumentId(id);
        if (invalidId != null) return invalidId;

        try {
            Map<String, Object> result = firebaseService.deleteInquiryAsAdmin(id);
            log.warn("[AdminController] 문의 삭제 - id: {}, 삭제 사진: {}",
                    id, result.get("deletedImages"));
            return ResponseEntity.ok(result);
        } catch (java.util.NoSuchElementException | IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of(
                    "success", false, "message", e.getMessage()));
        } catch (FirebaseService.InquiryImageOwnerUnknownException e) {
            // WEB-ADM-15: 저장소 장애가 아니라 첨부 사진 작성자 정보가 없는 문의입니다. 다시 시도해도 결과가 같습니다.
            return ResponseEntity.status(409).body(Map.of(
                    "success", false,
                    "message", "첨부 사진의 작성자 정보가 없어 사진을 안전하게 지울 수 없으므로 문의를 삭제하지 않았어요. 저장소 장애가 아니라서 다시 시도해도 결과가 같아요."));
        } catch (IllegalStateException e) {
            log.warn("[AdminController] 문의 사진 저장소가 설정되지 않아 삭제를 중단했습니다. id={}", id);
            return ResponseEntity.status(503).body(Map.of(
                    "success", false,
                    "message", "사진 저장소를 준비 중입니다. 잠시 후 다시 시도해주세요."));
        } catch (Exception e) {
            log.error("[AdminController] 문의 삭제 중 오류 발생: id={}", id, e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "문의 삭제 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."));
        }
    }

    /** 문의 답변 등록 (POST /api/admin/inquiries/{id}/answer, body: {"answer": "..."}) */
    @PostMapping("/inquiries/{id}/answer")
    public ResponseEntity<?> answerInquiry(@PathVariable String id,
                                           @RequestBody(required = false) Map<String, String> body,
                                           HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        ResponseEntity<?> invalidId = validateDocumentId(id);
        if (invalidId != null) return invalidId;

        String answer = body != null ? body.get("answer") : null;
        if (answer == null || answer.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", "답변 내용(answer)은 필수입니다."
            ));
        }
        if (answer.trim().length() > 2000) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", "답변은 2000자 이내로 입력해주세요."
            ));
        }

        try {
            Map<String, Object> result = firebaseService.answerInquiry(id, answer.trim());
            log.info("[AdminController] 문의 답변 등록 - id: {}", id);
            return ResponseEntity.ok(result);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of(
                    "success", false,
                    "message", e.getMessage()
            ));
        } catch (Exception e) {
            log.error("[AdminController] 문의 답변 등록 중 오류 발생: id={}", id, e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "문의 답변 등록 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."
            ));
        }
    }

    /** 댓글/답글 목록 조회 (GET /api/admin/comments) — 최신순 전체, 모더레이션용 */
    @GetMapping("/comments")
    public ResponseEntity<?> getComments(HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;

        try {
            return ResponseEntity.ok(firebaseService.getAllComments());
        } catch (Exception e) {
            log.error("[AdminController] 댓글 목록 조회 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "댓글 목록 조회 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."
            ));
        }
    }

    /** 댓글/답글 삭제 (DELETE /api/admin/comments/{id}) */
    @org.springframework.web.bind.annotation.DeleteMapping("/comments/{id}")
    public ResponseEntity<?> deleteComment(@PathVariable String id,
                                           HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        ResponseEntity<?> invalidId = validateDocumentId(id);
        if (invalidId != null) return invalidId;

        try {
            List<String> deletedIds = firebaseService.deleteComment(id);
            log.warn("[AdminController] 댓글 삭제 - id: {}, 함께 삭제한 답글: {}", id,
                    deletedIds == null ? 0 : Math.max(0, deletedIds.size() - 1));
            // QA 2026-10-07 #57: 함께 지운 답글 ID까지 돌려줘 관리자 목록에서 바로 뺄 수 있게 합니다.
            return ResponseEntity.ok(Map.of("success", true, "id", id,
                    "deletedIds", deletedIds == null ? List.of(id) : deletedIds));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("[AdminController] 댓글 삭제 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "댓글 삭제 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."
            ));
        }
    }

    /** 알림 발송 (POST /api/admin/notifications, body: {audience: ALL|USER, title, body, type?, targetUid?, requestId?}). */
    @PostMapping("/notifications")
    public ResponseEntity<?> sendNotification(@RequestBody Map<String, String> body,
                                              HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;

        String title = body != null ? body.get("title") : null;
        String content = body != null ? body.get("body") : null;
        String type = body != null ? body.get("type") : null;
        String targetUid = body != null ? body.get("targetUid") : null;
        String audience = body != null ? body.get("audience") : null;
        String requestId = body != null ? trimToNullValue(body.get("requestId")) : null;

        if (title == null || title.isBlank() || content == null || content.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", "제목(title)과 내용(body)은 필수입니다."
            ));
        }
        if (title.length() > 100 || content.length() > 500) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", "제목은 100자, 내용은 500자 이내로 입력해주세요."
            ));
        }
        if (type != null && type.trim().length() > 50) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false, "message", "알림 유형은 50자 이내로 입력해주세요."));
        }
        if (audience == null || !("ALL".equalsIgnoreCase(audience.trim())
                || "USER".equalsIgnoreCase(audience.trim()))) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false, "message", "발송 대상(audience)은 ALL 또는 USER로 지정해주세요."));
        }
        boolean userAudience = "USER".equalsIgnoreCase(audience.trim());
        boolean hasTarget = targetUid != null && !targetUid.isBlank();
        if (userAudience && !hasTarget) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false, "message", "특정 회원 발송에는 대상 사용자 ID가 필요합니다."));
        }
        if (!userAudience && hasTarget) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false, "message", "전체 발송에는 대상 사용자 ID를 함께 보낼 수 없습니다."));
        }
        if (hasTarget && !isValidDocumentId(targetUid.trim())) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false, "message", "대상 사용자 ID 형식이 올바르지 않습니다."));
        }
        if (requestId != null && !FirebaseService.isValidAdminRequestId(requestId)) {
            return invalidRequestId();
        }

        try {
            // WEB-ADM-2: 같은 requestId로 다시 보내면 이미 받은 회원은 건너뜁니다(skipped).
            Map<String, Object> result = firebaseService.sendAdminNotification(
                    userAudience ? targetUid.trim() : null,
                    title.trim(), content.trim(), type == null ? null : type.trim(), requestId);
            log.warn("[AdminController] 알림 발송 완료 - 발송 수: {}", result.get("sent"));
            return ResponseEntity.ok(result);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of(
                    "success", false, "message", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(409).body(Map.of(
                    "success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("[AdminController] 알림 발송 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "알림 발송 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."
            ));
        }
    }

    private static String trimToNullValue(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static Long parseOptionalVersion(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Number n) return n.longValue();
        String s = raw.toString().trim();
        if (s.isEmpty()) return null;
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("영수증 제출 버전 정보가 올바르지 않습니다.");
        }
    }

    private ResponseEntity<?> invalidRequestId() {
        return ResponseEntity.badRequest().body(Map.of(
                "success", false, "message", "요청 ID(requestId)는 영문·숫자·-·_ 8~64자로 보내주세요."));
    }

    /** 공지사항 등록 (POST /api/admin/notices, body: {title, body, requestId?}) — 전체 회원 알림함/웹 팝업, 푸시 제외. */
    @PostMapping("/notices")
    public ResponseEntity<?> publishNotice(@RequestBody Map<String, String> body,
                                           HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;

        String title = body != null ? body.get("title") : null;
        String content = body != null ? body.get("body") : null;
        String requestId = body != null ? trimToNullValue(body.get("requestId")) : null;
        if (title == null || title.isBlank() || content == null || content.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", "제목(title)과 내용(body)은 필수입니다."
            ));
        }
        if (title.length() > 100 || content.length() > 500) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", "제목은 100자, 내용은 500자 이내로 입력해주세요."
            ));
        }
        if (requestId != null && !FirebaseService.isValidAdminRequestId(requestId)) {
            return invalidRequestId();
        }

        try {
            Map<String, Object> result = firebaseService.publishAdminNotice(
                    title.trim(), content.trim(), requestId);
            log.warn("[AdminController] 공지사항 등록 완료 - 대상 수: {}", result.get("sent"));
            return ResponseEntity.ok(result);
        } catch (IllegalStateException e) {
            return ResponseEntity.status(409).body(Map.of(
                    "success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("[AdminController] 공지사항 등록 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "공지사항 등록 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."
            ));
        }
    }

    /** 등록한 공지 목록 (GET /api/admin/notices) — 회원 알림함에 복제된 공지를 발송 단위로 묶어 보여줍니다(QA 2026-10-07 #3). */
    @GetMapping("/notices")
    public ResponseEntity<?> getNotices(HttpServletRequest httpRequest) {
        return listAdminMessages(FirebaseService.AdminMessageKind.NOTICE, httpRequest,
                "공지 목록을 불러오지 못했습니다. 잠시 후 다시 시도해주세요.");
    }

    /** 공지 회수 (DELETE /api/admin/notices/{id}) — 모든 회원의 알림함과 웹 접속 팝업에서 지웁니다. */
    @DeleteMapping("/notices/{id}")
    public ResponseEntity<?> recallNotice(@PathVariable String id, HttpServletRequest httpRequest) {
        return recallAdminMessage(FirebaseService.AdminMessageKind.NOTICE, id, httpRequest,
                "공지를 회수하지 못했습니다. 잠시 후 다시 시도해주세요.");
    }

    /** 보낸 일반 알림 목록 (GET /api/admin/notifications) — 알림 발송 화면에서 회수할 수 있게 발송 단위로 묶습니다. */
    @GetMapping("/notifications")
    public ResponseEntity<?> getSentNotifications(HttpServletRequest httpRequest) {
        return listAdminMessages(FirebaseService.AdminMessageKind.GENERAL, httpRequest,
                "보낸 알림 목록을 불러오지 못했습니다. 잠시 후 다시 시도해주세요.");
    }

    /** 일반 알림 회수 (DELETE /api/admin/notifications/{id}) — 회원 알림함에서 지웁니다. 이미 도착한 기기 푸시는 남습니다. */
    @DeleteMapping("/notifications/{id}")
    public ResponseEntity<?> recallNotification(@PathVariable String id, HttpServletRequest httpRequest) {
        return recallAdminMessage(FirebaseService.AdminMessageKind.GENERAL, id, httpRequest,
                "알림을 회수하지 못했습니다. 잠시 후 다시 시도해주세요.");
    }

    private ResponseEntity<?> listAdminMessages(FirebaseService.AdminMessageKind kind,
                                                HttpServletRequest httpRequest, String failureMessage) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        try {
            return ResponseEntity.ok(firebaseService.listAdminMessages(kind));
        } catch (Exception e) {
            log.error("[AdminController] 보낸 공지·알림 목록 조회 중 오류 발생: kind={}", kind, e);
            return ResponseEntity.status(500).body(Map.of("success", false, "message", failureMessage));
        }
    }

    private ResponseEntity<?> recallAdminMessage(FirebaseService.AdminMessageKind kind, String id,
                                                 HttpServletRequest httpRequest, String failureMessage) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;
        ResponseEntity<?> invalidId = validateDocumentId(id);
        if (invalidId != null) return invalidId;
        try {
            Map<String, Object> result = firebaseService.recallAdminMessage(kind, id);
            log.warn("[AdminController] 보낸 공지·알림 회수 - kind: {}, id: {}, 삭제 알림: {}",
                    kind, id, result.get("deleted"));
            return ResponseEntity.ok(result);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (java.util.NoSuchElementException e) {
            return ResponseEntity.status(404).body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("[AdminController] 보낸 공지·알림 회수 중 오류 발생: kind={}, id={}", kind, id, e);
            return ResponseEntity.status(500).body(Map.of("success", false, "message", failureMessage));
        }
    }

    /** 커뮤니티 활동 지표 (GET /api/admin/community/stats) — 댓글/좋아요/알림 수 */
    @GetMapping("/community/stats")
    public ResponseEntity<?> getCommunityStats(HttpServletRequest httpRequest) {
        ResponseEntity<?> denied = guard(httpRequest);
        if (denied != null) return denied;

        try {
            return ResponseEntity.ok(firebaseService.getCommunityStats());
        } catch (Exception e) {
            log.error("[AdminController] 커뮤니티 지표 조회 중 오류 발생: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "success", false,
                    "message", "커뮤니티 지표 조회 중 오류가 발생했습니다. 잠시 후 다시 시도해주세요."
            ));
        }
    }

    private ResponseEntity<?> validateStatus(String status) {
        if (status != null && List.of("PENDING", "APPROVED", "REJECTED", "ALL")
                .stream().noneMatch(value -> value.equalsIgnoreCase(status.trim()))) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false, "message", "상태 필터 형식이 올바르지 않습니다."));
        }
        return null;
    }

    private ResponseEntity<?> validateDocumentId(String id) {
        if (!isValidDocumentId(id)) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false, "message", "대상 ID 형식이 올바르지 않습니다."));
        }
        return null;
    }

    private boolean isValidDocumentId(String id) {
        return id != null && !id.isBlank() && id.length() <= 512 && !id.contains("/");
    }
}
