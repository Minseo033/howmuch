package com.howmuch.service;

import com.google.api.core.ApiFutures;
import com.google.cloud.firestore.CollectionReference;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.Transaction;
import com.google.cloud.firestore.WriteResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.springframework.test.util.ReflectionTestUtils;

class FirebaseServiceReceiptApprovalTest {

    private Firestore db;
    private Transaction transaction;
    private DocumentReference receiptRef;
    private DocumentReference visitRef;
    private DocumentSnapshot receipt;
    private ReportImageStorage imageStorage;
    private FirebaseService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        db = mock(Firestore.class);
        transaction = mock(Transaction.class);
        receiptRef = mock(DocumentReference.class);
        visitRef = mock(DocumentReference.class);
        receipt = mock(DocumentSnapshot.class);
        imageStorage = mock(ReportImageStorage.class);
        CollectionReference receipts = mock(CollectionReference.class);
        CollectionReference visits = mock(CollectionReference.class);

        when(db.collection("receipt_verifications")).thenReturn(receipts);
        when(db.collection("visits")).thenReturn(visits);
        when(receipts.document("receipt-1")).thenReturn(receiptRef);
        when(visits.document(anyString())).thenReturn(visitRef);
        DocumentSnapshot noVisitYet = mock(DocumentSnapshot.class);
        when(transaction.get(visitRef)).thenReturn(ApiFutures.immediateFuture(noVisitYet));
        when(transaction.create(any(DocumentReference.class), anyMap())).thenReturn(transaction);
        when(visitRef.getId()).thenReturn("visit-1");
        when(transaction.get(receiptRef)).thenReturn(ApiFutures.immediateFuture(receipt));
        when(transaction.set(any(DocumentReference.class), anyMap())).thenReturn(transaction);
        when(transaction.update(any(DocumentReference.class), anyMap())).thenReturn(transaction);
        when(receiptRef.update(anyMap())).thenReturn(
                ApiFutures.immediateFuture(mock(WriteResult.class)));
        when(db.runTransaction(any())).thenAnswer(invocation -> {
            Transaction.Function<Object> function = invocation.getArgument(0);
            try {
                return ApiFutures.immediateFuture(function.updateCallback(transaction));
            } catch (Exception e) {
                return ApiFutures.immediateFailedFuture(e);
            }
        });
        service = new FirebaseService(db, imageStorage);
        when(receipt.get("verificationDistanceMeters")).thenReturn(25.0);
        when(receipt.get("locationAccuracyMeters")).thenReturn(5.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void createsVisitAndMarksReceiptApprovedInOneTransaction() throws Exception {
        when(receipt.exists()).thenReturn(true);
        when(receipt.getString("status")).thenReturn("PENDING");
        when(receipt.getString("userId")).thenReturn("user-1");
        when(receipt.getString("storeId")).thenReturn("store-1");
        when(receipt.getString("storeName")).thenReturn("테스트 식당");
        when(receipt.getString("menu")).thenReturn("국밥");
        when(receipt.getLong("price")).thenReturn(6000L);
        mockUsableOcrEvidence();
        when(receipt.get("imageUrls")).thenReturn(java.util.List.of("owned-receipt-url"));
        DocumentSnapshot afterApproval = mock(DocumentSnapshot.class);
        when(afterApproval.exists()).thenReturn(true);
        when(afterApproval.getString("status")).thenReturn("APPROVED");
        when(afterApproval.get("imageUrls")).thenReturn(java.util.List.of("owned-receipt-url"));
        when(transaction.get(receiptRef))
                .thenReturn(ApiFutures.immediateFuture(receipt))
                .thenReturn(ApiFutures.immediateFuture(afterApproval));
        when(imageStorage.deleteOwned(eq("user-1"), anyCollection()))
                .thenReturn(1);

        Map<String, Object> result = service.approveReceiptVerification("receipt-1", "ADMIN");

        assertThat(result).containsEntry("visitId", "visit-1");
        ArgumentCaptor<Map<String, Object>> visitData = ArgumentCaptor.forClass(Map.class);
        verify(transaction).create(eq(visitRef), visitData.capture());
        assertThat(visitData.getValue())
                .containsEntry("userId", "user-1")
                .containsEntry("verificationMethod", "LOCATION_RECEIPT")
                .containsEntry("verificationDistanceMeters", 25.0);
        ArgumentCaptor<Map<String, Object>> receiptUpdate = ArgumentCaptor.forClass(Map.class);
        verify(transaction, org.mockito.Mockito.times(2)).update(eq(receiptRef), receiptUpdate.capture());
        assertThat(receiptUpdate.getAllValues().get(0))
                .containsEntry("status", "APPROVED")
                .containsEntry("visitId", "visit-1");
        verify(imageStorage).deleteOwned(eq("user-1"), argThat(urls ->
                urls.size() == 1 && urls.contains("owned-receipt-url")));
        assertThat(receiptUpdate.getAllValues().get(1))
                .containsEntry("imageCleanupStatus", "DELETED")
                .containsEntry("imageUrls", java.util.List.of());
    }

    @Test
    @SuppressWarnings("unchecked")
    void cleanupTransactionSkipsWipingImagesWhenReceiptWasResubmittedPending() throws Exception {
        when(receipt.exists()).thenReturn(true);
        when(receipt.getString("status")).thenReturn("PENDING");
        when(receipt.getString("userId")).thenReturn("user-1");
        when(receipt.getString("storeId")).thenReturn("store-1");
        when(receipt.getString("storeName")).thenReturn("테스트 식당");
        when(receipt.getString("menu")).thenReturn("국밥");
        when(receipt.getLong("price")).thenReturn(6000L);
        mockUsableOcrEvidence();
        when(receipt.get("imageUrls")).thenReturn(java.util.List.of("old-url"));
        DocumentSnapshot resubmitted = mock(DocumentSnapshot.class);
        when(resubmitted.exists()).thenReturn(true);
        when(resubmitted.getString("status")).thenReturn("PENDING");
        when(resubmitted.get("imageUrls")).thenReturn(java.util.List.of("new-resubmitted-url"));
        when(transaction.get(receiptRef))
                .thenReturn(ApiFutures.immediateFuture(receipt))
                .thenReturn(ApiFutures.immediateFuture(resubmitted));
        when(imageStorage.deleteOwned(eq("user-1"), anyCollection())).thenReturn(1);

        service.approveReceiptVerification("receipt-1", "ADMIN");

        ArgumentCaptor<Map<String, Object>> receiptUpdate = ArgumentCaptor.forClass(Map.class);
        verify(transaction, org.mockito.Mockito.times(1)).update(eq(receiptRef), receiptUpdate.capture());
        assertThat(receiptUpdate.getValue()).containsEntry("status", "APPROVED");
    }

    @Test
    @SuppressWarnings("unchecked")
    void approvalPreservesIndustryFromCanonicalStoreForSameNamedStores() throws Exception {
        ReflectionTestUtils.setField(service, "cachedStores", java.util.List.of(
                Map.of("storeId", "store-seoul", "storeName", "동명식당", "industry", "한식", "address", "서울 중구"),
                Map.of("storeId", "store-busan", "storeName", "동명식당", "industry", "중식", "address", "부산 중구")));
        when(receipt.exists()).thenReturn(true);
        when(receipt.getString("status")).thenReturn("PENDING");
        when(receipt.getString("userId")).thenReturn("user-1");
        when(receipt.getString("storeId")).thenReturn("store-busan");
        when(receipt.getString("storeName")).thenReturn("동명식당");
        when(receipt.getString("menu")).thenReturn("짜장면");
        when(receipt.getLong("price")).thenReturn(5000L);
        mockUsableOcrEvidence();
        when(receipt.get("imageUrls")).thenReturn(java.util.List.of());

        service.approveReceiptVerification("receipt-1", "ADMIN");

        ArgumentCaptor<Map<String, Object>> visitData = ArgumentCaptor.forClass(Map.class);
        verify(transaction).create(eq(visitRef), visitData.capture());
        assertThat(visitData.getValue())
                .containsEntry("storeId", "store-busan")
                .containsEntry("industry", "중식");
        assertThat(service.findIndustryForStore("store-busan", "동명식당")).isEqualTo("중식");
        assertThat(service.findAddressForStore("store-busan", "동명식당")).isEqualTo("부산 중구");
        assertThat(service.findIndustryForStore("missing-id", "동명식당")).isNull();
        assertThat(service.findAddressForStore("", "")).isNull();
        assertThat(service.getStoreById("store-seoul")).containsEntry("address", "서울 중구");
        assertThat(service.getStoreById(null)).isNull();
    }

    @Test
    void refusesAnAlreadyProcessedReceiptWithoutCreatingAnotherVisit() {
        when(receipt.exists()).thenReturn(true);
        when(receipt.getString("status")).thenReturn("APPROVED");

        assertThatThrownBy(() -> service.approveReceiptVerification("receipt-1", "ADMIN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("이미 처리된");
        verify(transaction, never()).set(any(DocumentReference.class), anyMap());
    }

    @Test
    void closedStoreCannotBeManuallyApprovedIntoAVisit() {
        when(receipt.exists()).thenReturn(true);
        when(receipt.getString("status")).thenReturn("PENDING");
        when(receipt.getString("userId")).thenReturn("user-1");
        when(receipt.getString("storeId")).thenReturn("store-1");
        when(receipt.getString("storeName")).thenReturn("테스트 식당");
        when(receipt.getLong("price")).thenReturn(6000L);
        ReflectionTestUtils.setField(service, "cachedStores", java.util.List.of(Map.of("storeId", "store-1", "storeName", "테스트 식당")));
        ReflectionTestUtils.setField(service, "cachedStoreCorrections", Map.of("store-1", Map.of("fields", Map.of("isClosed", true), "revision", 1L)));
        assertThatThrownBy(() -> service.approveReceiptVerification("receipt-1", "ADMIN"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("폐업");
        verify(transaction, never()).set(any(DocumentReference.class), anyMap());
        verify(transaction, never()).update(any(DocumentReference.class), anyMap());
    }

    @Test
    void onlyCanonicalExplicitFreeMenuCanCreateAZeroPriceReceiptVisit() throws Exception {
        when(receipt.exists()).thenReturn(true);
        when(receipt.getString("status")).thenReturn("PENDING");
        when(receipt.getString("userId")).thenReturn("user-1");
        when(receipt.getString("storeId")).thenReturn("store-1");
        when(receipt.getString("storeName")).thenReturn("테스트 식당");
        when(receipt.getString("menu")).thenReturn("무료 국밥");
        when(receipt.getLong("price")).thenReturn(0L);
        when(receipt.get("imageUrls")).thenReturn(java.util.List.of());
        ReflectionTestUtils.setField(service, "cachedStores", java.util.List.of(Map.of("storeId", "store-1", "storeName", "테스트 식당",
                "menu1", "무료 국밥", "price1", "0", "free1", true)));
        service.approveReceiptVerification("receipt-1", "ADMIN");
        verify(transaction).create(eq(visitRef), argThat(data -> Boolean.TRUE.equals(data.get("isFree"))
                && Long.valueOf(0L).equals(data.get("price")) && Long.valueOf(0L).equals(data.get("savedAmount"))));
    }

    @Test
    void allowsAdminManualApprovalWhenTheOcrProviderWasUnavailable() throws Exception {
        when(receipt.exists()).thenReturn(true);
        when(receipt.getString("status")).thenReturn("PENDING");
        when(receipt.getBoolean("ocrProviderAvailable")).thenReturn(false);
        when(receipt.getString("ocrStatus")).thenReturn("OCR_NOT_CONFIGURED");
        when(receipt.getString("userId")).thenReturn("user-1");
        when(receipt.getString("storeName")).thenReturn("테스트 식당");
        when(receipt.getLong("price")).thenReturn(6000L);
        when(receipt.get("imageUrls")).thenReturn(java.util.List.of());

        Map<String, Object> result = service.approveReceiptVerification("receipt-1", "ADMIN");

        assertThat(result).containsEntry("status", "APPROVED");
        verify(transaction).create(any(DocumentReference.class), anyMap());
        verify(transaction).update(any(DocumentReference.class), anyMap());
    }

    @Test
    void stillRefusesAutomaticApprovalWhenRequiredOcrEvidenceIsMissing() {
        when(receipt.exists()).thenReturn(true);
        when(receipt.getString("status")).thenReturn("PENDING");
        when(receipt.getBoolean("ocrProviderAvailable")).thenReturn(true);
        when(receipt.getLong("ocrDetectedTextLength")).thenReturn(24L);
        when(receipt.getLong("ocrDetectedPrice")).thenReturn(7000L);
        when(receipt.getString("ocrDetectedDate")).thenReturn(null);

        assertThatThrownBy(() -> service.approveReceiptVerification("receipt-1", "AUTO_OCR"))
                .isInstanceOf(ReceiptOcrEvidenceException.class);
        verify(transaction, never()).set(any(DocumentReference.class), anyMap());
    }

    @Test
    void refusesAutomaticApprovalWhenOcrMenuMatchIsFalse() {
        when(receipt.exists()).thenReturn(true);
        when(receipt.getString("status")).thenReturn("PENDING");
        mockUsableOcrEvidence();
        when(receipt.getBoolean("ocrMenuMatch")).thenReturn(false);

        assertThatThrownBy(() -> service.approveReceiptVerification("receipt-1", "AUTO_OCR"))
                .isInstanceOf(ReceiptOcrEvidenceException.class);
        verify(transaction, never()).create(any(DocumentReference.class), anyMap());
    }

    @Test
    void resolveMenuForSavingsPreventsSwappingRegisteredMenuToAnUnrelatedExpensiveDish() {
        ReflectionTestUtils.setField(service, "cachedStores", java.util.List.of(Map.of(
                "storeId", "store-1",
                "storeName", "캠퍼스분식",
                "menu1", "짜장",
                "price1", "4000",
                "menu2", "라면",
                "price2", "4500",
                "menu3", "삼계탕",
                "price3", "15000",
                "menu4", "김밥",
                "price4", "4000")));

        assertThat(service.resolveMenuForSavings("store-1", "캠퍼스분식", "삼계탕", 4000L, false))
                .isEqualTo("김밥");
        assertThat(service.resolveMenuForSavings("store-1", "캠퍼스분식", "짜장", 4000L, false))
                .isEqualTo("김밥");
        assertThat(service.resolveMenuForSavings("store-1", "캠퍼스분식", "김밥가짜", 4000L, false))
                .isEqualTo("김밥");
        assertThat(service.resolveMenuForSavings("store-1", "캠퍼스분식", "김밥가짜", 4000L, null))
                .isEqualTo("김밥");
        assertThat(service.resolveMenuForSavings("store-1", "캠퍼스분식", "짜장", 4000L, true))
                .isEqualTo("짜장");
        assertThat(service.resolveMenuForSavings("store-1", "캠퍼스분식", "삼계탕", 4000L, null))
                .isEqualTo("김밥");
        assertThat(service.resolveMenuForSavings("store-1", "캠퍼스분식", "삼계탕", 9000L, false))
                .isEqualTo("");
        assertThat(service.resolveMenuForSavings("store-1", "캠퍼스분식", "삼계탕", 9000L, null))
                .isEqualTo("");
        assertThat(service.resolveMenuForSavings("store-1", "캠퍼스분식", "삼계탕", 15000L, null))
                .isEqualTo("삼계탕");
        assertThat(service.resolveMenuForSavings("store-1", "캠퍼스분식", "김밥", 4000L, true))
                .isEqualTo("김밥");
    }

    @Test
    void refusesApprovalOrRejectionWhenSubmissionVersionHasAdvanced() {
        when(receipt.exists()).thenReturn(true);
        when(receipt.getString("status")).thenReturn("PENDING");
        when(receipt.getLong("submissionVersion")).thenReturn(2L);
        when(receipt.getString("createdAt")).thenReturn("2026-10-16T12:00:00Z");

        assertThatThrownBy(() -> service.approveReceiptVerification("receipt-1", "ADMIN", 1L, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("다시 제출되어");
        assertThatThrownBy(() -> service.rejectReceiptVerification("receipt-1", "사유", "ADMIN", 2L, "2026-10-16T11:00:00Z"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("다시 제출되어");
        assertThatThrownBy(() -> service.rejectReceiptVerification("receipt-1", "사유", "ADMIN", null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("다시 제출되어");
        assertThatThrownBy(() -> service.approveReceiptVerification("receipt-1", "ADMIN", null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("다시 제출되어");
        verify(transaction, never()).update(any(DocumentReference.class), anyMap());
    }

    @Test
    void manualApprovalCannotCreateAVisitWithoutLocationEvidence() {
        when(receipt.exists()).thenReturn(true);
        when(receipt.getString("status")).thenReturn("PENDING");
        when(receipt.get("verificationDistanceMeters")).thenReturn(null);
        assertThatThrownBy(() -> service.approveReceiptVerification("receipt-1", "ADMIN"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("위치 확인 정보");
        verify(transaction, never()).create(any(DocumentReference.class), anyMap());
        verify(transaction, never()).update(any(DocumentReference.class), anyMap());
    }

    @Test
    void manualApprovalCannotBypassAnInvalidStoredLocation() {
        when(receipt.exists()).thenReturn(true);
        when(receipt.getString("status")).thenReturn("PENDING");
        when(receipt.get("verificationDistanceMeters")).thenReturn(101.0);
        assertThatThrownBy(() -> service.approveReceiptVerification("receipt-1", "ADMIN"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("100m");
        verify(transaction, never()).create(any(DocumentReference.class), anyMap());
        verify(transaction, never()).update(any(DocumentReference.class), anyMap());
    }

    private void mockUsableOcrEvidence() {
        when(receipt.getBoolean("ocrProviderAvailable")).thenReturn(true);
        when(receipt.getLong("ocrDetectedTextLength")).thenReturn(42L);
        when(receipt.getLong("ocrDetectedPrice")).thenReturn(6000L);
        when(receipt.getString("ocrDetectedDate")).thenReturn("2026-08-29");
    }

    @Test
    @SuppressWarnings("unchecked")
    void rejectsPendingReceiptInsideTransaction() throws Exception {
        when(receipt.exists()).thenReturn(true);
        when(receipt.getString("status")).thenReturn("PENDING");
        when(receipt.getString("userId")).thenReturn("user-1");
        when(receipt.get("imageUrls")).thenReturn(java.util.List.of());

        service.rejectReceiptVerification("receipt-1", "날짜 확인 불가", "ADMIN");

        ArgumentCaptor<Map<String, Object>> update = ArgumentCaptor.forClass(Map.class);
        verify(transaction).update(eq(receiptRef), update.capture());
        assertThat(update.getValue())
                .containsEntry("status", "REJECTED")
                .containsEntry("rejectReason", "날짜 확인 불가");
        verify(transaction, never()).set(any(DocumentReference.class), anyMap());
    }

    @Test
    void refusesToRejectAnAlreadyApprovedReceipt() {
        when(receipt.exists()).thenReturn(true);
        when(receipt.getString("status")).thenReturn("APPROVED");

        assertThatThrownBy(() -> service.rejectReceiptVerification(
                "receipt-1", "반려", "ADMIN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("이미 처리된");
    }
}
